#!/usr/bin/env python3
"""Checks the contracts of the CCE Edge proof-of-concept specification set.

Run from anywhere:  python3 -I cce-edge-mvp/docs/contracts/tools/check.py
Needs: jsonschema (4.x), PyYAML.

What it checks:
  1. Every plan in examples/plans, a FHIR PlanDefinition, against
     schemas/plan-definition.schema.json and the rules P-2 to P-12 of
     plan-definition.md section 4 (P-6 is withdrawn).
  2. Every plan's offsets are in a unit the matcher accepts, within range (P-7).
  3. Every plan's conditions against a matrix of hand-off events: which steps each
     event completes (section 6.1).
  4. The example CloudEvent: the CloudEventMessage properties of
     beckn-cce-converter.md section 5, and its data against
     schemas/handoff-event.schema.json.
  5. The example Sygnal requests against the pinned Sygnal v0.9 OpenAPI document,
     and that the on_flag example answers the flag example.
  6. The ONIX audit fields file, onix/audit-fields.yaml, lists exactly the message
     paths the converter reads, for every hand-off action (beckn-cce-converter.md
     section 7).
"""
import json
import sys
from pathlib import Path

import jsonschema
import yaml

HERE = Path(__file__).resolve().parent
CONTRACTS = HERE.parent
SYGNAL_API = CONTRACTS / "sygnal" / "sygnal-coordination-apis.yaml"
AUDIT_FIELDS = CONTRACTS / "onix" / "audit-fields.yaml"

failures = []


def fail(msg):
    failures.append(msg)
    print("FAIL  " + msg)


def ok(msg):
    print("ok    " + msg)


def load(p):
    with open(p) as f:
        return json.load(f)


# ---------------------------------------------------------------- JSON logic
# The operators P-8 allows, with JSON logic's rules of truth and loose equality.
ALLOWED_OPS = {"var", "==", "!=", "and", "or", "!", "in", "if"}


def truthy(x):
    if isinstance(x, list):
        return len(x) > 0
    return bool(x) if x is not None else False


def loose_eq(a, b):
    if a is None or b is None:
        return a is None and b is None
    return a == b


def jl(expr, data):
    if isinstance(expr, list):
        return [jl(e, data) for e in expr]
    if not isinstance(expr, dict):
        return expr
    (op, args), = expr.items()
    if not isinstance(args, list):
        args = [args]
    if op == "var":
        cur = data
        for part in args[0].split("."):
            if not isinstance(cur, dict) or part not in cur:
                return None
            cur = cur[part]
        return cur
    if op == "==":
        return loose_eq(jl(args[0], data), jl(args[1], data))
    if op == "!=":
        return not loose_eq(jl(args[0], data), jl(args[1], data))
    if op == "!":
        return not truthy(jl(args[0], data))
    if op == "and":
        v = True
        for a in args:
            v = jl(a, data)
            if not truthy(v):
                return v
        return v
    if op == "or":
        v = False
        for a in args:
            v = jl(a, data)
            if truthy(v):
                return v
        return v
    if op == "in":
        needle, hay = jl(args[0], data), jl(args[1], data)
        if needle is None:
            return False
        return needle in hay if isinstance(hay, (list, str)) else False
    if op == "if":
        for i in range(0, len(args) - 1, 2):
            if truthy(jl(args[i], data)):
                return jl(args[i + 1], data)
        return jl(args[-1], data) if len(args) % 2 else None
    raise ValueError("operator not allowed: " + op)


def ops_and_vars(expr, ops, vars_):
    if isinstance(expr, list):
        for e in expr:
            ops_and_vars(e, ops, vars_)
    elif isinstance(expr, dict):
        for op, args in expr.items():
            ops.add(op)
            if op == "var":
                vars_.add(args if isinstance(args, str) else args[0])
            else:
                ops_and_vars(args, ops, vars_)


# ---------------------------------------------------------------- 1, 2: plans
EXT = "http://openphc.org/fhir/StructureDefinition/cce-edge-"
TOLERANCE = "http://openphc.org/fhir/StructureDefinition/tolerance-days"
UNIT_MINUTES = {"min": 1, "h": 60, "d": 24 * 60, "wk": 7 * 24 * 60}


def steps_of(plan):
    """plan-definition.md section 2: each action as the step the edge reads."""
    steps = []
    for a in plan["action"]:
        ext = {e["url"][len(EXT):]: e.get("valueCode", e.get("valueBoolean"))
               for e in a.get("extension", []) if e["url"].startswith(EXT)}
        tol = [e["valueInteger"] for e in a.get("extension", []) if e["url"] == TOLERANCE]
        s = {"id": a["id"], "required": a["requiredBehavior"] == "must",
             "when": json.loads(a["trigger"][0]["condition"]["expression"])}
        if ext.get("terminal"):
            s["terminal"] = True
        if tol:
            s["toleranceDays"] = tol[0]
        for k, f in (("state", "state"), ("deviation-type", "deviationType"), ("severity", "severity")):
            if k in ext:
                s[f] = ext[k]
        if a.get("relatedAction"):
            r = a["relatedAction"][0]
            s["after"] = {"step": r["actionId"], "value": r["offsetDuration"]["value"],
                          "unit": r["offsetDuration"]["unit"]}
        steps.append(s)
    # P-3: the entry step is the one required step without relatedAction
    for s in steps:
        if s["required"] and "after" not in s:
            s["entry"] = True
    return steps


def check_offset(after):
    """P-7: a whole number of minutes, hours, days or weeks, from PT1M to P366D."""
    if after["unit"] not in UNIT_MINUTES:
        raise ValueError("unit not accepted " + after["unit"])
    minutes = after["value"] * UNIT_MINUTES[after["unit"]]
    if not 1 <= minutes <= 366 * 24 * 60:
        raise ValueError(f"offset out of range {after['value']} {after['unit']}")
    return after["value"], after["unit"]


def role_of(when):
    """P-9: the condition is an `and` whose first operand is the role condition."""
    if isinstance(when, dict) and list(when) == ["and"] and when["and"]:
        first = when["and"][0]
        if (isinstance(first, dict) and list(first) == ["=="]
                and first["=="][0] == {"var": "event.role"} and first["=="][1] in ("SEEKER", "PROVIDER")):
            return first["=="][1]
    return None


def check_plan(path, plan_schema, handoff_fields):
    plan = load(path)
    name = path.name
    try:
        jsonschema.validate(plan, plan_schema)
    except jsonschema.ValidationError as e:
        fail(f"{name}: schema: {e.message}")
        return None
    errs = []
    try:
        steps = steps_of(plan)
    except ValueError as ex:
        fail(f"{name}: P-8 a condition is not JSON: {ex}")
        return None
    ids = [s["id"] for s in steps]
    by_id = {s["id"]: s for s in steps}
    if len(set(ids)) != len(ids):
        errs.append("P-2 duplicate step id")
    entries = [s for s in steps if s.get("entry")]
    if len(entries) != 1:
        errs.append("P-3 exactly one required step without relatedAction")
    elif entries[0].get("terminal"):
        errs.append("P-3 the entry step is terminal")
    roles = set()
    for s in steps:
        a = s.get("after")
        if a and a["step"] not in by_id:
            errs.append(f"P-4 {s['id']}: relatedAction names unknown step")
        if a and not s.get("required"):
            errs.append(f"P-5 {s['id']}: step with relatedAction is not must")
        if a:
            try:
                check_offset(a)
            except ValueError as ex:
                errs.append(f"P-7 {s['id']}: {ex}")
        ops, vars_ = set(), set()
        ops_and_vars(s["when"], ops, vars_)
        if ops - ALLOWED_OPS:
            errs.append(f"P-8 {s['id']}: operators {sorted(ops - ALLOWED_OPS)}")
        bad = [v for v in vars_ if not v.startswith("event.") or v[6:] not in handoff_fields]
        if bad:
            errs.append(f"P-8 {s['id']}: vars {bad}")
        role = role_of(s["when"])
        if role is None:
            errs.append(f"P-9 {s['id']}: condition does not start with the role condition")
        if role:
            roles.add(role)
        for k in ("deviationType", "severity", "toleranceDays"):
            if k in s and not a:
                errs.append(f"P-11 {s['id']}: {k} on a step without a deadline")
        for k in ("deviationType", "severity"):
            if a and k not in s:
                errs.append(f"P-11 {s['id']}: step with a deadline has no {k}")
    if len(roles) > 1:
        errs.append(f"P-9 steps name different roles: {sorted(roles)}")
    for s in steps:
        if s.get("terminal") and any(o.get("after", {}).get("step") == s["id"] for o in steps):
            errs.append(f"P-10 {s['id']}: terminal step is named by a relatedAction")
    # P-4: no cycle, every step with relatedAction reachable from the entry step
    if entries:
        reach, frontier = {entries[0]["id"]}, [entries[0]["id"]]
        while frontier:
            cur = frontier.pop()
            for s in steps:
                if s.get("after", {}).get("step") == cur and s["id"] not in reach:
                    reach.add(s["id"])
                    frontier.append(s["id"])
        for s in steps:
            if "after" in s and s["id"] not in reach:
                errs.append(f"P-4 {s['id']}: not reachable from the entry step, or in a cycle")
    states = [s["state"] for s in steps if "state" in s]
    if len(set(states)) != len(states):
        errs.append("P-12 duplicate state")
    if errs:
        for e in errs:
            fail(f"{name}: {e}")
        return None
    ok(f"{name}: schema and rules P-2 to P-12; offsets " + ", ".join(
        f"{s['id']}={check_offset(s['after'])}" for s in steps if "after" in s))
    plan["_steps"] = steps
    return plan


# ---------------------------------------------------------------- 3: matrix
def ev(action, direction, outcome, role="SEEKER", **kw):
    e = {"schema": "cce-edge/handoff-event/1", "participantId": "hmis-a.example.org",
         "role": role, "direction": direction, "outcome": outcome, "action": action,
         "referralId": "3e9b7c1a-5d2f-4a8e-9b6c-1f0e2d3c4b5a",
         "transactionId": "b1f0c2d3-e4a5-4b6c-9d7e-8f9a0b1c2d3e", "messageId": "m-1",
         "seekerId": "hmis-a.example.org", "providerId": "hmis-b.example.org",
         "observedAt": "2026-12-02T09:14:07Z", "adapter": "bap:hmis-a.example.org:onix-hmis-a"}
    e.update(kw)
    return e


R = "RECEIVED"
# (description, event, steps expected in each plan: routine, urgent, emergency, routine-demo)
MATRIX = [
    ("confirm, routine", ev("confirm", "SENT", "ACK", urgency="ROUTINE"), "placed", "", "", "placed"),
    ("confirm, no urgency", ev("confirm", "SENT", "ACK"), "placed", "", "", "placed"),
    ("confirm unanswered, urgent", ev("confirm", "SENT", "NO_RESPONSE", urgency="URGENT"), "", "placed", "", ""),
    ("confirm, emergency", ev("confirm", "SENT", "ACK", urgency="EMERGENCY"), "", "", "placed", ""),
    ("confirm refused", ev("confirm", "SENT", "NACK", urgency="ROUTINE"), "", "", "", ""),
    ("on_confirm", ev("on_confirm", R, "ACK"), "received", None, None, None),
    ("on_confirm declining", ev("on_confirm", R, "ACK", lifecycleState="PROVIDER_CANCELLED"), "received declined", None, None, None),
    ("on_status booking confirmed", ev("on_status", R, "ACK", lifecycleState="BOOKING_CONFIRMED"), "received accepted", None, None, None),
    ("on_status attended", ev("on_status", R, "ACK", lifecycleState="ATTENDED"), "received accepted attended", None, None, None),
    ("on_status no-show", ev("on_status", R, "ACK", lifecycleState="NO_SHOW"), "received accepted no_show", None, None, None),
    ("on_status closed", ev("on_status", R, "ACK", lifecycleState="CLOSED"), "received accepted attended completed", None, None, None),
    ("on_update complete", ev("on_update", R, "ACK", contractStatus="COMPLETE"), "received accepted attended completed", None, None, None),
    ("on_status refused", ev("on_status", R, "ACK", lifecycleState="CANCELLED", reasonCode="TARGET_REFUSED"), "received declined", None, None, None),
    ("on_status cancelled", ev("on_status", R, "ACK", lifecycleState="CANCELLED"), "received cancelled", None, None, None),
    ("cancel by seeker", ev("cancel", "SENT", "ACK"), "cancelled", None, None, None),
    # An answer with an urgency matches only that urgency's plans; one without matches every plan (L-16)
    ("on_confirm, routine", ev("on_confirm", R, "ACK", urgency="ROUTINE"), "received", "", "", "received"),
    ("on_status booking confirmed, urgent", ev("on_status", R, "ACK", lifecycleState="BOOKING_CONFIRMED", urgency="URGENT"), "", "received accepted", "", ""),
    ("on_status closed, emergency", ev("on_status", R, "ACK", lifecycleState="CLOSED", urgency="EMERGENCY"), "", "", "received accepted attended completed", ""),
    ("on_status refused, emergency", ev("on_status", R, "ACK", lifecycleState="CANCELLED", reasonCode="TARGET_REFUSED", urgency="EMERGENCY"), "", "", "received declined", ""),
    ("on_status no-show, routine", ev("on_status", R, "ACK", lifecycleState="NO_SHOW", urgency="ROUTINE"), "received accepted no_show", "", "", "received accepted no_show"),
    ("cancel by seeker, urgent", ev("cancel", "SENT", "ACK", urgency="URGENT"), "", "cancelled", "", ""),
    ("on_status, unknown urgency", ev("on_status", R, "ACK", lifecycleState="BOOKING_CONFIRMED", urgency="STAT"), "", "", "", ""),
    ("on_status refused by ONIX", ev("on_status", R, "NACK", lifecycleState="BOOKING_CONFIRMED"), "", None, None, None),
    ("provider side, on_status sent", ev("on_status", "SENT", "ACK", role="PROVIDER", lifecycleState="BOOKING_CONFIRMED"), "", None, None, None),
    ("provider side, confirm received", ev("confirm", R, "ACK", role="PROVIDER", urgency="ROUTINE"), "", "", "", ""),
]


def check_matrix(plans):
    order = ["referral-routine", "referral-urgent", "referral-emergency", "referral-routine-demo"]
    for desc, event, *expected in MATRIX:
        for slug, exp in zip(order, expected):
            plan = plans.get(slug)
            if plan is None:
                continue
            if exp is None:  # same as the routine plan
                exp = expected[0]
            got = [s["id"] for s in plan["_steps"] if truthy(jl(s["when"], {"event": event}))]
            want = exp.split()
            if sorted(got) != sorted(want):
                fail(f"matrix '{desc}' in {slug}: got {got}, want {want}")
                break
        else:
            ok(f"matrix '{desc}'")


# ---------------------------------------------------------------- 4: CloudEvent
CE_PROPS = {"specversion", "id", "source", "type", "subject", "time", "datacontenttype", "data",
            "correlationid", "sourceeventid", "protocolinstanceid", "protocoldefinitionid",
            "actionid", "facilityid", "facilityname"}


def check_cloudevent(path, handoff_schema):
    ce = load(path)
    errs = []
    if set(ce) - CE_PROPS:
        errs.append(f"properties not in CloudEventMessage: {sorted(set(ce) - CE_PROPS)}")
    for k in ("actionid", "protocolinstanceid", "protocoldefinitionid"):
        if k in ce:
            errs.append(f"{k} must not be set")
    if ce.get("datacontenttype") != "application/json":
        errs.append("datacontenttype must be application/json")
    d = ce.get("data", {})
    if ce.get("subject") != d.get("referralId"):
        errs.append("subject must be data.referralId")
    if ce.get("source") != d.get("participantId"):
        errs.append("source must be data.participantId")
    if ce.get("time") != d.get("observedAt"):
        errs.append("time must be data.observedAt")
    if ce.get("id") != f"{d.get('action')}/{d.get('messageId')}/{d.get('direction')}/{d.get('outcome')}":
        errs.append("id must be <action>/<messageId>/<direction>/<outcome>")
    try:
        jsonschema.validate(d, handoff_schema, format_checker=jsonschema.FormatChecker())
    except jsonschema.ValidationError as e:
        errs.append("data: " + e.message)
    for e in errs:
        fail(f"{path.name}: {e}")
    if not errs:
        ok(f"{path.name}: CloudEventMessage properties and hand-off event schema")


# ---------------------------------------------------------------- 5: Sygnal
def check_sygnal(examples):
    api = yaml.safe_load(SYGNAL_API.read_text())
    for name, path in examples:
        body = load(CONTRACTS / "examples" / name)
        action = body["context"]["action"]
        schema = api["paths"]["/" + action]["post"]["requestBody"]["content"]["application/json"]["schema"]
        doc = {"components": api["components"], **schema}
        try:
            jsonschema.validate(body, doc)
            ok(f"{name}: valid {action} request (Sygnal v0.9)")
        except jsonschema.ValidationError as e:
            fail(f"{name}: {e.message} at {list(e.absolute_path)}")


def check_answers(flag_name, on_flag_name):
    """sygnal-exchange.md 3.2: on_flag echoes the flag's messageId and transactionId, parties swapped."""
    flag, ans = (load(CONTRACTS / "examples" / n)["context"] for n in (flag_name, on_flag_name))
    bad = [k for k in ("messageId", "transactionId", "networkId") if flag[k] != ans[k]]
    if flag["senderId"] != ans["receiverId"] or flag["receiverId"] != ans["senderId"]:
        bad.append("senderId/receiverId not swapped")
    if bad:
        fail(f"{on_flag_name}: does not answer {flag_name}: {bad}")
    else:
        ok(f"{on_flag_name}: answers {flag_name} (same messageId and transactionId, parties swapped)")


# ---------------------------------------------------------------- 6: audit fields
CONVERTER_PATHS = [
    "context.action", "context.messageId", "context.transactionId",
    "context.bapId", "context.bppId",
    "message.contract.id", "message.contract.contractAttributes.coordinationId",
    "message.contract.status.code", "message.contract.contractAttributes.lifecycleState",
    "message.contract.contractAttributes.clinicalUrgencyTier",
    "message.contract.contractAttributes.deviation.reasonCode.code",
]


def check_audit_fields():
    af = yaml.safe_load(AUDIT_FIELDS.read_text())
    if af.get("mode") != "selective":
        fail("audit-fields.yaml: mode must be selective")
    for action in ["confirm", "on_confirm", "on_status", "on_update", "cancel"]:
        listed = set(af["selectedFields"].get(action, []))
        missing = [p for p in CONVERTER_PATHS if p not in listed]
        extra = sorted(listed - set(CONVERTER_PATHS))
        if missing or extra:
            fail(f"audit-fields.yaml {action}: missing {missing}, not read by the converter {extra}")
        else:
            ok(f"audit-fields.yaml {action}: lists exactly the paths the converter reads")


def main():
    plan_schema = load(CONTRACTS / "schemas" / "plan-definition.schema.json")
    handoff_schema = load(CONTRACTS / "schemas" / "handoff-event.schema.json")
    jsonschema.Draft202012Validator.check_schema(plan_schema)
    jsonschema.Draft202012Validator.check_schema(handoff_schema)
    handoff_fields = set(handoff_schema["properties"])
    plans = {}
    for p in sorted((CONTRACTS / "examples" / "plans").glob("*.json")):
        plan = check_plan(p, plan_schema, handoff_fields)
        if plan:
            plans[p.stem] = plan
    urls = [p["url"] for p in plans.values()]
    if len(set(urls)) != len(urls):
        fail("P-1 two plans share a url")
    check_matrix(plans)
    check_cloudevent(CONTRACTS / "examples" / "handoff-cloudevent--on_status-accepted.json", handoff_schema)
    check_sygnal([
        ("deviation-flag--accepted-overdue.json", None),
        ("deviation-on-flag--acknowledged.json", None),
    ])
    check_answers("deviation-flag--accepted-overdue.json", "deviation-on-flag--acknowledged.json")
    check_audit_fields()
    print()
    if failures:
        print(f"{len(failures)} check(s) failed")
        sys.exit(1)
    print("all checks passed")


if __name__ == "__main__":
    main()
