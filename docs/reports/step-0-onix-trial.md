# Step 0: ONIX trial report

| | |
|---|---|
| Status | Smoke run done on 2026-12-14 (facility A only, unregistered keys). Full run pending: needs two registered ids |
| Kit | [deploy/onix-trial/](../../deploy/onix-trial/README.md) |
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
| `parent_id` names the module that wrote a record | Smoke run: **no**, see finding F-3 |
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
| Records | Two, both at `onix-a`, scope `Beckn_ONIX`: one `audit.direction` `request`, one `response`, each with `http.response.status_code` `"401"` |
| Request record's attributes | `audit.direction`, `http.response.status_code`, `sender.id` (the claimed `context.senderId`), `receiver.id`, `parent_id`, `checkSum`, and also `message_id`, `transaction_id`, `log_uuid`, `http.request.error` |
| Request record's body | `context.action`, `context.messageId`, `context.transactionId` only: the `default` list of the audit fields file |
| `checkSum` | 64 lower-case hex characters |

So, before the full run: check 5 (Sygnal traffic carries `context.action`), check 7 (`checkSum` format) and check 8 (a refused request gets a record with its status) behave as the specification assumes, for a request refused at the receiver.

### Findings

| Id | Finding | Effect on the specification |
|---|---|---|
| F-1 | ONIX's OTLP gRPC exporter uses TLS by default, and `otelsetup` has no setting for it. Against a plaintext receiver the export fails: `tls: first record does not look like a TLS handshake`. A URL with `http://` in `otlpEndpoint` is refused (`too many colons in addr`). Setting `OTEL_EXPORTER_OTLP_INSECURE=true` and `OTEL_EXPORTER_OTLP_LOGS_INSECURE=true` in ONIX's environment makes it export in plaintext | beckn-cce-converter.md section 7 must add these two variables to ONIX's settings, or the converter must serve TLS. The kit sets them (`compose.yml`) |
| F-2 | `parent_id` is `<role>:<subscriberId>:<hostname>`, not `<role>:<subscriberId>` | beckn-cce-converter.md sections 2 and 4 (`adapter`) describe the format wrongly. The converter copies it, so only the description changes |
| F-3 | With BAP, BPP and Sygnal modules in one process (D-22), every record's `parent_id` carries the first module's role (`bap`), whatever module wrote it. ONIX warns: "Multiple distinct role:subscriberID pairs found in modules ... consider explicit parent_id config" | `adapter` can't tell the modules apart under D-22. The converter takes `role` from `bapId` and `bppId`, not from `parent_id`, so tracking is unaffected. Either accept it (change converter section 4) or find ONIX's explicit `parent_id` setting |
| F-4 | `http.response.status_code` is a string attribute, and the record time `timeUnixNano` a string of digits | The converter must parse both. No spec change |

## Captured records

The audit records of checks 5, 6 and 8, kept for PR-06's converter test fixtures. Link or paste them here; they hold no message bodies, only the fields of the audit fields file.

_pending_

## Follow-ups

- Spec changes for F-1, F-2 and F-3, in a follow-up PR (this PR is at its 15-file limit).
- The full run, with two registered ids, for checks 1 to 4, 6 and 9, and checks 5, 7 and 8 for messages that pass signature checks.
