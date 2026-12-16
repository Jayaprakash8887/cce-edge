# cce-edge

One Spring Boot application that runs `cce-matcher-service`, `cce-step-sla-service` and `cce-protocol-service` as libraries, with no change to their code ([D-1](../docs/decisions.md)). The specification is [docs/cce-edge-service.md](../docs/cce-edge-service.md).

The application class, its configuration and the edge's code arrive in later pull requests. For now the build resolves the services and checks how they reach the edge.

## Layout

```
cce-edge/
  settings.gradle   includeBuild of the four repositories under libs/
  build.gradle      depends on the three services and cce-common-util
  libs/             git submodules, pinned at release-2.1.0
    cce-common-util/
    cce-matcher-service/
    cce-step-sla-service/
    cce-protocol-service/
```

Each service already includes `../cce-common-util` in its own build, so the four sit side by side under `libs/`, and all of them use one `cce-common-util`. A build that depends on a service gets its plain jar. Nothing is published.

## Build

Needs JDK 21 (Gradle finds it as a toolchain), and git.

```
git clone --recurse-submodules <repository url>
cd cce-edge
./gradlew build
```

In a clone made without `--recurse-submodules`, fetch the four repositories first:

```
git submodule update --init
```

`./gradlew build` also runs `verifyPinnedLibraries`. It builds the four jars and fails if one is missing, is a boot jar, or holds no `org.openphc.cce` classes. It prints the jar each repository resolved to:

```
./gradlew verifyPinnedLibraries --rerun
./gradlew dependencies --configuration runtimeClasspath   # each one shows as "-> project ':<name>'"
```

The services' own tests run in their own repositories, not here. The edge's tests start PostgreSQL 16 in Docker, through Testcontainers, so Docker must be running.

## Running

The edge needs PostgreSQL and nothing else: no Kafka broker. It builds its schema in an empty database at start, from `src/main/resources/db/edge`. Configuration comes only from the environment. Two variables have no default, and the edge doesn't start without them: `DB_PASSWORD`, and `CCE_EDGE_INTAKE_API_KEY`, the key the converter sends.

```
./gradlew bootJar
docker build -t cce-edge .
docker run -p 8090:8090 -e DB_HOST=<host> -e DB_PASSWORD=<password> -e CCE_EDGE_INTAKE_API_KEY=<key> cce-edge
```

`DB_PORT`, `DB_NAME` and `DB_USERNAME` default to `5432`, `ccedb` and `cce_user`. The other keys are in `src/main/resources/application.yml`. `GET /actuator/health` answers once the application has started.

Events come in on `POST /edge/v1/events`, with the header `X-API-Key` and a `Content-Type` of `application/cloudevents+json` or `application/json` ([docs/cce-edge-service.md](../docs/cce-edge-service.md) section 7):

| Answer | When |
|---|---|
| `202` | The event was processed, whether it matched a plan or not, or it is a repeat |
| `400` | The event fails a check, or has another `Content-Type`. The body names the field: `{ "error": { "code": "INVALID_EVENT", "message": "<field>" } }` |
| `401` | `X-API-Key` is missing or wrong |
| `503` | Processing failed and was rolled back. The converter posts the event again |

## Moving the pin

The submodules follow each repository's `release-2.1.0` branch (`.gitmodules`), and each is pinned at one commit of it. To take later commits of that branch:

```
git submodule update --remote libs/cce-matcher-service   # or leave the path out for all four
./gradlew build
git add libs/cce-matcher-service
```

To move to another release, change `branch` for all four in `.gitmodules`, then do the same. Move all four together, because the services are built and released against one `cce-common-util`. The pull request names the old and new commits, so that a reviewer can read the services' changes between them.
