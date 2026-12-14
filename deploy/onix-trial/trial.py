#!/usr/bin/env python3
"""Step 0 ONIX trial: renders each facility's ONIX configuration, and runs the checks.

    trial.py render <a|b> <out-dir>   render onix.yaml and routing/*.yaml for facility A or B
    trial.py check <n|all>            run check n (1 to 9), or all of them, and print the evidence

It runs inside the compose network (see compose.yml and README.md), where the facilities' ONIX are
http://onix-a:8080 and http://onix-b:8080 and their stubs http://stub-a:9000 and http://stub-b:9000.
The audit export written by the collector is read from /out/audit.jsonl and the contracts from
/contracts. Standard library only.

Rendering never prints a value, and writes only to the out-dir, which is a Docker volume: the
rendered files hold the facility's private keys.
"""
import copy
import hashlib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path

TRIAL_DIR = Path(__file__).resolve().parent
CONTRACTS = Path(os.environ.get("CONTRACTS_DIR", "/contracts"))
AUDIT_FILE = Path(os.environ.get("AUDIT_FILE", "/out/audit.jsonl"))

DEFAULTS = {
    "ONIX_LOG_LEVEL": "info",
    "BECKN_CORE_SCHEMA_URL": "https://raw.githubusercontent.com/beckn/protocol-specifications-v2/refs/tags/"
                             "core-v2.0.0-lts/api/v2.0.0/beckn.yaml",
    "BECKN_SCHEMA_ALLOWED_DOMAINS": "beckn.org,raw.githubusercontent.com,schema.beckn.io",
    "BECKN_ALLOWED_NETWORK_IDS": "",
    "BECKN_NETWORK_ID": "",
}
FACILITY_KEYS = ["SUBSCRIBER_ID", "KEY_ID", "SIGNING_PRIVATE_KEY", "SIGNING_PUBLIC_KEY",
                 "ENCR_PRIVATE_KEY", "ENCR_PUBLIC_KEY"]

VAR = re.compile(r"\$\{([A-Z0-9_]+)\}")
# A line that holds nothing but one variable, such as  allowedNetworkIDs: "${X}"  is left out when X
# is empty, as the network's installer does.
ONLY_VAR = re.compile(r'^\s*[A-Za-z_]+:\s*"?\$\{([A-Z0-9_]+)\}"?\s*$')


def env(name):
    value = os.environ.get(name, DEFAULTS.get(name))
    if value is None:
        sys.exit(f"missing setting {name} (see .env.example)")
    return value


# ---------------------------------------------------------------- render
def render(facility, out_dir):
    f = facility.lower()
    if f not in ("a", "b"):
        sys.exit("facility must be a or b")
    values = {k: env(k) for k in ["ONIX_LOG_LEVEL", "BECKN_REGISTRY_URL", "BECKN_CORE_SCHEMA_URL",
                                  "BECKN_SCHEMA_ALLOWED_DOMAINS", "BECKN_ALLOWED_NETWORK_IDS",
                                  "SYGNAL_NETWORK_ID"]}
    values.update({k: env(f"{f.upper()}_{k}") for k in FACILITY_KEYS})
    values.update({"APP_NAME": f"onix-{f}", "REDIS_ADDR": f"redis-{f}:6379", "STUB_URL": f"http://stub-{f}:9000"})

    def fill(text, name):
        lines = []
        for line in text.splitlines():
            m = ONLY_VAR.match(line)
            if m and m.group(1) in values and values[m.group(1)] == "":
                continue
            missing = [v for v in VAR.findall(line) if v not in values]
            if missing:
                sys.exit(f"{name}: no value for {', '.join(missing)}")
            lines.append(VAR.sub(lambda m: values[m.group(1)], line))
        return "\n".join(lines) + "\n"

    out = Path(out_dir)
    (out / "routing").mkdir(parents=True, exist_ok=True)
    targets = [(TRIAL_DIR / "onix.yaml", out / "onix.yaml")]
    targets += [(p, out / "routing" / p.name) for p in sorted((TRIAL_DIR / "routing").glob("*.yaml"))]
    for src, dst in targets:
        dst.write_text(fill(src.read_text(), src.name))
        print(f"rendered {dst}")


# ---------------------------------------------------------------- helpers
ONIX = {"a": "http://onix-a:8080", "b": "http://onix-b:8080"}
STUB = {"a": "http://stub-a:9000", "b": "http://stub-b:9000"}


def now():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def http(method, url, body=None, timeout=40):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()
    except (urllib.error.URLError, TimeoutError, OSError) as e:
        return None, f"{type(e).__name__}: {e}"


def stub_records(f):
    status, text = http("GET", f"{STUB[f]}/_records")
    return json.loads(text) if status == 200 else []


def wait_for_stub(f, path, message_id, seconds=20):
    deadline = time.time() + seconds
    while time.time() < deadline:
        for r in stub_records(f):
            ctx = (r.get("body") or {}).get("context") or {}
            if r["path"] == path and ctx.get("messageId") == message_id:
                return r
        time.sleep(1)
    return None


def ids():
    return {"a": env("A_SUBSCRIBER_ID"), "b": env("B_SUBSCRIBER_ID")}


def short(text, n=300):
    text = " ".join(str(text).split())
    return text if len(text) <= n else text[:n] + " ..."


# ---------------------------------------------------------------- messages
def sygnal_flag(sender, receiver, sender_id=None):
    """The flag example of the contracts, addressed from facility sender to facility receiver."""
    p = ids()
    flag = json.loads((CONTRACTS / "examples/deviation-flag--accepted-overdue.json").read_text())
    flag["context"].update({
        "networkId": env("SYGNAL_NETWORK_ID"),
        "senderId": sender_id or p[sender],
        "receiverId": p[receiver],
        "receiverUri": f"{ONIX[receiver]}/sygnal/receiver",
        "transactionId": str(uuid.uuid4()),
        "messageId": str(uuid.uuid4()),
        "timestamp": now(),
    })
    flag["message"].update({
        "id": str(uuid.uuid4()),
        "transitionRef": str(uuid.uuid4()),
        "reportedBy": {"id": p[sender], "role": "SEEKER"},
        "against": {"id": p[receiver], "role": "PROVIDER"},
        "reportedAt": now(),
    })
    return flag


def sygnal_on_flag(flag):
    """The answer to a flag, as the counter-party's HMIS sends it (docs/sygnal-exchange.md section 3.2)."""
    p = ids()
    sender = "b" if flag["context"]["receiverId"] == p["b"] else "a"
    receiver = "a" if sender == "b" else "b"
    answer = {"context": dict(flag["context"]), "message": copy.deepcopy(flag["message"])}
    answer["context"].update({
        "action": "sygnal/deviation/on_flag",
        "senderId": p[sender],
        "receiverId": p[receiver],
        "receiverUri": f"{ONIX[receiver]}/sygnal/receiver",
        "timestamp": now(),
    })
    answer["message"]["respondentStatus"] = "ACKNOWLEDGED"
    return answer


def beckn(action, transaction_id=None, message_id=None, lifecycle="ACTIVE"):
    """A HealthReferral v2.1 message between seeker A and provider B, shaped as the OpenMRS adaptor's
    tests send it. Participants are synthetic: step 0 needs no patient data."""
    p = ids()
    ctx = {
        "version": "2.0.0", "action": action,
        "bapId": p["a"], "bapUri": f"{ONIX['a']}/bap/receiver",
        "bppId": p["b"], "bppUri": f"{ONIX['b']}/bpp/receiver",
        "transactionId": transaction_id or str(uuid.uuid4()),
        "messageId": message_id or str(uuid.uuid4()),
        "timestamp": now(),
    }
    if env("BECKN_NETWORK_ID"):
        ctx["networkId"] = env("BECKN_NETWORK_ID")
    participant = lambda pid, role: {
        "id": pid, "descriptor": {"name": f"Trial {role.lower()}"},
        "participantAttributes": {
            "@context": "https://schema.beckn.io/HealthParticipant/v2.1/context.jsonld",
            "@type": "hpa:HealthParticipant", "participantRole": role,
            "healthIds": [{"system": "TRIAL", "value": f"trial-{role.lower()}"}]}}
    contract = {
        "id": "trial-contract-" + ctx["transactionId"],
        "status": {"code": "ACTIVE"},
        "commitments": [{"id": "trial-commitment", "status": {"descriptor": {"code": "ACTIVE"}},
                         "resources": [{"id": "trial-resource", "quantity": {"count": 1}}],
                         "offer": {"id": "trial-offer", "resourceIds": ["trial-resource"]}}],
        "participants": [participant("trial-referrer", "FIELD_WORKER"), participant("trial-subject", "PATIENT")],
        "contractAttributes": {
            "@context": "https://schema.beckn.io/HealthReferral/v2.1/context.jsonld",
            "@type": "hrf:HealthReferral",
            "coordinationId": "trial-referral-" + ctx["transactionId"],
            "lifecycleState": lifecycle,
            "clinicalUrgencyTier": "ROUTINE",
            "healthServiceType": "PHYSICAL_CONSULTATION",
            "targetCriteria": {"serviceCategory": {"code": "CONSULTATION", "display": "Consultation"},
                               "consultationModality": "IN_PERSON"}},
    }
    return {"context": ctx, "message": {"contract": contract}}


# ---------------------------------------------------------------- audit export
def audit_records():
    """Every log record the collector wrote: service name, scope name, attributes, parsed body."""
    out = []
    if not AUDIT_FILE.exists():
        return out
    for line in AUDIT_FILE.read_text().splitlines():
        try:
            export = json.loads(line)
        except ValueError:
            continue
        for rl in export.get("resourceLogs", []):
            service = attrs_of(rl.get("resource", {}).get("attributes", [])).get("service.name")
            for sl in rl.get("scopeLogs", []):
                scope = (sl.get("scope") or {}).get("name")
                for lr in sl.get("logRecords", []):
                    body_text = (lr.get("body") or {}).get("stringValue")
                    try:
                        body = json.loads(body_text) if body_text else None
                    except ValueError:
                        body = None
                    out.append({"service": service, "scope": scope, "time": lr.get("timeUnixNano"),
                                "attributes": attrs_of(lr.get("attributes", [])), "body": body})
    return out


def attrs_of(items):
    values = {}
    for a in items:
        v = a.get("value") or {}
        values[a.get("key")] = next(iter(v.values()), None) if v else None
    return values


def ctx_of(record):
    body = record.get("body")
    return (body or {}).get("context") or {} if isinstance(body, dict) else {}


def wait_for_audit(predicate, seconds=60):
    deadline = time.time() + seconds
    while time.time() < deadline:
        found = [r for r in audit_records() if predicate(r)]
        if found:
            return found
        time.sleep(2)
    return []


# ---------------------------------------------------------------- checks
STATE = {}


def check_1():
    """A flag sent through A's Sygnal caller reaches the stub behind B's flag route."""
    for f in "ab":
        http("DELETE", f"{STUB[f]}/_records")
    flag = sygnal_flag("a", "b")
    STATE["flag"] = flag
    status, body = http("POST", f"{ONIX['a']}/sygnal/caller/sygnal/deviation/flag", flag)
    rec = wait_for_stub("b", "/hmis/sygnal/deviation/flag", flag["context"]["messageId"])
    wrong = wait_for_stub("b", "/edge/sygnal/deviation/flag", flag["context"]["messageId"], seconds=1)
    ok = status is not None and 200 <= status < 300 and rec is not None and wrong is None
    return ok, [f"A's caller answered {status}: {short(body)}",
                f"B's stub, flag route: {'received' if rec else 'nothing'}"
                + (f"; headers {rec['headerNames']}" if rec else ""),
                f"B's stub, on_flag route: {'received (wrong route)' if wrong else 'nothing'}"]


def check_2():
    """B's on_flag, carrying the flag's messageId, reaches the stub behind A's on_flag route."""
    if "flag" not in STATE:
        check_1()
    answer = sygnal_on_flag(STATE["flag"])
    status, body = http("POST", f"{ONIX['b']}/sygnal/caller/sygnal/deviation/on_flag", answer)
    rec = wait_for_stub("a", "/edge/sygnal/deviation/on_flag", answer["context"]["messageId"])
    ok = status is not None and 200 <= status < 300 and rec is not None
    return ok, [f"messageId {answer['context']['messageId']} (the flag's)",
                f"B's caller answered {status}: {short(body)}",
                f"A's stub, on_flag route: {'received' if rec else 'nothing'}"]


def check_3():
    """A message whose context.senderId is not the signer is refused (A-7)."""
    p = ids()
    flag = sygnal_flag("a", "b", sender_id=p["b"])  # signed by A, claims to be from B
    status, body = http("POST", f"{ONIX['a']}/sygnal/caller/sygnal/deviation/flag", flag)
    rec = wait_for_stub("b", "/hmis/sygnal/deviation/flag", flag["context"]["messageId"], seconds=10)
    ok = rec is None
    return ok, [f"flag signed by A with context.senderId {p['b']}",
                f"A's caller answered {status}: {short(body)}",
                f"B's stub: {'RECEIVED: the receiver did not refuse it' if rec else 'nothing'}",
                "Read the answer: a refusal by B's receiver (a NACK relayed back) tests A-7; a refusal by "
                "A's own caller only shows the caller checks it"]


def check_4():
    """A facility's record is found in the registry by subscriber id alone (A-8)."""
    reg = env("BECKN_REGISTRY_URL").rstrip("/")
    b, key = env("B_SUBSCRIBER_ID"), env("B_KEY_ID")
    lines, found = [], False
    tries = [("id and key id (baseline)", f"{reg}/lookup/{b}/subscribers.beckn.one/{key}", False),
             ("id alone", f"{reg}/lookup/{b}/subscribers.beckn.one", True),
             ("id alone", f"{reg}/lookup/{b}", True)]
    for label, url, by_id in tries:
        status, body = http("GET", url, timeout=20)
        has_url = status == 200 and '"url"' in body
        found = found or (by_id and has_url)
        lines.append(f"{label}: GET {url} -> {status}; record with url: {'yes' if has_url else 'no'}; "
                     f"{short(body, 200)}")
    return found, lines


def check_5():
    """The audit export also carries the Sygnal traffic, with its context.action (CR-6)."""
    if "flag" not in STATE:
        check_1()
        check_2()
    recs = wait_for_audit(lambda r: str(ctx_of(r).get("action", "")).startswith("sygnal/"))
    actions = sorted({(r["service"], ctx_of(r).get("action"), r["attributes"].get("audit.direction")) for r in recs})
    return bool(recs), [f"{len(recs)} records of Sygnal messages"] + [f"{s}: {a} ({d})" for s, a, d in actions]


AUDIT_ITEMS = ["audit.direction", "http.response.status_code", "sender.id", "receiver.id", "parent_id", "checkSum"]


def check_6():
    """The request record carries http.response.status_code, sender.id and receiver.id (converter section 2)."""
    p = ids()
    confirm = beckn("confirm")
    s1, b1 = http("POST", f"{ONIX['a']}/bap/caller/confirm", confirm)
    got = wait_for_stub("b", "/beckn/confirm", confirm["context"]["messageId"])
    answer = beckn("on_confirm", confirm["context"]["transactionId"], confirm["context"]["messageId"])
    s2, b2 = http("POST", f"{ONIX['b']}/bpp/caller/on_confirm", answer)
    back = wait_for_stub("a", "/beckn/on_confirm", answer["context"]["messageId"])
    mid = confirm["context"]["messageId"]
    recs = wait_for_audit(lambda r: ctx_of(r).get("messageId") == mid and ctx_of(r).get("action") == "confirm")
    STATE["confirm_records"] = recs
    lines = [f"confirm: A's caller {s1} ({short(b1, 120)}); B's stub {'received' if got else 'nothing'}",
             f"on_confirm: B's caller {s2} ({short(b2, 120)}); A's stub {'received' if back else 'nothing'}",
             f"{len(recs)} audit records of the confirm"]
    ok = bool(recs)
    for r in recs:
        a = r["attributes"]
        lines.append(f"{r['service']} scope={r['scope']} " + ", ".join(f"{k}={a.get(k)}" for k in AUDIT_ITEMS))
    requests = [r for r in recs if r["attributes"].get("audit.direction") == "request" and r["service"] == "onix-a"]
    if not requests:
        return False, lines + ["no request record of the confirm at onix-a"]
    a = requests[0]["attributes"]
    ok = ok and all(a.get(k) not in (None, "") for k in AUDIT_ITEMS) and requests[0]["scope"] == "Beckn_ONIX"
    ok = ok and a.get("sender.id") == p["a"] and a.get("receiver.id") == p["b"]
    # D-30: one parent_id per process, from its first module (bapTxnReceiver), ending in POD_NAME.
    ok = ok and a.get("parent_id") == f"bap:{p['a']}:onix-a"
    lines.append("all attributes listed in converter section 2 are present, sender.id/receiver.id are A/B,"
                 " and parent_id is bap:<A>:onix-a (D-30)"
                 if ok else "an attribute is missing or differs from converter section 2 or D-30")
    return ok, lines


def check_7():
    """checkSum is a lower-case hex SHA-256."""
    if "confirm_records" not in STATE:
        check_6()
    sums = [r["attributes"].get("checkSum") for r in STATE.get("confirm_records", [])]
    ok = bool(sums) and all(isinstance(s, str) and re.fullmatch(r"[0-9a-f]{64}", s) for s in sums)
    return ok, [f"checkSum values: {sums}"]


def check_8():
    """A refused request gets a record with its refusal status."""
    unsigned = beckn("confirm")
    mid = unsigned["context"]["messageId"]
    status, body = http("POST", f"{ONIX['b']}/bpp/receiver/confirm", unsigned)  # no Authorization header
    recs = wait_for_audit(lambda r: ctx_of(r).get("messageId") == mid)
    codes = [(r["service"], r["attributes"].get("audit.direction"), r["attributes"].get("http.response.status_code"))
             for r in recs]
    ok = status is not None and 400 <= status < 500 and any(
        d == "request" and str(c).startswith("4") for _, d, c in codes)
    return ok, [f"unsigned confirm to B's receiver answered {status}: {short(body, 150)}",
                f"records: {codes or 'none'}"]


def check_9():
    """How long ONIX retries a failed export (D-15), and whether it waits for an export's answer."""
    return None, [
        "Manual. With the stack running:",
        "1. docker compose stop otel-collector",
        "2. docker compose run --rm trial check 6     (the confirm and on_confirm are sent; their export fails)",
        "3. Watch onix-a's log for export errors and retries: docker compose logs -f onix-a",
        "4. After 1, 2 and 5 minutes, docker compose start otel-collector, then rerun check 6's search:",
        "   do the records of step 2 arrive? Record the longest outage after which they still do.",
        "5. Ordering: whether ONIX sends the next export before the previous one is answered needs a slow "
        "receiver or ONIX's source (go.opentelemetry.io batch processor settings); note what was found."]


CHECKS = {str(i): globals()[f"check_{i}"] for i in range(1, 10)}


def run(which):
    names = list(CHECKS) if which == "all" else [which]
    failed = False
    for n in names:
        fn = CHECKS.get(n)
        if fn is None:
            sys.exit(f"no check {n}")
        try:
            ok, lines = fn()
        except Exception as e:  # report and go on with the next check
            ok, lines = False, [f"error: {type(e).__name__}: {e}"]
        verdict = "MANUAL" if ok is None else ("PASS" if ok else "FAIL")
        failed = failed or ok is False
        print(f"\n## Check {n}: {verdict}\n{fn.__doc__}")
        for line in lines:
            print(f"  - {line}")
    return 1 if failed else 0


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "render":
        render(sys.argv[2], sys.argv[3])
    elif len(sys.argv) == 3 and sys.argv[1] == "check":
        sys.exit(run(sys.argv[2]))
    else:
        sys.exit(__doc__)
