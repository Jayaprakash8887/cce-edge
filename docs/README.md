# CCE Edge proof of concept: specification set

| | |
|---|---|
| Status | Draft 0.1, for review |
| Date | 2026-12-08 |
| Purpose | Show that existing CCE services, used unchanged, can track referral hand-offs at a facility and raise SLA breaches as Sygnal deviations (section 2) |
| Baseline | `cce-matcher-service`, `cce-step-sla-service`, `cce-protocol-service` and `cce-common-util` at `release-2.1.0` (Java 21, Spring Boot 4.2, Jackson 3), parts of `cce-beckn-service` at `cce-payload-types`; ONIX v1.9.4; Beckn Protocol v2.0.0 with the `HealthReferral` v2.1 pack; Sygnal specification v0.9 (public draft) |

## 1. What this set describes

Two deployables, and the configuration around them:

| Deployable | What it is | New or reused |
|---|---|---|
| `beckn-cce-converter` | Receives ONIX's audit log export, keeps only referral hand-offs, turns each into a CloudEvent, and posts it to the CCE Edge over HTTP | New, small, no database |
| `cce-edge` | One Spring Boot service that runs `cce-matcher-service`, `cce-step-sla-service` and `cce-protocol-service` as libraries. It tracks each referral against a plan definition, judges its deadlines, and sends breaches as Sygnal deviations through ONIX | Mostly reused. Line counts are in [cce-edge-service.md](cce-edge-service.md) section 3.6 |

The referral lifecycle and its SLA come from **plan definitions written as FHIR PlanDefinitions**, one per urgency. They are posted to the reused protocol service, and the matcher reads them as it reads any protocol.

```mermaid
flowchart LR
  HMIS["HMIS Beckn implementation"] <-->|"confirm, on_confirm, on_status ..."| ONIX["ONIX"]
  ONIX -->|"flags raised against this facility"| HMIS
  HMIS -->|"on_flag"| ONIX
  ONIX <-->|"Beckn and Sygnal, signed"| PEER["Counter-party ONIX"]
  ONIX -->|"audit records, OTLP"| COL["beckn-cce-converter"]
  COL -->|"CloudEvent over HTTP"| EDGE["cce-edge (matcher, SLA, protocol service)"]
  EDGE -->|"sygnal/deviation/flag"| ONIX
  ONIX -->|"on_flag"| EDGE
  ONIX -->|"escalated deviations"| CENTRE["Centre (dummy participant)"]
```

Deviations are recorded in the edge's database and sent to the counter-party. A deviation still open at the end of its grace period is also sent to Case Management. A deviation raised against a facility goes to its HMIS, not to its edge. Case Management is a dummy participant in this work.

## 2. What the proof of concept is meant to show

1. ONIX's audit log can feed referral hand-offs to an edge service without changing the HMIS or the Beckn flow.
2. The CCE matcher, unchanged, can track a **referral** in place of a patient. The referral's contract id stands in for the patient id.
3. The CCE SLA evaluator, unchanged, can judge referral stage deadlines: `MET`, `OVERDUE`, or `MISSED` once a grace period has also passed.
4. A breach is recorded as a Sygnal `DeviationReport` and sent through ONIX to the counter-party, whose HMIS answers with `on_flag` (Sygnal's counter-party principle). A breach still open after its grace period is escalated to Case Management.
5. Kafka is not needed. The matcher takes the same events over a direct HTTP call that it took from Kafka, and the edge runs with no broker.
6. No patient data leaves the installation.

## 3. How to read this set

| File | Contents |
|---|---|
| [architecture.md](architecture.md) | Components, delivery from converter to edge, the end-to-end flow of one referral, the three services in one application, privacy, technology |
| [beckn-cce-converter.md](beckn-cce-converter.md) | The new converter: input from ONIX, filtering, the hand-off event, the CloudEvent it emits, delivery to the edge and dead letters, configuration, failure behaviour, the ONIX settings it needs |
| [plan-definition.md](plan-definition.md) | The plan definition, a FHIR PlanDefinition with the edge's extensions: structure, rules, how the edge reads it, the referral plans for each urgency, loading and versions |
| [cce-edge-service.md](cce-edge-service.md) | The edge service: how it runs the three services as libraries, its numbered code, configuration, database, how a referral is tracked, the intake endpoint |
| [sygnal-exchange.md](sygnal-exchange.md) | Raising a breach as a Sygnal deviation and escalating it, receiving the counter-party's `on_flag`, what the counter-party's HMIS and the centre do, the outbox, ONIX profile and routing |
| [requirements.md](requirements.md) | Requirements, acceptance scenarios (the demonstration script), known limits |
| [decisions.md](decisions.md) | Decisions, assumptions, open questions to Sygnal, and what is out of scope, recorded for later |
| [contracts/](contracts/) | JSON Schemas for the plan definition and the hand-off event; example plans, events and Sygnal messages; a check script |

Read this file, then [architecture.md](architecture.md). The others stand on their own.

## 4. Conventions

- **Identifiers.** Requirements are `R-n` and non-functional requirements `N-n`. The edge's code is `C-n`, plan rules `P-n` and converter rules `CR-n`. Acceptance scenarios are `AT-n`, limits `L-n`, decisions `D-n`, assumptions `A-n` and open items `O-n`. An identifier that is withdrawn is not reused, so the numbering has gaps.
- **Times.** RFC 3339, stored and sent in UTC. Durations are ISO 8601.
- **Code references.** `M/` is `cce-matcher-service/src/main/java/org/openphc/cce/matcher/`, `S/` is `cce-step-sla-service/src/main/java/org/openphc/cce/sla/` and `U/` is `cce-common-util/src/main/java/org/openphc/cce/common/`. Line counts are estimates from reading the code; nothing here has been built.
- **Diagrams.** Mermaid.
