# Step 0: ONIX trial

Before any edge code depends on them, this setup shows on two real ONIX v1.9.4 instances that the module layout, the Sygnal routing, signing and the audit export behave as the specification assumes. It is step 0 of the build order ([cce-edge-service.md](../../docs/cce-edge-service.md) section 8). A failed check is settled before step 1 starts.

The results go in [docs/reports/step-0-onix-trial.md](../../docs/reports/step-0-onix-trial.md).

## What runs

```mermaid
flowchart LR
  subgraph A["Facility A (seeker)"]
    OA["onix-a: six modules"]
    SA["stub-a"]
    RA[("redis-a")]
  end
  subgraph B["Facility B (provider)"]
    OB["onix-b: six modules"]
    SB["stub-b"]
    RB[("redis-b")]
  end
  T["trial (checks)"] -->|"callers"| OA
  T -->|"callers"| OB
  OA <-->|"Beckn and Sygnal, signed"| OB
  OA -->|"receiver routes"| SA
  OB -->|"receiver routes"| SB
  OA -->|"OTLP audit export"| C["otel-collector"]
  OB -->|"OTLP audit export"| C
  C --> F[("audit.jsonl")]
  T -.->|"reads"| F
  OA & OB -.->|"key lookup"| REG["DeDi registry"]
```

| Service | What it is |
|---|---|
| `onix-a`, `onix-b` | `fidedocker/onix-adapter:1.9.4`, one process per facility with six modules on port 8080 (D-22): `/bap/receiver/`, `/bap/caller/`, `/bpp/receiver/`, `/bpp/caller/` with the `HealthReferral` schemas, and `/sygnal/receiver/`, `/sygnal/caller/` with the pinned Sygnal v0.9 document (D-18). One subscriber id and key per facility (D-24) |
| `render-a`, `render-b` | Fill [onix.yaml](onix.yaml) and [routing/](routing/) from `.env` into a Docker volume, then exit. The rendered files hold private keys and never touch the host's disk |
| `redis-a`, `redis-b` | ONIX's cache, and its store of message signatures |
| `stub-a`, `stub-b` | [stub/stub.py](stub/stub.py): records every request ONIX routes to it and answers ACK. Its paths show the route a message took: `/beckn/<action>`, `/hmis/<action>` (the HMIS's Sygnal endpoint, where a flag goes) and `/edge/<action>` (the edge's Sygnal listener, where an `on_flag` goes) |
| `otel-collector` | Stands in for `beckn-cce-converter`: takes both audit exports over OTLP gRPC and writes them to `audit.jsonl` |
| `trial` | [trial.py](trial.py) `check <n\|all>`: sends the messages, reads the stubs and the audit file, prints evidence and a verdict. Started only with `docker compose run` |

The ONIX configuration is taken from the network's deployed one, `deploy-scripts-sygnal/k8s/beckn` (`onix-beckn/config/` and `onix/config/`). The header of [onix.yaml](onix.yaml) lists what differs and why.

## Before you start

1. **Two registered subscriber ids**, one for A and one for B. Each needs a record in the DeDi registry (`BECKN_REGISTRY_URL`) with:
   - its key id and signing public key, matching the keys in `.env`;
   - membership of `SYGNAL_NETWORK_ID`, and of `BECKN_NETWORK_ID` if you set one;
   - `url` set to its Sygnal receiver, as D-24 requires. The trial addresses messages itself, so the `url` matters only to check 4.

   Registering ids is done outside this repository, as for the network's other participants (`deploy-scripts-sygnal/one-click-installer/docs/beckn.md`). Using one id for all six modules is itself part of the trial: the deployed network has separate BAP and BPP records.

2. **The `HealthReferral` schemas**, from a checkout of `deploy-scripts-sygnal`: `k8s/beckn/onix-beckn/health-schema`. `schema.beckn.io` no longer serves them.

3. **Docker with Compose v2**, and outbound HTTPS to the registry and to `raw.githubusercontent.com` (the Beckn core schema).

## Run

```sh
cd deploy/onix-trial
cp .env.example .env              # fill in the ids, keys and paths
docker compose up -d
docker compose logs onix-a | grep -iE "audit|module|error"   # all six modules started, audit config loaded
docker compose run --rm trial check all
```

Two warnings in ONIX's log are expected: `schemav2validator ... non-canonical value ... "file"` (the Sygnal modules load a local document, as the deployed Sygnal adapters do) and `Multiple distinct role:subscriberID pairs found in modules` (ONIX builds one `parent_id` per process, D-30). `compose.yml` sets `OTEL_EXPORTER_OTLP_INSECURE` on ONIX, because without it ONIX's log exporter uses TLS (finding F-1), and `POD_NAME`, the last part of `parent_id`. Both are in [beckn-cce-converter.md](../../docs/beckn-cce-converter.md) section 7.

Run one check with `check <n>`. Checks 2, 5 and 7 run the check they build on if it hasn't run in the same call.

To keep the captured audit records, which PR-06 turns into converter test fixtures:

```sh
docker compose cp otel-collector:/out/audit.jsonl ./audit.jsonl   # not committed: copy the records you need
```

Stop with `docker compose down -v`. The `-v` also removes the rendered configuration.

## Checks

| # | Check | Spec | How |
|---|---|---|---|
| 1 | A `flag` sent through A's Sygnal caller reaches the stub behind B's `flag` route | sygnal-exchange.md section 6 | The flag example of the contracts, readdressed, posted to `onix-a/sygnal/caller/sygnal/deviation/flag`; B's stub must record it under `/hmis/` |
| 2 | B's `on_flag`, carrying the flag's `messageId`, reaches the stub behind A's `on_flag` route | D-20, section 3.2 | Posted to `onix-b/sygnal/caller/...on_flag`; A's stub must record it under `/edge/`. It also shows whether ONIX v1.9.4 accepts a callback that answers a Sygnal request |
| 3 | A message whose `context.senderId` isn't the signer is refused | A-7 | A flag signed by A that names B as sender. B's stub must not receive it. Read the answer to see which ONIX refused it |
| 4 | A facility's record is found in the registry by subscriber id alone | A-8 | Lookups of B with and without its key id. The edge knows a receiver's subscriber id, not its key id |
| 5 | The audit export also carries the Sygnal traffic, with a `context.action` the converter can skip | CR-6 | Sygnal records found in `audit.jsonl` |
| 6 | The request record carries `http.response.status_code`, `sender.id`, `receiver.id`, `audit.direction`, `parent_id` and `checkSum` | converter sections 2 and 7 | A `confirm` from A to B and B's `on_confirm`; the attributes of the `confirm`'s request record at `onix-a` |
| 7 | `checkSum` is a lower-case hex SHA-256 | converter section 7 | From check 6's records |
| 8 | A refused request gets a record with its refusal status | converter sections 2 and 7 | An unsigned `confirm` posted straight to B's receiver |
| 9 | How long ONIX retries a failed export, and whether it sends the next export before the previous one is answered | D-15, converter section 6 | Manual: `check 9` prints the steps |

A check prints `PASS`, `FAIL` or `MANUAL`, with its evidence. Copy the output into the report.
