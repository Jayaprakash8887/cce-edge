# Step 0: ONIX trial report

| | |
|---|---|
| Status | Smoke run done on 2026-12-14 (facility A only, unregistered keys). Full run pending: needs two registered ids |
| Setup | [deploy/onix-trial/](../../deploy/onix-trial/README.md) |
| ONIX | `fidedocker/onix-adapter:1.9.4` |
| Registry | _to fill: `BECKN_REGISTRY_URL`_ |
| Facilities | _to fill: A's and B's subscriber ids_ |
| Run on | _to fill: date, by whom_ |

Step 0 of the build order ([cce-edge-service.md](../cce-edge-service.md) section 8): a failed check is settled before step 1, either by a change to the specification or by a workaround agreed in this report.

## Layout

One ONIX process per facility with six modules and one subscriber id (D-22, D-24). Shown by checks 1, 2 and 6 passing on the same processes.

| Observation | Result |
|---|---|
| All six modules started, no configuration error in the log | Smoke run: yes. Six "Processor steps initialized" lines, `Server listening on :8080`, 24 local `HealthReferral` schemas preloaded, the Sygnal v0.9 document loaded (warning: schema type `file` is non-canonical, as on the deployed Sygnal adapters) |
| `audit config loaded` in the log of each ONIX | Smoke run: yes |
| `parent_id` names the module that wrote a record | Smoke run: **no** (finding F-3). Accepted: `adapter` names the process (D-30) |
| One registry record per facility serves the BAP, BPP and Sygnal modules | _pending_ |

## Checks

| # | Check | Spec | Result | Evidence | Decision if it failed |
|---|---|---|---|---|---|
| 1 | A `flag` through A's Sygnal caller reaches the stub behind B's `flag` route | sygnal-exchange.md section 6 | _pending_ | | |
| 2 | B's `on_flag`, carrying the flag's `messageId`, reaches the stub behind A's `on_flag` route | D-20 | _pending_ | | |
| 3 | A message whose `context.senderId` isn't the signer is refused | A-7 | _pending_ | | |
| 4 | A record is found in the registry by subscriber id alone | A-8 | _pending_ | | |
| 5 | The audit export carries the Sygnal traffic, with its `context.action` | CR-6 | _pending_ | | |
| 6 | The request record carries `http.response.status_code`, `sender.id`, `receiver.id`, `audit.direction`, `parent_id`, `checkSum` | converter sections 2, 7 | _pending_ | | |
| 7 | `checkSum` is a lower-case hex SHA-256 | converter section 7 | _pending_ | | |
| 8 | A refused request gets a record with its refusal status | converter sections 2, 7 | _pending_ | | |
| 9 | How long ONIX retries a failed export; whether it sends the next export before the previous one is answered | D-15, converter section 6 | _pending_ | | |

## Smoke run, 2026-12-14

Facility A alone (`onix-a`, `redis-a`, `stub-a`, `otel-collector`), with generated keys that no registry knows, so nothing could be signed and verified. It shows what ONIX does before any signature is checked. An unsigned, schema-valid `sygnal/deviation/flag` was posted to A's Sygnal receiver.

| Item | Observed |
|---|---|
| Answer | `401` NACK `AUT_SIGNATURE_MISSING` |
| Records | Two, both at `onix-a`, scope `Beckn_ONIX`: one `audit.direction` `request`, one `response`, each with `http.response.status_code` 401 (an `intValue`, which the collector's JSON file writes as `"401"`, see F-4) |
| Request record's attributes | `audit.direction`, `http.response.status_code`, `sender.id` (the claimed `context.senderId`), `receiver.id`, `parent_id`, `checkSum`, and also `message_id`, `transaction_id`, `log_uuid`, `http.request.error` |
| Request record's body | `context.action`, `context.messageId`, `context.transactionId` only: the `default` list of the audit fields file |
| `checkSum` | 64 lower-case hex characters |

So, before the full run: check 5 (Sygnal traffic carries `context.action`), check 7 (`checkSum` format) and check 8 (a refused request gets a record with its status) behave as the specification assumes, for a request refused at the receiver.

### Findings

The causes were found in ONIX's source at tag `v1.9.4` (commit `8c71a8c`, built the same day as the image).

| Id | Finding | Cause | Resolution |
|---|---|---|---|
| F-1 | Against a plaintext receiver, ONIX's audit export fails: `tls: first record does not look like a TLS handshake`. A URL with `http://` in `otlpEndpoint` is refused (`too many colons in addr`) | `otelsetup` passes a plaintext gRPC dial option to its log exporter. The exporter (`otlploggrpc` v0.22.0) adds its default TLS credentials after the caller's dial options, so TLS wins | `OTEL_EXPORTER_OTLP_INSECURE=true` and `OTEL_EXPORTER_OTLP_LOGS_INSECURE=true` in ONIX's environment: converter section 7, item 4, and `compose.yml`. The variables set the exporter's own plaintext option. Worth reporting to ONIX, whose fix is `otlploggrpc.WithInsecure()` |
| F-2 | `parent_id` is `<role>:<subscriberId>:<hostname>`, not `<role>:<subscriberId>` | ONIX appends `POD_NAME`, or the host name when it is not set | Converter sections 2 and 4 give the three-part form. Converter section 7, item 5, sets `POD_NAME`, and `compose.yml` sets it to `onix-a` and `onix-b`. Check 6 now expects `bap:<A>:onix-a` |
| F-3 | With BAP, BPP and Sygnal modules in one process (D-22), every record's `parent_id` carries the first module's role (`bap`), whatever module wrote it. ONIX warns: "Multiple distinct role:subscriberID pairs found in modules ... consider explicit parent_id config" | ONIX builds one `parent_id` per process at start-up, from the first module with a role and a subscriber id. v1.9.4 has no setting to choose another, whatever the warning suggests | Accepted (D-30): `adapter` names the process, for operators. The converter takes `role` from `bapId` and `bppId`, so tracking is unaffected. Converter section 7, item 3, notes the warning as expected |
| F-4 | `http.response.status_code` and `timeUnixNano` appeared as strings | Neither is a string. ONIX writes the status code as an integer attribute (`intValue`). The collector's file exporter uses the OTLP JSON encoding, which writes 64-bit integers as decimal strings. Over gRPC both are numbers | Converter section 2 says so. The converter's JSON reader (`POST /v1/logs`) takes both forms. Nothing else changes |

## Captured records

The audit records of checks 5, 6 and 8, kept for PR-06's converter test fixtures. Link or paste them here; they hold no message bodies, only the fields of the audit fields file.

_pending_

## Follow-ups

- Report F-1 to ONIX: its log exporter ignores the plaintext dial option.
- The full run, with two registered ids, for checks 1 to 4, 6 and 9, and checks 5, 7 and 8 for messages that pass signature checks.
