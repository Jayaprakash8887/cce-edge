# Audit converter

## 1. Purpose

ONIX writes an audit record for every Beckn message it carries, and exports these records over OpenTelemetry (OTLP). The audit converter, part of `cce-edge`, receives them. For each record of a referral hand-off, it builds a CloudEvent in the matcher's format (`U/event/CloudEventMessage.java`) and hands it to the matcher in the same process, by calling `MatcherEngine.processInboundEvent`, the method the matcher's Kafka consumer called (D-5).

The converter is a module of the edge: the package `org.openphc.cce.edge.converter`, in the edge's one application and its one image ([cce-edge-service.md](cce-edge-service.md) section 2). It keeps nothing of its own: no database tables, no files. There is no HTTP hop and no queue between the converter and the matcher.

```mermaid
flowchart LR
  O["ONIX (Beckn modules)"] -->|"OTLP logs (gRPC :4317)"| R["Receive an export"]
  subgraph EDGE["cce-edge"]
    subgraph COL["audit converter"]
      R --> F["Skip records (3.2)"]
      F --> X["Build the hand-off event (3.3)"]
      X --> C["Build the CloudEvent (4, 5)"]
      C --> S["Hand each event to the matcher (6)"]
    end
    S -->|"processInboundEvent, in-process"| M["Matcher"]
  end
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

- **CR-1:** the converter's OTLP port is reachable only inside the installation's network, so only the local ONIX can send it records.
- **CR-2:** the records of one export are handled in the order ONIX sent them, and the events built from them are handed to the matcher in that order, one after another, while the export is handled ([section 6](#6-delivery-to-the-matcher)). Several exports can be in progress at once, for example when the BAP and BPP modules run as separate processes, each with its own exporter; each export is handled on its own thread. An export is answered only when every event built from it has been processed by the matcher, or refused and skipped.

  Why wait before answering: until ONIX has its answer, ONIX still holds the records, and sends them again if the export fails. The converter keeps nothing on disk, so this is what keeps an event safe while the database is down (D-15).

### 3.2 Which records are skipped (CR-3, CR-4, CR-6, CR-7)

Each rule skips the records that do not concern the edge, and counts the skip under a reason (CR-12). The rules are applied in this order.

| Rule | Skips | Reason counted | Why |
|---|---|---|---|
| CR-3 | Records whose `audit.direction` is not `request` | `NOT_A_REQUEST` | ONIX writes two records for every HTTP exchange: one for the request, and one for its immediate HTTP answer (the ACK or NACK). The request record already carries the answer's status code, so the second record adds nothing. This answer is the synchronous ACK, not a Beckn callback: an `on_confirm` is a request of its own, with its own record |
| CR-4 | Records whose body is not JSON with a `context.action` | `NOT_AN_AUDIT_RECORD` | ONIX also writes a record for a message it refuses (section 2), with the body as it arrived. Such a body has not passed ONIX's checks, and can be any JSON or no JSON at all. The record's scope name is not checked: ONIX v1.9.4 exports only its audit records, all under `Beckn_ONIX`, so every record the converter receives is one |
| CR-6 | Actions other than those in `cce.edge.converter.handoffActions`: by default `confirm`, `on_confirm`, `on_status`, `on_update` and `cancel` | `NOT_A_HANDOFF` | Only these report referral stages. This also skips `search`, `select` and the rest, and the Sygnal traffic (`sygnal/*`) that passes through the same ONIX |
| CR-7 | Records where neither `sender.id` nor `receiver.id` is the facility this installation serves (`cce.edge.participantId`, D-31) | `UNKNOWN_PARTICIPANT` | The edge tracks only its own facility's referrals |

CR-7 also decides the event's direction. If the served participant is the sender, the event is `SENT`; if it is the receiver, `RECEIVED`.

The converter checks only what ONIX does not claim to do. It does not check that a record has a body, a time and attributes, because ONIX documents the form of its audit records. It does not check the values it copies either: ONIX validates every message it carries, so the referral id and the context fields are present and well formed (A-9). A code the plans do not know simply matches no plan step.

### 3.3 What the event may contain (CR-11, CR-12)

- **CR-11:** the hand-off event is built only from the fixed list of fields in section 4, with each value copied as ONIX exported it. The record body is never forwarded, stored or logged, not even in part. This keeps the edge's tables, and every Sygnal message, free of patient data (R-27). The converter does not depend on the audit fields file (section 7) for this: if ONIX exports a message in full, the converter still reads only the fields of section 4. Patient data in a record is acceptable, because the edge runs inside the facility's own infrastructure (D-26).
- **CR-12:** every skipped record is counted by its reason, in `cce_edge_converter_records_skipped_total{reason}`. An operator can then see from the metrics why records are not arriving. For example, many `UNKNOWN_PARTICIPANT` skips point to a wrong participant id in the configuration.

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

The matcher reads `U/event/CloudEventMessage`: the CloudEvents 1.0 attributes and CCE's own attributes. In the central CCE the event comes from Kafka as one flat JSON object. At the edge, the converter builds the same class and hands it to the matcher (C-13). The contract example shows the event as that JSON.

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

`time` is an `OffsetDateTime` in UTC; in the JSON form it is an RFC 3339 string.

## 6. Delivery to the matcher

The converter has no queue of its own. It hands each export's events to the matcher while it handles that export, so the matcher takes events at the rate ONIX exports them. Within an export, events are handed over in the export's order. A referral's events can still reach the matcher out of order, because ONIX writes an exchange's record when the exchange ends, and because exports in progress at once are handled at the same time (L-13). Delivery lanes, which would keep each referral's events in order across exports, are recorded for later ([decisions.md](decisions.md) section 4).

| Id | Rule |
|---|---|
| CR-13 | The converter hands each event of an export to the matcher, one after another, in the export's order, and answers the export when the last is handled (CR-2). For each event it does what the matcher's Kafka consumer did with a record: `FacilityService.upsertFacility(event)`, whose failure is only logged, then `MatcherEngine.processInboundEvent(event)`, in the matcher's own transaction. First it checks the event as [cce-edge-service.md](cce-edge-service.md) section 7 says. The matcher ignores an event it has already seen (`matcher_event_log` is unique on `cloudevents_id, source`), so an export that ONIX sends again does no harm |
| CR-14 | **Processed**, matched or not, or a repeat: the converter goes on to the next event. **Fails a check:** the event is refused, counted under `INVALID` and skipped. **Processing throws:** the matcher's transaction is rolled back, and the converter tries the event again, up to `cce.edge.converter.maxAttempts` times, waiting `cce.edge.converter.initialBackoff` and twice as long after each attempt. A retry is also how the second of two events of a new referral, processed at the same moment by two exports, joins the enrolment the first created (C-11). **Still throws, and the database is unavailable** (no connection, no transaction, or a transient database error): the export fails as retryable (gRPC `UNAVAILABLE`), so that ONIX sends it again; the export's later events are not handed over, because they come again with it. **Still throws, for another reason:** the event is refused, counted under `FAILED`, logged by its id, and skipped. Refused events are not kept: a refused event that matters shows as a stage never reached, as a lost record does (L-1) |

With the defaults, an event that keeps failing holds up its export for about 7.5 seconds of waiting, plus the attempts themselves. While the database is down each attempt fails within the pool's connection timeout of 3 seconds, so an export fails within about 25 seconds, well inside ONIX's 60-second export timeout (section 7, item 6). ONIX then sends the export again. If the database is down for longer than ONIX keeps retrying, the export's records are lost (D-15).

Throughput follows ONIX: each export's events are handed to the matcher as the export arrives. ONIX's audit exporter uses OpenTelemetry's default batching, one export a second of up to 512 records, so at the pilot's 10 events a second (N-2) an export carries about 10 events. Each event is processed in its own transaction. Two events of one referral in the same export, such as a `confirm` and its `on_confirm`, are processed in the export's order, which is the order in which ONIX finished the two exchanges (L-13).

**Scaling.** At pilot scale one edge is enough (N-2). The converter keeps no state, and scales with the edge: where the Beckn BAP and BPP modules run as separate ONIX processes, each has its own exporter, and both point `otlpEndpoint` at the edge. If the edge is the bottleneck, the edge needs replicas (N-5).

## 7. ONIX settings the converter needs

ONIX needs the following for its Beckn modules (BAP and BPP). Where the Beckn modules run as separate processes, each process needs them.

1. The `otelsetup` plug-in, exporting logs to the edge's converter:

   ```yaml
   plugins:
     otelsetup:
       id: otelsetup
       config:
         serviceName: "onix-facility-a"
         environment: "pilot"
         otlpEndpoint: "cce-edge:4317"
         enableLogs: "true"
         enableMetrics: "false"
         enableTracing: "false"
         auditFieldsConfig: "/app/config/audit-fields.yaml"
   ```

2. The audit fields file, [`contracts/onix/audit-fields.yaml`](contracts/onix/audit-fields.yaml). In `selective` mode it lists exactly the paths section 4 reads, so records stay small. If the file is missing or invalid when ONIX starts, ONIX exports messages in full. The converter still works, because it reads only the fields it needs (section 3.3).

3. `role` and `subscriberId` set on every module, so that `parent_id` is filled in. ONIX v1.9.4 builds one `parent_id` for the whole process, from the first module that has both. It has no setting to choose another. When later modules have another role, it logs `Multiple distinct role:subscriberID pairs found in modules ... consider explicit parent_id config`. Under D-22 this warning is expected (D-30).

4. `OTEL_EXPORTER_OTLP_LOGS_INSECURE=true` and `OTEL_EXPORTER_OTLP_INSECURE=true` in ONIX's environment. Without them, the export to the converter fails with `tls: first record does not look like a TLS handshake`. ONIX v1.9.4 asks its log exporter for a plaintext connection through a gRPC dial option. The exporter (`otlploggrpc` v0.22.0) adds its default TLS credentials after the caller's dial options, so TLS wins. The variables set the exporter's own plaintext option. The edge listens in plaintext, inside the installation's network only (CR-1). `otlpEndpoint` is `host:port`, without a scheme: ONIX refuses `http://...` (`too many colons in addr`).

5. `POD_NAME` in ONIX's environment, set to a name operators recognise: the compose service name, or in Kubernetes the pod name (`metadata.name`, through the downward API). It is the last part of `parent_id`. Without it, ONIX uses the host name, which for a compose container is a random id.

6. `OTEL_EXPORTER_OTLP_LOGS_TIMEOUT=60000` and `OTEL_BLRP_EXPORT_TIMEOUT=60000` in ONIX's environment, in milliseconds. By default ONIX's log exporter gives up on an export after 10 seconds, its own retries included, and drops the records. The converter answers an export only after the matcher has taken its events, which takes up to about 25 seconds when the database is down (CR-14). With the defaults, an outage of more than a few seconds therefore loses records. With 60 seconds, ONIX waits for the answer, and sends the export again after an `UNAVAILABLE`. Tried on ONIX v1.9.4 on 2026-12-17, when the converter was still a separate service: with the defaults, the events of a 24-second edge outage were lost; with these settings, those of a 27-second outage reached the edge once it was back. A longer outage can still lose records (L-1, D-15).

Before step 2 of the build order ([cce-edge-service.md](cce-edge-service.md) section 8), the team confirms on a running ONIX that:

- the request record carries `http.response.status_code`;
- `sender.id` and `receiver.id` are set as section 2 expects;
- `checkSum` is a lower-case hex SHA-256;
- a refused request gets a record with its refusal status;
- how long ONIX keeps retrying a failed export (D-15).

## 8. Configuration

The converter's keys are part of the edge's configuration ([cce-edge-service.md](cce-edge-service.md) section 4).

| Key | Default | Meaning |
|---|---|---|
| `cce.edge.participantId` | none, required | The served facility's subscriber id, the same for Beckn and Sygnal (D-24). One per installation (D-31). CR-7 |
| `cce.edge.converter.otlpPort` | `4317` | OTLP gRPC listener (CR-1) |
| `cce.edge.converter.handoffActions` | `confirm, on_confirm, on_status, on_update, cancel` | CR-6 |
| `cce.edge.converter.maxAttempts`, `cce.edge.converter.initialBackoff` | `5`, `PT0.5S` | CR-14 |

The edge does not start without the participant id.

## 9. Observability

The converter's metrics are served with the edge's, on its actuator.

| Metric | Meaning |
|---|---|
| `cce_edge_converter_records_received_total` | Records received |
| `cce_edge_converter_records_skipped_total{reason}` | CR-12 |
| `cce_edge_converter_events_processed_total{action}` | Events processed by the matcher, matched or not, or repeats |
| `cce_edge_converter_events_refused_total{reason}` | CR-14: `INVALID` or `FAILED`. Any rise is worth a look: the event's stage will look unreached |
| `cce_edge_converter_processing_failures_total{kind}` | Failed attempts, by `unavailable` (the database) or `failed` |
| `cce_edge_converter_exports_failed_total` | Exports answered `UNAVAILABLE`, for ONIX to send again. A rise means the database is down: alert on it |
| `cce_edge_converter_export_seconds` | Time to handle one export |

Logs carry record attributes and event ids, never a body.
