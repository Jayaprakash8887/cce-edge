# beckn-cce-converter

## 1. Purpose

ONIX writes an audit record for every Beckn message it carries, and exports these records over OpenTelemetry (OTLP). `beckn-cce-converter` receives them. For each record of a referral hand-off, it builds a CloudEvent in the matcher's format (`U/event/CloudEventMessage.java`) and posts it to `cce-edge` over HTTP (D-5).

The converter keeps no database. It runs beside the ONIX of each installation: usually one converter, or more where needed ([section 6](#6-delivery-to-the-edge)).

```mermaid
flowchart LR
  O["ONIX (Beckn modules)"] -->|"OTLP logs (gRPC :4317)"| R["Receive an export"]
  subgraph COL["beckn-cce-converter"]
    R --> F["Skip records (3.2)"]
    F --> X["Build the hand-off event (3.3)"]
    X --> C["Build the CloudEvent (4, 5)"]
    C --> S["Post each event as its export is handled (6)"]
  end
  S -->|"POST /edge/v1/events"| E["cce-edge"]
  S -.->|"events the edge cannot process"| D[("dead-letter file")]
```

## 2. Input

The converter implements the OTLP logs service, `opentelemetry.proto.collector.logs.v1.LogsService/Export`, over gRPC. This is what ONIX v1.9.4 uses, and the only way it exports. An OpenTelemetry Collector placed in front of the converter later (L-1) would forward over gRPC too. OTLP over HTTP is recorded for later ([decisions.md](decisions.md) section 4).

ONIX writes two records for each message: one for the request and one for the answer. The converter uses the request record only. It reads these items:

| Record item | Where | Used for |
|---|---|---|
| Body | `body.stringValue` | The Beckn message as JSON, reduced to the paths of the audit fields file (section 7) |
| Time | `timeUnixNano` | `observedAt`: when ONIX handled the message |
| `audit.direction` | attribute | Only `request` records are used |
| `http.response.status_code` | attribute | `outcome` |
| `sender.id`, `receiver.id` | attributes | The served participant, and `direction` |
| `parent_id` | attribute | `adapter`: the ONIX process that wrote the record, as `<role>:<subscriberId>:<podName>` (section 7). For operators only (D-30) |
| `checkSum` | attribute | `evidenceHash`: SHA-256 of the request body |

`timeUnixNano` and `http.response.status_code` are integers: a `fixed64` and an `intValue`, and over gRPC they arrive as numbers. The OTLP JSON encoding, which an OpenTelemetry Collector's file exporter writes, shows them as decimal strings; the converter's test fixtures are kept in that form.

ONIX writes a record for every request it handles, including one it refuses. A refused request's record carries the refusal status, such as `400` or `401`, and the body as it was received. Only a request whose body ONIX cannot read at all gets no record.

## 3. Processing rules

### 3.1 How records are taken in (CR-1, CR-2)

- **CR-1:** the converter's OTLP ports are reachable only inside the installation's network, so only the local ONIX can send it records.
- **CR-2:** the records of one export are handled in the order ONIX sent them, and the events built from them are posted to the edge while the export is handled, all at the same time ([section 6](#6-delivery-to-the-edge)). Several exports can be in progress at once, for example when the BAP and BPP modules run as separate processes, each with its own exporter; their events are posted at the same time too. An export is answered only when every event built from it has been accepted by the edge or written to the dead-letter file.

  Why wait before answering: until ONIX has its answer, ONIX still holds the records, and sends them again if the export fails. The converter keeps nothing on disk except dead letters, so this is what keeps an event safe while the edge is down (D-15).

### 3.2 Which records are skipped (CR-3, CR-4, CR-6, CR-7)

Each rule skips the records that do not concern the edge, and counts the skip under a reason (CR-12). The rules are applied in this order.

| Rule | Skips | Reason counted | Why |
|---|---|---|---|
| CR-3 | Records whose `audit.direction` is not `request` | `NOT_A_REQUEST` | ONIX writes two records for every HTTP exchange: one for the request, and one for its immediate HTTP answer (the ACK or NACK). The request record already carries the answer's status code, so the second record adds nothing. This answer is the synchronous ACK, not a Beckn callback: an `on_confirm` is a request of its own, with its own record |
| CR-4 | Records whose body is not JSON with a `context.action` | `NOT_AN_AUDIT_RECORD` | ONIX also writes a record for a message it refuses (section 2), with the body as it arrived. Such a body has not passed ONIX's checks, and can be any JSON or no JSON at all. The record's scope name is not checked: ONIX v1.9.4 exports only its audit records, all under `Beckn_ONIX`, so every record the converter receives is one |
| CR-6 | Actions other than those in `converter.handoffActions`: by default `confirm`, `on_confirm`, `on_status`, `on_update` and `cancel` | `NOT_A_HANDOFF` | Only these report referral stages. This also skips `search`, `select` and the rest, and the Sygnal traffic (`sygnal/*`) that passes through the same ONIX |
| CR-7 | Records where neither `sender.id` nor `receiver.id` is the facility this installation serves (`converter.participantId`, D-31) | `UNKNOWN_PARTICIPANT` | The edge tracks only its own facility's referrals |

CR-7 also decides the event's direction. If the served participant is the sender, the event is `SENT`; if it is the receiver, `RECEIVED`.

The converter checks only what ONIX does not claim to do. It does not check that a record has a body, a time and attributes, because ONIX documents the form of its audit records. It does not check the values it copies either: ONIX validates every message it carries, so the referral id and the context fields are present and well formed (A-9). A code the plans do not know simply matches no plan step.

### 3.3 What the event may contain (CR-11, CR-12)

- **CR-11:** the hand-off event is built only from the fixed list of fields in section 4, with each value copied as ONIX exported it. The record body is never forwarded, stored or logged, not even in part. This keeps the edge's tables, and every Sygnal message, free of patient data (R-27). The converter does not depend on the audit fields file (section 7) for this: if ONIX exports a message in full, the converter still reads only the fields of section 4. Patient data in a record is acceptable, because the converter runs inside the facility's own infrastructure (D-26).
- **CR-12:** every skipped record is counted by its reason, in `beckn_cce_converter_records_skipped_total{reason}`. An operator can then see from the metrics why records are not arriving. For example, many `UNKNOWN_PARTICIPANT` skips point to a wrong participant id in the configuration.

## 4. The hand-off event

The hand-off event describes one hand-off message. It is a flat JSON object with only the fields below, and it becomes the CloudEvent's `data`. Its schema is [contracts/schemas/handoff-event.schema.json](contracts/schemas/handoff-event.schema.json).

| Field | Required | Taken from | Content |
|---|---|---|---|
| `schema` | yes | Constant | `cce-edge/handoff-event/1` |
| `participantId` | yes | Configuration, CR-7 | The served participant's subscriber id. It is the same for Beckn and Sygnal (D-24) |
| `role` | yes | The participant compared with `context.bapId` and `context.bppId` | `SEEKER` when the participant is the BAP side, `PROVIDER` when it is the BPP side |
| `direction` | yes | `sender.id` | `SENT` when the served participant sent the message, `RECEIVED` otherwise |
| `outcome` | yes | `http.response.status_code` | `ACK` for 200 to 299. `NO_RESPONSE` for 408, 429, and 500 and above. `NACK` for any other 400 to 499, and for any other code or none, which ONIX v1.9.4 does not write: it always records the code it answered, starting from 200 |
| `action` | yes | `context.action` | `confirm`, `on_confirm`, `on_status`, `on_update` or `cancel` |
| `referralId` | yes | `contractAttributes.coordinationId`, else `contract.id` | Becomes the CloudEvent `subject` |
| `transactionId` | yes | `context.transactionId` | |
| `messageId` | yes | `context.messageId` | |
| `seekerId`, `providerId` | yes | `context.bapId`, `context.bppId` | The Beckn subscriber ids of the two parties |
| `lifecycleState` | no | `contractAttributes.lifecycleState` | |
| `contractStatus` | no | `contract.status.code` | |
| `urgency` | no | `contractAttributes.clinicalUrgencyTier` | Absent when the message has none |
| `reasonCode` | no | `contractAttributes.deviation.reasonCode.code` | |
| `observedAt` | yes | `timeUnixNano` | RFC 3339, UTC |
| `evidenceHash` | no | `checkSum` | `{ "algorithm": "SHA-256", "value": "<hex>" }` |
| `adapter` | yes | `parent_id` | Copied as is: `<role>:<subscriberId>:<podName>` of the ONIX process. With all modules in one process (D-22), `<role>` is that of the first module in ONIX's configuration, whichever module wrote the record, so nothing reads the role from it (D-30). `role` above comes from `context.bapId` and `context.bppId` |

Example: [contracts/examples/handoff-cloudevent--on_status-accepted.json](contracts/examples/handoff-cloudevent--on_status-accepted.json).

## 5. Conversion to the matcher's format

The matcher reads `U/event/CloudEventMessage`: the CloudEvents 1.0 attributes and CCE's own attributes, as one flat JSON object. In the central CCE this JSON comes from Kafka. At the edge, `POST /edge/v1/events` reads the same JSON into the same class (C-13). So the property names must match the class.

| `CloudEventMessage` property | Value | Why |
|---|---|---|
| `specversion` | `1.0` | |
| `id` | `<action>/<messageId>/<direction>/<outcome>` | Together with `source`, this is how the matcher spots a repeated event (`matcher_event_log` is unique on `cloudevents_id, source`). An `on_confirm` reuses its `confirm`'s `messageId`, so the action is part of the id. A retried send that ends `ACK` after a `NO_RESPONSE` is a separate event |
| `source` | `participantId` | The served participant. Also stored as `step_instance.completed_by_source` |
| `type` | `network.sygnal.handoff.<action>` | For people reading the events. The matcher does not use it |
| `subject` | `referralId` | The matcher tracks one enrolment per `subject`, so each referral is tracked on its own (D-2) |
| `time` | `observedAt` | The matcher takes `time` as the moment the event happened (`MatcherEngine.resolveOccurredAt`), because `datacontenttype` is not FHIR. Every completion and due date is therefore on network time |
| `datacontenttype` | `application/json` | Not FHIR. The matcher then skips its FHIR-only steps, and only plan step conditions can match the event |
| `correlationid` | `transactionId` | |
| `data` | The hand-off event of section 4 | What plan step conditions read, as `event.<field>` |
| `sourceeventid`, `facilityid`, `facilityname` | not set | `FacilityService.upsertFacility` then does nothing |
| `actionid`, `protocolinstanceid`, `protocoldefinitionid` | not set | Setting `actionid` would skip matching (`MatcherEngine.processExplicitMatch`) |

Times are written as RFC 3339 strings, which the matcher reads into `OffsetDateTime`.

## 6. Delivery to the edge

The converter has no queue of its own. It posts each export's events while it handles that export, all at the same time, so it sends events to the edge at the rate ONIX exports them. The edge can therefore receive a referral's events out of order (L-13). Delivery lanes, which would keep each referral's events in order, are recorded for later ([decisions.md](decisions.md) section 4).

| Id | Rule |
|---|---|
| CR-13 | The converter posts all of an export's events at the same time, without waiting for one answer before it posts the next, and waits for every answer before it answers the export (CR-2). The events of exports in progress at the same time are posted at the same time too. Each post goes to `edge.url` (default `http://cce-edge:8090/edge/v1/events`), with `Content-Type: application/cloudevents+json` and the header `X-API-Key: <edge.apiKey>` |
| CR-14 | The converter acts on the edge's answer. **`2xx`:** accepted, including a repeat. **`400`:** the edge cannot take the event; the converter writes it to the dead-letter file with reason `REJECTED` and goes on. **`401` or `403`:** the key is wrong and every event would fail; the export is failed as retryable and the alert metric is set. **`5xx`:** the edge could not process the event; the converter retries it up to `edge.maxAttempts` times, waiting longer each time from `edge.initialBackoff`, then writes it to the dead-letter file with reason `FAILED` and goes on. **Timeout** (no answer within `edge.timeout`): the edge is up but slow on this event; the converter retries it the same way as a `5xx`, then writes it to the dead-letter file with reason `TIMEOUT` and goes on. With the defaults, one slow event holds up ONIX's answer for its export for about 30 seconds at most; the export's other events are not held up. If the edge did process the event before the converter gave up, replaying it later does nothing, because the edge ignores it as a repeat. **Connection refused or edge unreachable:** the edge is not there; the converter retries the same way, and if every attempt fails, the export is failed as retryable (gRPC `UNAVAILABLE`), so that ONIX sends it again. Its other events are not dead-lettered, because ONIX will send them again; events of other exports are posted as usual. The edge ignores the events of that export it had already accepted, as repeats. **Any other answer:** another `4xx` is handled as `400`, except `408` and `429`, which are handled as `5xx`, as is any other code |
| CR-15 | The dead-letter file, `edge.deadLetterDir/events-<date>.jsonl`, holds one line per event: the CloudEvent, the reason, the last status and the time. After fixing the cause, an operator replays it with the converter's `replay-dead-letters` command. The command posts each line's CloudEvent to the edge again, unchanged, one at a time and in order. It handles each answer as CR-14 says, with the same retries; a line still not accepted is reported and the next one follows, and a refused key or an unreachable edge stops the replay. It only reads the file, so a second replay posts repeats, which the edge ignores. It exits non-zero if any line was not accepted |

Throughput follows ONIX: each export's events are posted as the export arrives. ONIX's audit exporter uses OpenTelemetry's default batching, one export a second of up to 512 records, so at the pilot's 10 events a second (N-2) an export puts about 10 posts in progress at once. A much larger export puts as many posts in progress, more than the edge's web and database pools can serve together; the extra posts wait on the edge, and those that wait past `edge.timeout` are retried (CR-14). An edge that is slow on one event holds up ONIX's answer for that export for about 30 seconds at most, after which the slow event is dead-lettered (CR-14). A `TIMEOUT` dead letter replayed later reaches the edge after the referral's later events, as with any replay (L-13).

The edge receives several posts at once, and processes them in any order. Each event is processed in its own transaction, and C-11 covers two events of a new referral racing to create an enrolment. Two events of one referral in the same export, such as a `confirm` and its `on_confirm`, can be processed in either order, with the effects of L-13.

**Scaling.** At pilot scale one converter is enough (N-2). The converter keeps no state except its dead-letter directory, so it can be scaled in two ways:

1. **One converter per ONIX process.** ONIX has four modules (D-22), and only the Beckn BAP and BPP modules' records are used. Where these two modules run as separate processes, each process has its own audit exporter, and each can point `otlpEndpoint` at its own converter. The converters share nothing, and each replays its own dead letters. This gives at most two converters per installation. Where all modules run in one ONIX process, there is a single exporter, and this option does not apply.
2. **Several converters behind one endpoint.** This needs a load balancer that understands gRPC: ONIX keeps one long-lived HTTP/2 connection to its endpoint, which a plain connection-level balancer would send to a single converter.

If the edge is the bottleneck, adding converters does not help; the edge needs replicas (N-5).

## 7. ONIX settings the converter needs

ONIX needs the following for its Beckn modules (BAP and BPP). Where the Beckn modules run as separate processes, each process needs them.

1. The `otelsetup` plug-in, exporting logs to the converter:

   ```yaml
   plugins:
     otelsetup:
       id: otelsetup
       config:
         serviceName: "onix-facility-a"
         environment: "pilot"
         otlpEndpoint: "beckn-cce-converter:4317"
         enableLogs: "true"
         enableMetrics: "false"
         enableTracing: "false"
         auditFieldsConfig: "/app/config/audit-fields.yaml"
   ```

2. The audit fields file, [`contracts/onix/audit-fields.yaml`](contracts/onix/audit-fields.yaml). In `selective` mode it lists exactly the paths section 4 reads, so records stay small. If the file is missing or invalid when ONIX starts, ONIX exports messages in full. The converter still works, because it reads only the fields it needs (section 3.3).

3. `role` and `subscriberId` set on every module, so that `parent_id` is filled in. ONIX v1.9.4 builds one `parent_id` for the whole process, from the first module that has both. It has no setting to choose another. When later modules have another role, it logs `Multiple distinct role:subscriberID pairs found in modules ... consider explicit parent_id config`. Under D-22 this warning is expected (D-30).

4. `OTEL_EXPORTER_OTLP_LOGS_INSECURE=true` and `OTEL_EXPORTER_OTLP_INSECURE=true` in ONIX's environment. Without them, the export to the converter fails with `tls: first record does not look like a TLS handshake`. ONIX v1.9.4 asks its log exporter for a plaintext connection through a gRPC dial option. The exporter (`otlploggrpc` v0.22.0) adds its default TLS credentials after the caller's dial options, so TLS wins. The variables set the exporter's own plaintext option. The converter listens in plaintext, inside the installation's network only (CR-1). `otlpEndpoint` is `host:port`, without a scheme: ONIX refuses `http://...` (`too many colons in addr`).

5. `POD_NAME` in ONIX's environment, set to a name operators recognise: the compose service name, or in Kubernetes the pod name (`metadata.name`, through the downward API). It is the last part of `parent_id`. Without it, ONIX uses the host name, which for a compose container is a random id.

6. `OTEL_EXPORTER_OTLP_LOGS_TIMEOUT=60000` and `OTEL_BLRP_EXPORT_TIMEOUT=60000` in ONIX's environment, in milliseconds. By default ONIX's log exporter gives up on an export after 10 seconds, its own retries included, and drops the records. The converter answers an export only after delivery, which takes up to about 30 seconds when the edge is slow or unreachable (CR-14). With the defaults, an edge outage of more than a few seconds therefore loses records: ONIX has dropped them, and the converter has not dead-lettered them, because it expects ONIX to send them again. With 60 seconds, ONIX waits for the converter's answer, and sends the export again after an `UNAVAILABLE`. Tried on ONIX v1.9.4 on 2026-12-17: with the defaults, the events of a 24-second edge outage were lost; with these settings, those of a 27-second outage reached the edge once it was back. A longer outage can still lose records (L-1, D-15).

Before step 2 of the build order ([cce-edge-service.md](cce-edge-service.md) section 8), the team confirms on a running ONIX that:

- the request record carries `http.response.status_code`;
- `sender.id` and `receiver.id` are set as section 2 expects;
- `checkSum` is a lower-case hex SHA-256;
- a refused request gets a record with its refusal status;
- how long ONIX keeps retrying a failed export (D-15).

## 8. Configuration

| Key | Default | Meaning |
|---|---|---|
| `converter.otlp.grpcPort` | `4317` | OTLP gRPC listener |
| `converter.handoffActions` | `confirm, on_confirm, on_status, on_update, cancel` | CR-6 |
| `converter.participantId` | none, required | The served facility's subscriber id, the same for Beckn and Sygnal (D-24). One per installation (D-31) |
| `edge.url`, `edge.apiKey`, `edge.timeout` | `http://cce-edge:8090/edge/v1/events`, required, `PT5S` | CR-13 |
| `edge.maxAttempts`, `edge.initialBackoff` | `5`, `PT0.5S` | CR-14 |
| `edge.deadLetterDir` | `/var/lib/beckn-cce-converter/dead-letter` | CR-15 |
| `server.port` | `8080` | Actuator: health, and the metrics of section 9. Separate from the OTLP ports |

The converter does not start without the participant id, an edge URL and a key.

## 9. Observability

| Metric | Meaning |
|---|---|
| `beckn_cce_converter_records_received_total` | Records received |
| `beckn_cce_converter_records_skipped_total{reason}` | CR-12 |
| `beckn_cce_converter_events_delivered_total{action}` | Events accepted by the edge |
| `beckn_cce_converter_dead_letters_total{reason}` | CR-15: `REJECTED`, `FAILED` or `TIMEOUT`. A rise in `TIMEOUT` means the edge is slow or hung: alert on it |
| `beckn_cce_converter_delivery_failures_total{kind}` | Failed posts, by `unavailable`, `timeout`, `rejected`, `failed` or `unauthorised` |
| `beckn_cce_converter_export_seconds` | Time to handle one export |

`GET /actuator/health` reports `DOWN` when the edge has been unreachable for more than one minute. Logs carry record attributes and event ids, never a body.
