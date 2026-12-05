# AmbuTrack

**A portfolio-scale ambulance-dispatch simulation** demonstrating idempotent intake, atomic fleet assignment, Kafka GPS processing, and live trip tracking.

> **Safety notice:** AmbuTrack uses synthetic data for portfolio and learning purposes only. It is not a real emergency service and must not be used to request or coordinate real-world medical care.

## Architecture

```mermaid
flowchart LR
    Browser[Caller / Dispatcher / Driver UI] -->|HTTP and SSE| API[Spring Boot API]
    Simulator[Fleet simulator] --> API
    API --> DB[(PostgreSQL + PostGIS)]
    API --> Redis[(Redis latest positions + GEO)]
    API --> Kafka[(Kafka: ambulance.locations)]
    API --> Triage[Optional Groq triage]
    Triage -. unavailable / invalid .-> Rules[Rules fallback]
    Kafka --> Updater[location-updater]
    Kafka --> History[history-writer]
    Kafka --> SSE[sse-broadcaster in API]
    Updater --> Redis
    History --> DB
    SSE --> Browser
```

Postgres is authoritative for assignments and history; Redis accelerates candidate and latest-position lookups. Kafka fans GPS events out to independent consumers. Read the full [architecture and sequence diagrams](docs/DIAGRAMS.md).

## Prerequisites

- Java 21 (for building and running outside Docker).
- Docker Engine with Docker Compose v2 (for the full stack and Testcontainers suite).
- Python 3 (for the standard-library smoke tests).
- Internet access for the Leaflet and OpenStreetMap tile CDNs used by the browser UI.

The Maven Wrapper downloads the required Maven distribution; a separate Maven installation is not needed.

## Quick start

From PowerShell in the repository root, copy the environment template, then edit `.env` and set a database password plus two different secrets of at least 32 bytes. Compose intentionally refuses to start when these values are missing.

```powershell
Copy-Item .env.example .env
docker compose up --build -d
python scripts/local-smoke-test.py
```

Open [http://localhost:8080/app/](http://localhost:8080/app/) after Compose is healthy. The local profile seeds `demo-caller`, `demo-dispatcher`, and `demo-driver`, each with password `demo123`, plus 25 synthetic ambulances. This configuration is for local demonstration only; do not expose it to the public internet. If ports 5432 or 8080 are occupied, set `POSTGRES_HOST_PORT` or `API_HOST_PORT` in `.env`.

The UI is plain HTML/CSS/JavaScript served by the API and uses Leaflet 1.9.4 from a CDN; map tiles also require internet access. Caller features include map pickup selection, idempotent retry, and SSE tracking. Dispatcher features include fleet/trip views, timelines, cancellation, track replay, and local reset. Driver features include offer countdowns, status progression, simulated driving, offline/stale, and GPS-jump demos.

## Demo UI

The recommended local UI is `/app/`, which uses local account registration/login. The separate `/demo/` page has Dispatcher, Caller, and Driver tabs and requests development tokens; it requires the `dev` profile and must remain private. No OpenAPI/springdoc dependency or controller is present, although `/app/` has a navigation link to `/swagger-ui`; route availability is not assumed.

The driver GPS-jump demonstration is marked anomalous in history and rejected from Redis latest state, but the independent SSE consumer currently forwards raw Kafka pings. A caller's live marker may show a jump even while the Redis-backed fleet marker remains unchanged.

## What it demonstrates

- **Atomic assignment:** Postgres conditional updates protect ambulance claims; `DispatchServiceIntegrationTest` runs 100 competing-trip races.
- **Idempotent intake:** request hash plus unique key distinguishes a replay from a conflicting body; expired tracking tokens are not returned on old retries.
- **Resilient triage:** optional Groq JSON response with timeout/circuit breaker and rules fallback; the final severity cannot lower caller-provided severity.
- **Event-driven location processing:** Kafka keying, Redis latest/GEO, Postgres history deduplication, and SSE fan-out.
- **Local roles and simulation:** BCrypt-backed local accounts and deterministic fleet movement.

## Technology

| Technology | Use in this project |
|---|---|
| Java 21, Spring Boot 3.5.8, Maven Wrapper | Typed multi-module API, processor, shared types, and CLI simulator. |
| PostgreSQL/PostGIS, Flyway | Durable trip/offer/ambulance/history data and geographic points. |
| Kafka 3.8.0, Redis 7 | Keyed location fan-out; derived latest positions and GEO candidate search. |
| Spring Security JWT, Resilience4j 2.3.0 | Role/ambulance claims; optional AI circuit breaker and fallback. |
| Micrometer Prometheus | Counters, timers, gauges, and consumer lag at actuator endpoints. |
| Testcontainers 1.20.4, WireMock 3.10.0 | Real backing-service integration tests and isolated provider-failure tests. |
| Leaflet 1.9.4, plain JavaScript | No frontend build step or npm dependencies. |
| Docker Compose, k6 | Local services and optional synthetic load generation. |

## Configuration and security

Compose reads settings from `.env`; start with [.env.example](.env.example) and supply a PostgreSQL password and separate JWT and tracking-token secrets. No fallback credentials or signing secrets are configured in Compose. The optional Groq provider is disabled unless explicitly selected and configured.

The `local` profile enables fixed demo accounts and local caller registration. The `dev` profile exposes a development token-issuing endpoint. Neither profile is intended for internet-facing deployment. With no `local` or `dev` profile, emergency creation requires a `CALLER` JWT; this repository does not include production identity management or key rotation. Trip-track history requires a `DISPATCHER` role, while the caller SSE stream uses a trip-specific token.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for local setup, verification, and pull request expectations. Security issues should be reported privately as described in [SECURITY.md](SECURITY.md).

## Verification

With Docker running:

```powershell
.\mvnw.cmd verify
```

Testcontainers starts Postgres/PostGIS, Redis, and Kafka containers for integration tests. `python scripts/local-smoke-test.py` exercises a caller-to-driver trip completion using the local profile. `python scripts/smoke-test.py` instead selects `dev`, starts the `sim` Compose profile, and waits for an SSE location event. The optional real-provider triage test is described in the [manual](docs/MANUAL.md).

## Scenarios and test coverage

| Scenario | Automated evidence |
|---|---|
| S1 ranking and offer progression | `DispatchServiceIntegrationTest#offersTheExpectedFixedFleetCandidateAndDeclineMovesToNext` |
| S2 timeout chain and escalation | `DispatchServiceIntegrationTest#expiresFiveOffersThenEscalatesUsingTheInjectedClock` |
| S3 shared-ambulance race, 100 iterations | `DispatchServiceIntegrationTest#simultaneousEmergenciesNeverClaimTheSameAmbulanceAcrossOneHundredRaces` |
| S4 stale ambulance excluded | `DispatchServiceIntegrationTest#staleAmbulanceIsRemovedFromTheCandidateSet` |
| S5 jump is anomalous, latest unchanged | `LocationProcessorIntegrationTest#gpsJumpIsPersistedAsAnomalousAndDoesNotMoveRedisLatest` |
| S6 older ping does not replace latest | `LocationProcessorIntegrationTest#olderPingIsStoredButNeverOverwritesRedisLatest` |
| S7 Kafka unavailable | `KafkaPingIngestionIntegrationTest#returnsServiceUnavailableWhenKafkaStops` |
| S8 history replay deduplicates | `LocationProcessorIntegrationTest#recoveryAfterDatabaseWriteBeforeOffsetCommitReplaysBatchWithoutDuplicates` (controlled redelivery, not a process kill) |
| S9 SSE reconnect/current state | `SseTrackingIntegrationTest#reconnectStartsWithCurrentStateAndSseConsumerStreamsLiveLocation` |
| S10 JWT role and driver binding | `SecurityIntegrationTest` |
| S11 idempotency and tracking-token behavior | `EmergencyIntakeIntegrationTest` |
| S12 triage parser, fallback, rules evaluation | `GroqTriageClassifierTest`, `ResilientTriageServiceTest`, `TriageEvaluationTest` |
| S13 recorded path ordering | `DispatchServiceIntegrationTest#trackReturnsRecordedPingsInTimestampOrderForReplay` |
| S14 load | `scripts/ping-and-emergency.js` (k6); no thresholds or measured result is supplied |

## Trade-offs and limitations

- ETA is a straight-line Haversine estimate multiplied by configurable road factor and divided by average speed; it is not traffic-aware routing.
- Redis GEO is a candidate hint, but Redis failure blocks dispatch; there is no Postgres full-scan fallback or dedicated Redis rebuild job.
- Kafka ingestion returns `503` when publication is not acknowledged. Processor retry exhaustion routes to `ambulance.locations.dlt`.
- SSE reconnect sends current state and latest available location, not a replay of every missed event. Subscriber state is process-local; multi-instance fan-out is not implemented.
- `dev` can mint JWTs and intentionally permits unauthenticated emergency intake for local demonstrations. The `local` profile has fixed demo credentials. Neither profile is safe for internet exposure; there is no production identity provider or production deployment profile.
- The keyword triage rules and synthetic evaluation are not clinically validated. The optional real-AI evaluation does not enforce an agreement threshold.
- Automated load script thresholds and repository performance benchmarks are absent.

See the [project overview](docs/PROJECT.md) for role access, endpoints, failure behavior, and limitations; the [analysis](docs/ANALYSIS.md) includes risks, improvement priorities, and interview questions.

## Measured results

No performance or AI-agreement measurements are published. The load script has no acceptance thresholds, and the synthetic triage dataset is not a clinical validation set.

## Documentation

- [Beginner-friendly manual](docs/MANUAL.md)
- [Project overview and API behavior](docs/PROJECT.md)
- [Architecture, data, and sequence diagrams](docs/DIAGRAMS.md)
- [Engineering analysis and limitations](docs/ANALYSIS.md)
- [Original specification](SPEC.md)
- [ADR 0001: Kafka and Redis](docs/adr/0001-kafka-and-redis.md)
- [ADR 0002: Postgres source of truth](docs/adr/0002-postgres-source-of-truth.md)
- [ADR 0003: SSE tracking](docs/adr/0003-sse-for-live-tracking.md)
- [ADR 0004: Straight-line ETA](docs/adr/0004-straight-line-eta.md)
- [ADR 0005: Atomic claims and expiry](docs/adr/0005-atomic-claims-and-expiry.md)
- [ADR 0006: Triage fallback and safety](docs/adr/0006-triage-fallback-safety.md)
- [ADR 0007: Dependency failures](docs/adr/0007-dependency-failures.md)

## Inspiration

The idea of an AI triage and live-tracking page was inspired by [`Parth152-create/emergency-dashboard`](https://github.com/Parth152-create/emergency-dashboard) (MIT). AmbuTrack is a fresh design and codebase, and a successor to the author's Smart 108 (Smart India Hackathon 2018).
