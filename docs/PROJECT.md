# AmbuTrack Project Overview

## Problem statement

AmbuTrack is an educational backend and local demonstration of an emergency-dispatch workflow: accept an emergency request, classify its reported severity, find a compatible nearby ambulance, make a time-limited offer without double-assigning a vehicle, ingest GPS updates, and expose trip progress to callers and operators.

It uses synthetic fleet and incident data. It is not a real emergency response system and is not suitable for dispatching medical care.

## Goals and non-goals

### Goals

- Demonstrate idempotent emergency intake and an expiring tracking credential.
- Keep trip and ambulance state transitions explicit and test their legal/illegal cases.
- Rank candidate ambulances and protect claims with a conditional Postgres update.
- Process keyed pings through Kafka into latest-location, history, and live-tracking consumers.
- Keep rule triage available when optional Groq triage is not configured or fails.
- Provide role-based local demo flows, deterministic simulation, integration tests, and observable metrics.

### Non-goals

- Real emergency-service integration, dispatch operations, or clinically validated triage.
- Road-network or traffic-aware routing; ETA is a straight-line estimate.
- Production identity management, account recovery, refresh tokens, or credential federation.
- Multi-instance SSE fan-out, Redis-down candidate fallback, or a production-grade data recovery/alerting platform.
- A production deployment, service-level objective, or measured capacity claim.

## Features by role

| Role/profile | Implemented behavior |
|---|---|
| Caller (`local` profile) | Register/login with BCrypt-backed password storage, create emergencies, retry an identical idempotent request, and stream status/location/ETA using a trip tracking token. |
| Dispatcher | Register or update ambulances; inspect a bounding-box fleet view and up to 50 active trips; filter trips by status; read timelines and recorded tracks; cancel with a reason; reset local demo data. |
| Driver | Act only for the ambulance bound to the JWT; read/accept/decline its pending offer; advance an assigned trip through legal statuses; submit pings. In `local`, the UI also demonstrates simulated driving, offline/stale state, and an anomalous GPS jump. |
| Dev profile | Issues HMAC-signed role tokens through `POST /dev/token`. It is a development convenience, not an account system. |
| Local profile | Seeds three `demo-*` users and 25 ambulances, enables login/register, and runs an in-process seeded simulation. `/dev/token` is absent. |

## End-to-end flow

1. A caller submits coordinates, patient count, required capability, optional severity and notes, plus `Idempotency-Key`.
2. Intake hashes the canonical request. A reused key with the same hash replays the prior response; a changed body returns `422`.
3. The triage classifier uses rules or optional Groq. Provider errors, timeouts, invalid responses, and an open circuit fall back to rules. A supplied caller severity cannot be lowered by the classifier.
4. Intake writes the trip, triage audit row, and initial event in Postgres, then asks dispatch for an offer in the same service flow.
5. Dispatch searches Redis GEO at 10 km, expands to 25 km if there are no candidates, filters against Postgres status/capability and recent Redis latest position, ranks by estimated ETA, and conditionally updates an ambulance from `AVAILABLE` to `OFFERED`. A successful claim creates one pending offer and timeline events.
6. A driver polls its offer, accepts or declines it, and advances the assigned trip. Declines and expirations release the ambulance and dispatch moves to another candidate. After five non-accepted offers, the trip is escalated.
7. Drivers post batches of GPS pings. The API validates each item and only returns `202` after Kafka acknowledgement. Independent consumer groups update Redis, persist history, and broadcast live location events to connected SSE clients. The SSE consumer currently publishes raw Kafka pings independently of the Redis/history anomaly filters; caller markers can therefore display a jump or out-of-order point even when Redis latest is unchanged.
8. A caller reconnecting to SSE receives the current trip state and latest Redis position if one exists. It does not receive a durable replay of every missed event.

## Architecture

The Maven reactor contains four modules:

- `common`: shared ping and seeded-movement types.
- `ambutrack-api`: REST API, authentication, intake, triage, dispatch, tracking, UI assets, and the SSE Kafka consumer.
- `ambutrack-processor`: Kafka consumers for Redis latest-position/GEO updates and Postgres location history.
- `fleet-simulator`: standalone Java CLI that registers ambulances, posts pings, and optionally accepts offers and drives to pickup.

Within API and processor source, Java classes are organized under `api`, `domain`, `infra`, and `config` where applicable. Domain state/triage/ranking rules are separate from Spring wiring and persistence. Compose runs PostgreSQL/PostGIS, Kafka, Redis, API, and processor; the standalone simulator is under profile `sim`. The local profile's in-process simulation does not require the separate simulator container.

## Technologies and why they are used here

| Technology | Version/pin in repository | Role and selection rationale |
|---|---|---|
| Java | 21 | Main implementation language; gives one typed JVM stack across API, processor, and CLI. |
| Spring Boot | 3.5.8 | HTTP, configuration, scheduling, persistence integration, and actuator wiring without hand-building a server/container framework. |
| Maven Wrapper | Maven 3.9.15 distribution | Reproducible project commands without requiring a separately installed Maven. |
| PostgreSQL + PostGIS | Compose image `postgis/postgis:16-3.4` | Authoritative transactional trip/offer/ambulance/history data and geographic point storage; chosen over making a cache the source of assignment truth. |
| Flyway | Managed by Spring Boot dependency management | Versioned schema creation/migration so a new database is initialized by the application. |
| Apache Kafka | Compose image `apache/kafka:3.8.0` | Durable, keyed location-event fan-out to independent consumer groups; chosen over direct synchronous writes to every downstream store. |
| Redis | Compose image `redis:7-alpine` | Latest-location hashes and GEO candidate index for low-latency lookup; explicitly a derived hint, not the authority for assignment. |
| Spring Security OAuth2 Resource Server + Nimbus | Spring Boot managed | Stateless HS256 JWT verification and method-level role checks; suitable for this demo, not a substitute for production identity/key management. |
| Resilience4j | 2.3.0 | Circuit breaker around the optional AI provider; rules fallback keeps intake from depending on Groq availability. |
| Groq-compatible chat completions | Endpoint configurable; default URL in code | Optional triage provider using JSON response format; deterministic rules remain available without a key. |
| Micrometer Prometheus registry | Spring Boot managed | Exposes application counters, timers, gauges, and Kafka lag through actuator. |
| Leaflet | 1.9.4 CDN pin | Plain-JavaScript mapping for the local demo without a frontend build or package manager. |
| Testcontainers | 1.20.4 | Integration tests use real Postgres/PostGIS, Redis, and Kafka containers rather than mocked infrastructure behavior. |
| WireMock | 3.10.0 | Isolates AI success/failure/timeout response cases without calling a real provider in normal tests. |
| Docker Compose | Compose v2 | Local orchestration for the required backing services and API/processor. |
| k6 | Not pinned | Optional script for synthetic ping and emergency traffic; no performance threshold is encoded. |

## Design decisions

### Postgres is authoritative; Redis is a query hint

Trip, offer, assignment, audit, and location history records live in Postgres. Redis holds `amb:latest:{id}` hashes and the `amb:geo` index. Candidate IDs from Redis are rechecked against Postgres status and capability before use. Dispatch does not fall back to a full database scan if Redis lookup fails.

### Atomic ambulance claim

An offer is created only after `UPDATE ambulance ... WHERE id = ? AND status = 'AVAILABLE'` affects one row. The status claim, offer, and trip events are transactionally tied together. The integration test runs two competing trips against one ambulance for 100 iterations and asserts exactly one winner per iteration.

### Idempotent intake and tracking token

The unique `idem_key` and SHA-256 request hash distinguish a replay from a conflicting reuse. The tracking credential is 32 bytes generated as HMAC-SHA256 of the trip UUID under the tracking-token secret; only its SHA-256 hash is stored in the trip row, it expires after six hours, and comparison uses `MessageDigest.isEqual`. Because the token is derived for a trip, replaying the same key/body returns the same token while it is still valid and the secret remains unchanged. A replay after expiration returns `410 Gone` rather than advertising an unusable token.

### Offer expiry and escalation

Offer timeout defaults to 20 seconds. An expiry scheduler selects due offers with `FOR UPDATE SKIP LOCKED`, releases the ambulance, and advances the trip. Five declined/expired offers escalate a dispatching trip. A separate retry scheduler revisits up to 100 unassigned dispatching trips per pass.

### Triage fallback and never-downgrade

With no Groq API key the service uses rules. With Groq enabled, provider error, timeout, invalid response, or open circuit falls back to rules. If the caller supplied a severity, the final severity is `max(caller, classifier)`. Triage decisions/fallback reason are persisted, with fallback/escalation metrics. The classifier is a demo rule set plus an optional model call, not clinical advice.

### Per-ambulance event ordering

The API publishes ping events keyed by ambulance UUID. Kafka preserves order within a partition, and events for the same key are routed together. Redis rejects timestamps that are not newer than its current latest timestamp; Postgres history uses `(ambulance_id, ts)` as the primary key and `ON CONFLICT DO NOTHING`.

### ETA

ETA is Haversine distance multiplied by a road factor (default 1.3) and divided by an average speed (default 40 km/h). For non-critical BLS requests, an ALS candidate receives a 120-second ranking penalty. This is deterministic and is not a traffic-aware route.

## API overview and access rules

| Method and path | Access/behavior |
|---|---|
| `POST /v1/auth/register`, `POST /v1/auth/login` | Public, but controller exists only under `local`; returns a JWT and user/ambulance details. |
| `POST /dev/token` | Public in the `dev` profile only; issues a one-hour JWT. A driver request must include `ambulanceId`. |
| `POST /v1/emergencies` | In `local` and with no profile, requires a `CALLER` JWT; in `dev`, it is public for demonstrations. Requires `Idempotency-Key`. |
| `PUT /v1/ambulances/{callSign}` | Dispatcher; registers or updates capability idempotently. |
| `POST /v1/ambulances/{id}/pings` | Driver JWT bound to the same ambulance; batch limit 50. |
| `GET /v1/offers/mine`, `POST /v1/offers/{offerId}/accept`, `POST /v1/offers/{offerId}/decline` | Driver, scoped to its ambulance. |
| `GET /v1/fleet?bbox=minLon,minLat,maxLon,maxLat` | Dispatcher; bounding-box fleet positions. |
| `GET /v1/trips?status=...` | Dispatcher; at most 50 rows; without `status`, excludes `COMPLETED` and `CANCELLED`. |
| `GET /v1/trips/{tripId}/timeline` | Dispatcher; recorded trip events. |
| `GET /v1/trips/{tripId}/track` | Dispatcher only; returns recorded location history for track replay. |
| `POST /v1/trips/{tripId}/status` | Driver assigned to that trip; illegal transitions return `409` and are audited. |
| `POST /v1/trips/{tripId}/cancel` | Dispatcher; requires a reason and writes an audit row. |
| `GET /v1/trips/{tripId}/stream?token=...` | Public HTTP route with trip-specific tracking-token validation; emits current status, available latest location, and subsequent events. |
| `POST /v1/demo/reset`, `POST /v1/demo/offline` | Local profile only; dispatcher reset and own-driver offline action, respectively. |
| `GET /actuator/health`, `GET /actuator/prometheus` | Exposed actuator endpoints. |

## Failure behavior

| Failure | Current behavior |
|---|---|
| Kafka unavailable during ping publication | API waits up to two seconds for acknowledgement and responds with `503`; it does not return a success response for an unacknowledged publish. |
| Redis unavailable during dispatch/fleet lookup | Redis-dependent lookup fails; dispatch has no Postgres full-scan fallback. The exact HTTP response for a Redis client exception is not normalized by a dedicated handler. |
| Redis unavailable in processor | Listener processing fails and uses the processor's Kafka error handler: two 500 ms retries after the first attempt, then publish to `ambulance.locations.dlt`. |
| Processor stops before consuming/committing | Kafka retains the consumer offset for redelivery. History writes are transactional and idempotent on `(ambulance_id, ts)`; the test covers a write-before-ack replay. |
| AI provider absent/fails/times out/returns invalid data | Rules classification is used; reason and fallback are recorded. Caller severity cannot be lowered. |
| SSE client disconnects | The API removes the subscriber after emitter completion/error. A new connection gets current trip status and latest Redis position, not a durable replay of every missed event. |

## Known limitations and future work

- No production profile or identity provider is defined. Compose requires explicit database and signing secrets; dev tokens, local demo accounts, and public emergency intake under the `dev` profile must not be exposed.
- Local demo usernames/passwords are fixed (`demo-*` / `demo123`) and intended only for local use.
- HS256 uses a shared symmetric key; there is no key rotation, refresh-token flow, revocation list, external identity provider, or account recovery.
- The trip tracking token is passed in the SSE query string. Protect access logs and browser history accordingly; no production token-redaction policy is implemented here.
- `GET /v1/trips/{id}/track` is restricted to dispatchers; there is no patient/caller-facing history endpoint beyond the token-protected SSE stream.
- SSE subscribers are held in process memory. Multi-instance event fan-out and durable replay are out of scope.
- The SSE broadcaster forwards raw location-topic events without consulting the processor's anomaly/out-of-order result. Redis-backed fleet positions can remain correct while a caller's live map briefly receives an anomalous or old point.
- Redis has no dedicated automated rebuild job after loss/restart; new valid pings repopulate locations. Redis failure blocks dispatch instead of scanning Postgres.
- DLT contents are not surfaced through an operator UI or alerting workflow.
- State enums are checked in application logic; most status/capability columns are plain text in the schema rather than DB enum/check constraints.
- Fleet movement and auto-accept are synthetic. The local simulator moves most seeded vehicles and auto-accepts; it does not model real routes, hospital capacity, staffing, or patient outcomes.
- The rule classifier is keyword-based and synthetic evaluation data is not a clinical validation set. Real-AI evaluation is opt-in and does not enforce a minimum agreement threshold.
- No benchmark results, latency SLOs, alert thresholds, or supported production throughput are asserted by the repository.

Potential future work includes production-grade identity and secret management, authorization review for tracking/history endpoints, Redis recovery/rebuild operations, DLT alerting/replay, distributed SSE delivery, road-network ETA, broader failure-injection tests, and measured load/latency baselines.
