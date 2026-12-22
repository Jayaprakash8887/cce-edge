# Requirements, acceptance and limits

## 1. Functional requirements

### 1.1 Converter

| Id | Requirement | Detail |
|---|---|---|
| R-1 | The converter receives ONIX's audit log export over OTLP gRPC | [beckn-cce-converter.md](beckn-cce-converter.md) section 2 |
| R-2 | The converter uses only request records of referral hand-offs of the served participant | CR-3, CR-4, CR-6, CR-7 |
| R-3 | The converter builds a hand-off event from the fixed fields of section 4 of that file, copying the values as ONIX exported them | CR-11; A-9 |
| R-4 | The converter converts each hand-off event to the matcher's `CloudEventMessage` format | Section 5 of that file |
| R-5 | The converter hands each export's events to the matcher in the same process, in the export's order, with no queue of its own. It retries an event whose processing fails, refuses and skips an event it cannot process, fails the export while the database is unavailable so that ONIX sends it again, and answers ONIX only after the matcher has taken the export's events | CR-2, CR-13, CR-14 |

### 1.2 Events without Kafka

| Id | Requirement | Detail |
|---|---|---|
| R-6 | The edge has no HTTP endpoint for events. The converter, a module of the edge, hands each event to the matcher's `processInboundEvent` in the same process | C-13; [cce-edge-service.md](cce-edge-service.md) section 7 |
| R-7 | The edge connects to no Kafka broker and needs none to run. The Kafka client libraries stay on its classpath | C-12 |

### 1.3 Plans

| Id | Requirement | Detail |
|---|---|---|
| R-9 | Plans are FHIR PlanDefinitions with the edge's extensions. They are posted to the reused protocol service, which stores them in `protocol_definition`, and the matcher tracks referrals against them | C-5; [plan-definition.md](plan-definition.md) |
| R-10 | The protocol service refuses a plan that fails its checks, and stores nothing. Every plan is checked against rules P-1 to P-12 in CI (`PlanRulesTest`) before it is posted, and `scripts/post-plans.sh` posts only plans from the repository | [plan-definition.md](plan-definition.md) section 4 |
| R-11 | A new version of a plan is posted only when every deadline of the previous version has been judged, and the previous version is retired first. The new version sets the deadlines of referrals placed after the matcher's next cache refresh | [plan-definition.md](plan-definition.md) section 7, D-19 |

### 1.4 Tracking

| Id | Requirement | Detail |
|---|---|---|
| R-12 | A referral is enrolled keyed by the referral id, and its deadlines start when its `confirm` completes the entry step of its urgency's plan | D-2, D-6 |
| R-14 | A completed step creates the plan's next required steps, due at the plan's offsets from that completion | Reused; [cce-edge-service.md](cce-edge-service.md) section 6 |
| R-15 | The edge judges each step with a deadline `MET`, `OVERDUE` or `MISSED` with the reused SLA evaluator, and records a deviation for `OVERDUE` and for `MISSED` | Reused; D-16 |
| R-16 | The edge sends no deviation for a referral whose terminal step is completed, and closes any it has sent | C-14; L-8 |
| R-17 | Every time a step is completed or judged is network time: the `observedAt` of the hand-off event | [beckn-cce-converter.md](beckn-cce-converter.md) section 5 |

### 1.5 Sygnal exchange

| Id | Requirement | Detail |
|---|---|---|
| R-18 | When a step with a deadline goes `OVERDUE` in a referral that has not ended (R-16), the seeker's edge records a Sygnal deviation and sends a `sygnal/deviation/flag` to the counter-party through its ONIX, addressed from the counter-party's record in the network's DeDi registry (D-24, D-36). If the counter-party has no record there or is not `live`, the flag fails and the deviation stays recorded | [sygnal-exchange.md](sygnal-exchange.md) section 2 |
| R-20 | When a flagged step is completed, or its referral's terminal step is completed, the edge closes the deviation. It sends the flag again with `reporterStatus` `CLOSED` to the counter-party, unless its first flag failed, and to Case Management if the deviation was escalated | Section 2.2 of that file |
| R-28 | When the step of an open deviation goes `MISSED`, the edge sends the same report to Case Management, which is a dummy participant in this work | Section 2.1 of that file |
| R-21 | A flag raised against the facility goes to its HMIS, not to the edge (D-23). The edge refuses a flag with `400` NACK `INVALID_CONTEXT` | Section 3 of that file |
| R-22 | An edge that receives an `on_flag` for a deviation it raised records the respondent's status, and changes nothing else. An `on_flag` for an unknown deviation is refused with a `4xx` NACK | Section 3.1 of that file; O-11, O-12 |
| R-24 | Every outgoing message is queued in the same transaction as the change that causes it, and sent with retry. The flags of one deviation to one receiver are sent in order | Section 5 of that file |

### 1.6 Privacy

| Id | Requirement | Detail |
|---|---|---|
| R-27 | No patient data leaves the installation: a deviation report holds only the fields of [sygnal-exchange.md](sygnal-exchange.md) section 2.4. Inside the installation, the converter may receive patient data when ONIX exports a message in full (D-26), but the hand-off event, and so the edge's tables, hold only the fields of [beckn-cce-converter.md](beckn-cce-converter.md) section 4, and the edge, its converter included, logs no record body. ONIX's own log may hold patient data (D-34) | CR-11; AT-9 |

## 2. Non-functional requirements

| Id | Requirement |
|---|---|
| N-1 | Java 21, Spring Boot 4.2.x, Jackson 3 and PostgreSQL 16, as the reused services at `release-2.1.0`. The audit converter is part of the edge |
| N-2 | Pilot scale: up to 10 hand-off events a second per installation, and up to 10 active plans |
| N-3 | A hand-off event changes the referral's steps within 2 seconds of ONIX exporting it, at pilot scale |
| N-9 | Delivery keeps pace with ONIX. The converter hands each export's events to the matcher as the export arrives, so the matcher takes events at the rate ONIX exports them |
| N-4 | A breach is detected within `cce.sla.poll-interval-ms` of the deadline, and its flag is queued within `cce.edge.notifier.interval` after that. With the defaults, that is within 20 seconds |
| N-5 | More than one edge replica may run on one database. The SLA evaluator, the notifier and the outbox claim work with `FOR UPDATE SKIP LOCKED`, and C-11 guards enrolment. A pilot runs one replica |
| N-6 | The edge's tests cover its own code ([cce-edge-service.md](cce-edge-service.md) section 3), the referral plans and the notifier's rules, and run against PostgreSQL, because they depend on the partial index and on `SKIP LOCKED`. The reused services' test suites run in their own repositories |
| N-7 | Keys and credentials come from the environment, never from files in the image |
| N-8 | The edge's Sygnal listener and its converter's OTLP listener are reachable only by the installation's ONIX. The edge's local listener, which serves the protocol service's API and the actuator, is reachable only from the installation's own network |

## 3. Acceptance scenarios

These scenarios are the demonstration. Two installations, A (seeker) and B (provider), each run ONIX and `cce-edge`. A and B's Beckn traffic comes from stub HMIS implementations that send scripted messages. B's stub also takes the flags B's ONIX routes to it, and answers each new `id` with `on_flag` `ACKNOWLEDGED`, as [sygnal-exchange.md](sygnal-exchange.md) section 3.2 describes. A third party, the centre, is the dummy participant of section 3.3 of that file: it takes escalated flags. A has only the demonstration plan posted ([plan-definition.md](plan-definition.md) section 6.2: received 2 min, accepted 5 min, attended 15 min, completed 25 min, all from placement, each with 1 day of grace). "Check" names what an observer verifies, in the database unless it names a file, log or metric.

| Id | Scenario | Check |
|---|---|---|
| AT-1 | **On time.** A sends `confirm` for referral R. B answers `on_confirm`, then within 5 minutes `on_status BOOKING_CONFIRMED`, then `ATTENDED` within 15 minutes and `CLOSED` within 25 minutes of placement | At A: R enrolled once; every step instance of R `COMPLETED` and `MET`, with more than one instance of `received`, `accepted` and `attended`, because each later report completes them again (L-9); the enrolment stays `ACTIVE` (L-8); no deviation; nothing in the outbox |
| AT-2 | **Not accepted.** A sends `confirm`; B answers `on_confirm` and nothing else | At A, 5 minutes after placement: `accepted` `OVERDUE`; one `SLA_BREACH` deviation, `MEDIUM`, `OPEN`, sent to the `url` of B's DeDi record, and recorded in `sygnal_deviation`. At B: B's HMIS stub received one flag with that `id`; B's edge holds no deviation. At A: `respondentStatus` `ACKNOWLEDGED`. Neither edge sent a message to its own HMIS |
| AT-3 | **Late acceptance.** After AT-2, B sends `on_status BOOKING_CONFIRMED` | At A: `accepted` `COMPLETED`, `sla_status` stays `OVERDUE`; `attended` still due 15 minutes after placement, as it was before the acceptance; deviation `CLOSED`. At B: B's HMIS stub received a second flag with the same `id`, `reporterStatus` `CLOSED` |
| AT-4 | **Not received.** B's ONIX is stopped. A sends `confirm` (outcome `NO_RESPONSE`). B's ONIX is started again after 3 minutes | At A: R enrolled; 2 minutes after placement `received` `OVERDUE` and a `NOT_RECEIVED` deviation recorded; its flag is retried until B's ONIX is back, then B's HMIS stub receives it |
| AT-5 | **Declined at receipt.** B answers `on_confirm` with `lifecycleState` `PROVIDER_CANCELLED` | At A: `received` and `declined` `COMPLETED`; the enrolment stays `ACTIVE`. After 5 minutes `accepted` is `OVERDUE` and a `deviation` row is recorded, but no `sygnal_deviation` exists and nothing is in the outbox (L-8) |
| AT-6 | **Skipped acceptance.** After `on_confirm`, B's first status is `on_status ATTENDED`, within 5 minutes | At A: `accepted` and `attended` both `COMPLETED` at that message's time, both `MET`; no `ORDER_VIOLATION`, because both steps depend on `placed` only; no deviation and no flag |
| AT-7 | **Repeats.** Send one audit export to the edge twice. Then B sends `on_status BOOKING_CONFIRMED` twice with different message ids | Duplicate counted, no second `matcher_event_log` row. The second `on_status` adds a completed `received` and a completed `accepted` instance, both `MET` (L-9); `attended` keeps one instance and its due date; no deviation |
| AT-9 | **No patient data leaves.** (a) Stub messages carry a patient name and identifier in `message.contract` fields outside the audit fields file. (b) Then the audit fields file is removed from A's ONIX, which is restarted, and AT-2 is run again | (a) A search for both strings finds nothing in any table or Sygnal message of A or B, nor in the edge's logs. ONIX's log may hold them (D-34). (b) The records now arrive in full, and the referral is tracked and flagged as in AT-2. The search still finds nothing in the edge's tables, its logs or any Sygnal message |
| AT-11 | **Provider side.** During AT-1 to AT-6 | B has no enrolment for R; B's `matcher_event_log` holds B's events with `ZERO_MATCH` |
| AT-12 | **Plans.** (a) Post a plan in which a `relatedAction` has the relationship `before-start`. (b) Post the demonstration plan again, with the same version. (c) When every deadline of the demonstration plan has been judged, retire it, post its version 1.1.0 with `accepted` at 7 minutes, wait for one cache refresh, and place referral R2 | (a) and (b) are refused, and no row is added. (c) R2's `accepted` is due 7 minutes after placement, and the retired version matches no event |
| AT-13 | **Edge outage.** Stop A's edge, send a `confirm` and an `on_confirm`, and start the edge again within 1 minute | Both events arrive through ONIX's retry of its export. If ONIX gave up, the events are missing from `matcher_event_log`, and the stages they report look unreached (L-1) |
| AT-14 | **Counter-party not live.** A sends `confirm` and B's ONIX acknowledges it. Within 2 minutes, B's DeDi record is set to a state other than `live`, and nothing follows | At A: the `NOT_RECEIVED` deviation is recorded; its `sygnal_outbox` row is `FAILED` with `failure_reason` `NOT_REGISTERED`, and nothing was sent through ONIX |
| AT-15 | **Missed and escalated.** As AT-2: B never accepts. After `accepted` goes `OVERDUE`, the observer sets `process_by` and `next_attempt_at` of its `MISSED_DATE_REACHED` row to the current time, in place of waiting the 1-day grace (L-18). Then B sends `on_status BOOKING_CONFIRMED` | At A: `accepted` `MISSED`; the deviation's `escalated_at` is set. The centre's stub received one flag with the same `id` as B's, `reporterStatus` `OPEN`. After B's `on_status`: the deviation is `CLOSED`, and both B's HMIS stub and the centre's stub received the closing flag |

## 4. Known limits

| Id | Limit | Consequence | Mitigation, or where it is recorded |
|---|---|---|---|
| L-1 | ONIX exports audit records in memory batches, best effort, and the edge keeps nothing of an export until the matcher has taken its events | A record lost while the edge or its database is down looks like a stage never reached, and can raise a false deviation. So does an event the converter refuses (CR-14) | Accepted for this work (D-15). A durable queue is recorded for later |
| L-2 | A state report for a referral whose `confirm` the edge never saw enrols the referral in every plan whose step it matches. The matcher creates `placed`, due at once, and the reported step completes. A report that completes several steps, such as `BOOKING_CONFIRMED` (`received` and `accepted`), records an `ORDER_VIOLATION` for each after the first: the first creates `placed`, which is still open when the others complete | A referral whose `confirm` record was lost is tracked without deadlines. Its `placed` steps go `OVERDUE`, and its `ORDER_VIOLATION` rows are recorded; the notifier sends neither (C-14, D-13) | `OVERDUE` `placed` rows in the `deviation` table show such referrals |
| L-5 | The SLA evaluator does not wait for the matcher to catch up | After an edge outage, a step can be judged `OVERDUE` while ONIX is still sending its event again. The verdict stays; the flag is closed when the event is applied | As documented for the SLA service; recorded for later |
| L-8 | No enrolment ends. A completed terminal step is recorded, but the enrolment stays `ACTIVE`, because the matcher has no rule that ends one | The open steps of a declined or cancelled referral still go `OVERDUE` and `MISSED`, and their `deviation` rows are recorded. The notifier sends none of them, and closes any deviation it sent before the referral ended (C-14) | Ending an enrolment at its terminal step changes the matcher and the SLA service; recorded for later (D-10) |
| L-9 | A repeated report of a stage creates and completes another instance of its step | More step rows. Every deadline counts from `placed`, so a repeat starts no deadline and raises no deviation. A repeated `confirm` with a new message id would complete `placed` again and create no second set of deadlines, as every required step already has an instance | Completing a step once is recorded for later (D-10) |
| L-11 | The edge does not check signatures on its Sygnal listener | It depends on the installation's network policy (N-8) and on ONIX's signature checks (A-7) | Accepted for this work |
| L-12 | Updating a deviation by re-sending its `id` is this design's reading. Sygnal v0.9 does not define it | A counter-party HMIS that does not follow it may treat the closing flag as a duplicate | D-12 |
| L-13 | Events can reach the edge out of order. ONIX writes an exchange's audit record when the exchange ends, so an `on_confirm` can be recorded before the `confirm` it answers. The converter hands an export's events to the matcher in the export's order (CR-13), but exports in progress at once are handled at the same time, so events of different exports can be processed in any order | An answer that arrives first enrols the referral, completes its step, and creates `placed` due at once (L-2). The `confirm` then completes `placed`, and the other deadlines are created from placement; the answer's step keeps its instance. If the SLA evaluator runs between the two, `placed` is judged `OVERDUE`, which the notifier does not send (C-14). The order of later reports does not matter: every required step exists from placement, and each completes at its own event's time | Accepted for this work. Delivery lanes are recorded for later |
| L-14 | The edge does not check its plan rules. The protocol service checks a plan's FHIR structure only | A plan posted without being checked can break a rule of [plan-definition.md](plan-definition.md) section 4, such as a deadline on an optional step, which is never judged (P-5) | Every plan is checked in CI before it is posted, and only plans from the repository are posted (R-10) |
| L-15 | The protocol service's API has no authentication, as in the central CCE | Anyone who can reach the edge's local listener can post or retire a plan | Network policy (N-8). Accepted for this work |
| L-16 | The matcher enrols a referral in a plan when any step of that plan matches. Every step tests the urgency, but the steps after `placed` also take an event with no urgency (D-29). So an answer, or a `cancel`, with no urgency also enrols the referral in the plans of the other urgencies | In those plans `placed` is created due at once and goes `OVERDUE`, reported steps complete as they arrive, and later steps can record `ORDER_VIOLATION`. These are rows only: the notifier sends neither (C-14, D-13) | The HMIS implementations send `clinicalUrgencyTier` on every message (A-2), so this happens only when one omits it. The demonstration posts one plan. Enrolling only by the entry step changes the matcher; recorded for later (D-10) |
| L-18 | A grace period is a whole number of days, because the matcher's `tolerance-days` is | A demonstration cannot wait for `MISSED`: AT-15 moves the row's date in the database | A grace in minutes or hours needs the matcher changed; recorded for later (D-16) |
| L-19 | The edge does not wait for the counter-party's answer, and does not act on it | A deviation the counter-party never answers just has no respondent's status. It is escalated only when its step goes `MISSED`, whatever the answer | Sygnal does not yet say what an answer should change or how long to wait (O-11, O-12) |
