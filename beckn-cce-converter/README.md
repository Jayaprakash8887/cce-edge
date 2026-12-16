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
| `4318` | OTLP over HTTP, `POST /v1/logs` |
| `8080` | Actuator: `GET /actuator/health`, and the metrics at `/actuator/prometheus` |

Keep the OTLP ports inside the installation's network, so only the local ONIX can send records (CR-1). The ONIX settings the converter needs are in section 7 of the specification.

## Configure

Configuration comes from the environment. Every key and its default is in section 8 of the specification, and in `src/main/java/org/openphc/cce/converter/config/ConverterProperties.java`. An environment variable sets a key by its name in capitals, with `.` as `_` and without `-`, as Spring Boot reads them: `edge.maxAttempts` is `EDGE_MAXATTEMPTS`, `converter.participantId` is `CONVERTER_PARTICIPANTID`.

The converter does not start without these. The message names the missing key:

| Key | Environment |
|---|---|
| `converter.participantId`: the subscriber id of the facility this installation serves. One facility per installation (D-31) | `CONVERTER_PARTICIPANTID` |
| `edge.apiKey`: the key the edge expects | `EDGE_API_KEY` |
| `edge.url`: has a default, `http://cce-edge:8090/edge/v1/events` | `EDGE_URL` |
