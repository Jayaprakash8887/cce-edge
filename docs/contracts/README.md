# Contracts

Machine-readable parts of the specification set. Where a file here and the Markdown disagree, the Markdown wins and the file is corrected.

| Path | What it is | Specified in |
|---|---|---|
| [schemas/plan-definition.schema.json](schemas/plan-definition.schema.json) | JSON Schema of the FHIR PlanDefinition subset a plan uses, with the edge's extensions. Rules the schema cannot express are applied by the edge's build tests (below) | [plan-definition.md](../plan-definition.md) |
| [schemas/handoff-event.schema.json](schemas/handoff-event.schema.json) | JSON Schema of the hand-off event, the `data` of the CloudEvent the converter posts. Closed | [beckn-cce-converter.md](../beckn-cce-converter.md) section 4 |
| [examples/plans/](examples/plans/) | The referral plans: routine, urgent, emergency, and routine with demonstration timings | [plan-definition.md](../plan-definition.md) section 6 |
| [examples/handoff-cloudevent--on_status-accepted.json](examples/handoff-cloudevent--on_status-accepted.json) | The matcher's `CloudEventMessage` as the converter posts it, for an acceptance received by the seeker | [beckn-cce-converter.md](../beckn-cce-converter.md) section 5 |
| [examples/deviation-flag--accepted-overdue.json](examples/deviation-flag--accepted-overdue.json) | `sygnal/deviation/flag` raised by the seeker's edge when `accepted` is overdue | [sygnal-exchange.md](../sygnal-exchange.md) section 2.4 |
| [examples/deviation-on-flag--acknowledged.json](examples/deviation-on-flag--acknowledged.json) | `sygnal/deviation/on_flag` sent by the provider's HMIS | [sygnal-exchange.md](../sygnal-exchange.md) section 3.2 |
| [onix/audit-fields.yaml](onix/audit-fields.yaml) | The ONIX audit fields file, in `selective` mode: the only message paths ONIX exports to the converter | [beckn-cce-converter.md](../beckn-cce-converter.md) section 7 |
| [sygnal/sygnal-coordination-apis.yaml](sygnal/sygnal-coordination-apis.yaml) | The Sygnal coordination OpenAPI document, v0.9, pinned. ONIX's Sygnal modules load it (D-18), and the Sygnal examples are checked against it | [sygnal-exchange.md](../sygnal-exchange.md) |

## How the contracts are checked

The edge's and the converter's build tests read these files from here, by relative path, and never copy them. A change to a contract then fails the tests that depend on it, in CI.

| Check | Test |
|---|---|
| Each plan against its schema and rules P-1 to P-12 | The edge's plan rules test |
| Each plan's offsets: a unit the matcher accepts, within range (P-7) | The edge's plan rules test, with the matcher's own `PlanDefinitionParser`; and every plan posted through the protocol service |
| Each plan's conditions against a matrix of hand-off events: which steps each event completes, in each plan, as [plan-definition.md](../plan-definition.md) section 6.1 states | The edge's condition matrix test, which evaluates with Apache Johnzon, the matcher's evaluator. So A-6 is checked rather than assumed |
| The example CloudEvent against the matcher's `CloudEventMessage` and the hand-off event schema | The edge's intake test, which posts it; the converter's CloudEvent builder test, which builds it from a record |
| The Sygnal examples against the pinned Sygnal v0.9 request schemas, and the `on_flag` example answering the flag example with its `messageId` and `transactionId` ([sygnal-exchange.md](../sygnal-exchange.md) section 3.2) | The edge's Sygnal examples test |
| The audit fields file is in `selective` mode and lists, for each hand-off action, exactly the message paths the converter reads | The converter's audit fields test |

These tests come with the edge's and the converter's code. Until each one is in place, its check is done by review.
