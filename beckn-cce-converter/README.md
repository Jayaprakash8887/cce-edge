# beckn-cce-converter

Takes ONIX's audit records over OpenTelemetry (OTLP) and posts one CloudEvent per referral hand-off to `cce-edge`. It keeps no database. The specification is [docs/beckn-cce-converter.md](../docs/beckn-cce-converter.md).

## Build

Needs JDK 21. Gradle comes with the wrapper.

```
cd beckn-cce-converter
./gradlew build
```

## Run

```
./gradlew bootJar
docker build -t beckn-cce-converter .
docker run \
  -e CONVERTER_PARTICIPANTID=hmis-a.example.org \
  -e EDGE_API_KEY=<the edge's CCE_EDGE_INTAKE_API_KEY> \
  -v beckn-cce-converter-dead-letter:/var/lib/beckn-cce-converter/dead-letter \
  beckn-cce-converter
```

| Port | What |
|---|---|
| `4317` | OTLP over gRPC, where ONIX's `otlpEndpoint` points |
| `8080` | Actuator: `GET /actuator/health`, and the metrics at `/actuator/prometheus` |

Keep the OTLP port inside the installation's network, so only the local ONIX can send records (CR-1). The ONIX settings the converter needs are in section 7 of the specification.

## Configure

Configuration comes from the environment. Every key and its default is in section 8 of the specification, and in `src/main/java/org/openphc/cce/converter/config/ConverterProperties.java`. An environment variable sets a key by its name in capitals, with `.` as `_` and without `-`, as Spring Boot reads them: `edge.maxAttempts` is `EDGE_MAXATTEMPTS`, `converter.participantId` is `CONVERTER_PARTICIPANTID`.

The converter does not start without these. The message names the missing key:

| Key | Environment |
|---|---|
| `converter.participantId`: the subscriber id of the facility this installation serves. One facility per installation (D-31) | `CONVERTER_PARTICIPANTID` |
| `edge.apiKey`: the key the edge expects | `EDGE_API_KEY` |
| `edge.url`: has a default, `http://cce-edge:8090/edge/v1/events` | `EDGE_URL` |

## Replay dead letters

An event the edge could not take is written to the dead-letter file, `edge.deadLetterDir/events-<date>.jsonl` (CR-15). The reason is on each line:

| Reason | What happened | Fix before replaying |
|---|---|---|
| `REJECTED` | The edge answered `400`: it cannot take the event | Find why in the edge's log, by the event's id |
| `FAILED` | The edge answered `5xx` on every attempt | The edge or its database was failing; check that it is healthy again |
| `TIMEOUT` | The edge did not answer within `edge.timeout` | The edge was slow or hung; check that it answers again |

A rise in `beckn_cce_converter_dead_letters_total` says that there are lines to replay.

Once the cause is fixed, replay. Choose a time when no live events are expected, because replayed events reach the edge after later ones (L-13). The command is in the converter's jar and reads the converter's configuration. It starts no listener, so it can run beside the live converter:

```
docker exec <converter container> java -jar /app/app.jar replay-dead-letters
```

or, with the converter's environment and dead-letter volume, as a container of its own:

```
docker run --rm \
  -e CONVERTER_PARTICIPANTID=hmis-a.example.org \
  -e EDGE_API_KEY=<the edge's CCE_EDGE_INTAKE_API_KEY> \
  -v beckn-cce-converter-dead-letter:/var/lib/beckn-cce-converter/dead-letter \
  beckn-cce-converter replay-dead-letters
```

Without a file, it replays every `events-*.jsonl` in `edge.deadLetterDir`, oldest first. A file name, such as `events-2026-12-16.jsonl`, replays only that file; a name without a directory is looked up in `edge.deadLetterDir`. It posts each line's CloudEvent as it was, one at a time, in order, and prints one line for each, naming the event by its id:

```
Replaying /var/lib/beckn-cce-converter/dead-letter/events-2026-12-16.jsonl (2 lines)
events-2026-12-16.jsonl:1 on_status/m-1/RECEIVED/ACK accepted (HTTP 202)
events-2026-12-16.jsonl:2 confirm/m-2/SENT/ACK not accepted: HTTP 400, rejected
Done: 1 accepted, 1 not accepted, 0 not tried.
```

The edge's answers are handled as in live delivery (CR-14), with the same retries. A line that is still not accepted is reported, and the next line follows. If the edge refuses the key or cannot be reached, the replay stops there, and the lines after it are counted as not tried.

| Exit code | Meaning |
|---|---|
| `0` | Every line was accepted |
| `1` | A line was not accepted or not tried; the output says which |
| `2` | A file could not be read, or the configuration is not valid |

The files are only read. Replaying a line the edge already took does nothing: the edge answers the repeat `202` and ignores it. So, after a failed replay, fix the cause and replay the whole file again. When a replay exits `0`, move the file out of `edge.deadLetterDir`, so that the next replay does not post it again.
