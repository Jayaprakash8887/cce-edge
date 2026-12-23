# Contracts

Machine-readable parts of the specification set. Where a file here and the Markdown disagree, the Markdown wins and the file is corrected.

| Path | What it is | Specified in |
|---|---|---|
| [schemas/plan-definition.schema.json](schemas/plan-definition.schema.json) | JSON Schema of the FHIR PlanDefinition subset a plan uses, with the edge's extensions. Rules the schema cannot express are applied by the edge's `PlanRulesTest` | [plan-definition.md](../plan-definition.md) |
| [schemas/handoff-event.schema.json](schemas/handoff-event.schema.json) | JSON Schema of the hand-off event, the `data` of the CloudEvent the converter builds. Closed | [beckn-cce-converter.md](../beckn-cce-converter.md) section 4 |
| [examples/plans/](examples/plans/) | The referral plans: routine, urgent, emergency, and routine with demonstration timings | [plan-definition.md](../plan-definition.md) section 6 |
| [examples/handoff-cloudevent--on_status-accepted.json](examples/handoff-cloudevent--on_status-accepted.json) | The matcher's `CloudEventMessage` as the converter builds it, shown as JSON, for an acceptance received by the seeker | [beckn-cce-converter.md](../beckn-cce-converter.md) section 5 |
| [examples/deviation-flag--accepted-overdue.json](examples/deviation-flag--accepted-overdue.json) | `sygnal/deviation/flag` raised by the seeker's edge when `accepted` is overdue | [sygnal-exchange.md](../sygnal-exchange.md) section 2.4 |
| [examples/deviation-on-flag--acknowledged.json](examples/deviation-on-flag--acknowledged.json) | `sygnal/deviation/on_flag` sent by the provider's HMIS | [sygnal-exchange.md](../sygnal-exchange.md) section 3.2 |
| [onix/audit-fields.yaml](onix/audit-fields.yaml) | The ONIX audit fields file, in `selective` mode: the only message paths ONIX exports to the converter | [beckn-cce-converter.md](../beckn-cce-converter.md) section 7 |
| [sygnal/sygnal-coordination-apis.yaml](sygnal/sygnal-coordination-apis.yaml) | The Sygnal coordination OpenAPI document, v0.9, pinned. ONIX's Sygnal modules load it (D-18), and the Sygnal examples are checked against it | [sygnal-exchange.md](../sygnal-exchange.md) |

## Checks

The edge's tests check every file here, in CI, on each change to the edge or to `docs/contracts/`. Run them with `./gradlew check` at the repository's root. Each uses the edge's own code where there is one:

| What is checked | Test, under `src/test/java/org/openphc/cce/edge/` |
|---|---|
| Each plan against its schema and rules P-1 to P-12, with offsets read by the matcher's `PlanDefinitionParser` (P-7) | `plan/PlanRulesTest` |
| Each plan posted through the protocol service, and referrals tracked against it as [plan-definition.md](../plan-definition.md) section 6 states | `tracking/*IT`, `plan/PlanStepExtrasIT` |
| Which steps each hand-off event completes, in each plan (section 6.1), evaluated by the matcher's evaluator, Apache Johnzon | `tracking/ConditionMatrixTest` |
| How Johnzon reads `or`, so that every `or` ends with `false` (D-32) | `plan/MatcherJsonLogicTest` |
| The example CloudEvent: built from a captured audit record by the converter, read as the matcher's `CloudEventMessage`, and its `data` valid against the hand-off event schema | `converter/event/CloudEventBuilderTest`, `converter/event/HandoffEventBuilderTest` |
| The Sygnal examples against the pinned Sygnal v0.9 request schemas, and that the `on_flag` example answers the flag example with its `messageId` and `transactionId` (section 3.2 of [sygnal-exchange.md](../sygnal-exchange.md)) | `contracts/SygnalExamplesTest` |
| The audit fields file is in `selective` mode and lists, for each hand-off action, exactly the message paths the converter reads | `converter/event/AuditFieldsTest` |
