# AmbuTrack: Ambulance Dispatch and Live Tracking (Original Project Specification, v1.1)

This specification records the project's original functional and operational goals. For implemented behavior and known deviations, see [README.md](README.md) and the project documentation under [`docs/`](docs/).

> **Safety notice:** educational portfolio project with synthetic data only. It must not be presented or used as a real emergency service.

> **Inspiration credit (put in README):** idea of AI triage and live tracking page inspired by `Parth152-create/emergency-dashboard` (MIT). AmbuTrack is a fresh design and codebase. Also a successor to the author's Smart 108 (Smart India Hackathon 2018).

---

## 0. Rules for the AI coding tool (read first, obey always)

1. Read this whole file. Implement **only the step I name** from section 12.
2. **Write tests first**, then the code. Show me the exact commands to run and verify.
3. Do **not** add features, services, libraries or modules not listed here. If something is missing or ambiguous, ask me instead of guessing.
4. Every schema change is a **new Flyway migration** (never edit an old one).
5. No secrets in code. Use environment variables and keep `.env.example` updated.
6. Tests use **real infrastructure via Testcontainers** (Postgres+PostGIS, Kafka, Redis). No mocking of these. WireMock is allowed only for the AI provider and OSRM.
7. Every time-based rule uses an **injectable `java.time.Clock`**. Never call `Instant.now()` directly in business logic.
8. **Never invent performance numbers.** README numbers come only from my own measured runs.
9. Keep packages layered: `api` (controllers/DTOs), `domain` (pure logic, no Spring), `infra` (JPA, Kafka, Redis, HTTP clients), `config`.
10. Errors use `application/problem+json`.

---

## 1. Goal and scope

**Goal:** a backend that takes an emergency request, picks the nearest suitable ambulance **safely (no double assignment)**, ingests live GPS pings through a streaming pipeline, and streams live trip status to the caller.

**In scope (MVP):** emergency intake with idempotency, AI + rule-based severity triage, ping ingestion via Kafka, Redis latest position and GEO index, location history, atomic dispatch with offers and timeouts, stale detection, live tracking via SSE, fleet view, trip lifecycle and timeline, fleet simulator, metrics, Docker Compose, CI, load test.

**Out of scope (do not build):** Keycloak, hospitals and bed capacity, geofencing, WebSocket ingest, multi-instance SSE via Redis pub/sub, rate limiting, Kubernetes, mobile app, payments, real medical data, real traffic data.

**Phase 2 (only after MVP is done):** hospital capacity and recommendations, geofence arrival detection, rate limiting (Bucket4j), partitioned history with retention, Grafana dashboard, Redis-down fallback, OSRM road ETA.

## 2. Stack (fixed)

Java 21, Spring Boot 3.x (latest stable; pick one version, do not mix), Maven wrapper, PostgreSQL 16 + PostGIS, Flyway, Kafka (single broker, KRaft), Redis 7, Spring Security OAuth2 resource server (HMAC JWT), Resilience4j (circuit breaker), Micrometer + Prometheus, springdoc-openapi, JUnit 5, AssertJ, Awaitility, Testcontainers, WireMock, k6, Docker Compose, GitHub Actions.

**Modules (Maven multi-module):**

| Module | Type | Job |
|---|---|---|
| `common` | library | shared DTOs, ping model, Kafka topic names |
| `ambutrack-api` | service | REST, dispatch, SSE, triage, security |
| `ambutrack-processor` | service | consumes pings: Redis updater, history writer |
| `fleet-simulator` | CLI app | simulates ambulances and drivers |

## 3. Architecture

```
fleet-simulator --HTTP pings--> ambutrack-api --> Kafka topic ambulance.locations (key = ambulanceId)
                                                      |-- group "location-updater" --> processor --> Redis (latest + GEO)
                                                      |-- group "history-writer"   --> processor --> Postgres (batch insert)
                                                      |-- group "sse-broadcaster"  --> api       --> SSE clients
caller/dispatcher/driver --> ambutrack-api --> Postgres (trips, offers, ambulances, audit)
                                          --> Redis GEOSEARCH (candidate hints)
                                          --> Triage: Groq LLM (timeout + circuit breaker) or rule-based fallback
```

**Key design decisions (write one ADR each):**
- **Postgres is the source of truth. Redis is a hint.** GEO returns candidates fast, but a candidate is only usable if the Postgres conditional update succeeds.
- Kafka gives burst absorption, per-ambulance ordering (key = ambulanceId) and fan-out to three independent consumer groups.
- SSE instead of WebSocket: tracking is one-way, plain HTTP, simpler.
- Straight-line ETA first (OSRM later).
- AI is optional and never on the critical path (timeout + fallback).

## 4. Domain definitions

- **Ping:** `{lat, lon, speedKmh, heading, timestamp}`.
- **Ambulance status:** `AVAILABLE`, `OFFERED`, `ASSIGNED`, `STALE`, `OFFLINE`.
- **Capability:** `BLS` < `ALS` (ALS can serve BLS requests).
- **Severity:** `LOW` < `MEDIUM` < `CRITICAL`.
- **Stale:** no valid ping for more than 30 seconds.
- **ETA seconds** = `haversine_km * 1.3 / 40 * 3600` (road factor 1.3, speed 40 km/h, both configurable).

**Trip states and legal moves (anything else returns 409 and is audited):**

```
REQUESTED -> DISPATCHING -> ASSIGNED -> EN_ROUTE_TO_PATIENT -> ON_SCENE -> TRANSPORTING -> AT_HOSPITAL -> COMPLETED
DISPATCHING -> ESCALATED            (after 5 unanswered/declined offers)
any non-terminal -> CANCELLED       (dispatcher, with reason)
Terminal: COMPLETED, CANCELLED. ESCALATED needs a dispatcher action (Phase 2: reassign).
```

**Roles (JWT claim `role`):** `DRIVER` (claim `ambulanceId`, bound to one ambulance), `DISPATCHER`. Caller is unauthenticated but uses a tracking token.

## 5. Functional requirements (MVP)

Priority M = must. Each has an acceptance criterion that must become an automated test.

### 5.1 Intake and triage

| ID | Requirement | Acceptance |
|---|---|---|
| FR-1 | `POST /v1/emergencies` with `lat, lon, severity (optional), patientCount, requiredCapability, notes`. Requires `Idempotency-Key` header. Lat -90..90, lon -180..180, patientCount 1..50, notes max 500 chars. | Same key + same body twice → one trip, same response. Same key + different body → 422. Invalid coordinates → 400. Missing key → 400. |
| FR-2 | Response `201` (replay `200`): `tripId, status, trackingToken, severity, triageSource, assignedAmbulanceId (null), etaSeconds (null)`. Token is 32 random bytes base64url, **only its SHA-256 hash is stored**, expires in 6 h, compared with `MessageDigest.isEqual`. Tokens never appear in logs. | Token works for its trip only. Expired or wrong token → 404. |
| FR-3 | **AI triage** (see section 7). Final severity = `max(callerSeverity, triageSeverity)`. If caller omits severity, triage decides. | Never downgrades caller severity. Dispatch still works when the AI is down. |

### 5.2 Dispatch

| ID | Requirement | Acceptance |
|---|---|---|
| FR-4 | After intake, trip becomes `DISPATCHING`. Candidates: Redis `GEOSEARCH` within 10 km (expand to 25 km if none), ambulances with fresh position, capability ≥ requested. Each candidate must pass the Postgres claim (FR-7) to be offered. | Fixture fleet returns the expected set. |
| FR-5 | Ranking by ETA. `CRITICAL`: ETA only. `LOW`/`MEDIUM` requesting BLS: an ALS ambulance gets a **+120 s penalty** to keep ALS free. Ties broken by ambulanceId. An ambulance is never offered twice for the same trip. | Deterministic order for a fixed fleet. |
| FR-6 | One offer at a time, 20 s timeout (configurable). Decline or timeout releases the ambulance and moves to the next candidate. After 5 non-accepted offers the trip becomes `ESCALATED`. Expired offers are processed by a scheduler using `SELECT ... FOR UPDATE SKIP LOCKED`. | With a fake clock: advance 20 s → next ambulance offered; after 5 → `ESCALATED`. Accepting an expired offer → 409. |
| FR-7 | **Atomic claim:** `UPDATE ambulance SET status='OFFERED', version=version+1 WHERE id=? AND status='AVAILABLE'`; success only if 1 row updated. Accept moves ambulance to `ASSIGNED` and trip to `ASSIGNED`. Decline/expiry/cancel returns the ambulance to `AVAILABLE`. | **Race test: 2+ simultaneous emergencies for 1 ambulance, repeated 100 times → exactly one wins, zero double assignment.** |
| FR-8 | `POST /v1/trips/{id}/cancel` (DISPATCHER) with a reason. Audited. | Audit row exists, ambulance released. |

### 5.3 Telemetry ingestion

| ID | Requirement | Acceptance |
|---|---|---|
| FR-10 | `POST /v1/ambulances/{id}/pings` accepts a batch of up to 50. Returns `202` **after Kafka acks (`acks=all`)**. A DRIVER token can post only for its own ambulance. | Wrong ambulance → 403. Kafka down → 503 (driver retries), no silent loss. |
| FR-11 | Validation: lat/lon in range, speed 0..200 km/h, timestamp not more than 30 s in the future. Invalid pings are rejected individually and counted. | Response lists `rejected[{index, reason}]`; `accepted` count correct. |
| FR-12 | Anomaly filter (in processor): if implied speed from the previous valid ping exceeds 250 km/h, store the ping with `anomalous=true` and do **not** update latest position. | GPS jump does not move the ambulance on the live view. |
| FR-13 | Out-of-order: a ping older than the stored latest never overwrites it (still saved in history). | Replayed old ping leaves latest unchanged. |
| FR-14 | Processor: `location-updater` writes `amb:latest:{id}` and the `amb:geo` set; `history-writer` batch-inserts (up to 500 rows or 200 ms). Offsets are committed **only after the write**. Failures after retries go to `ambulance.locations.dlt`. | Redelivery creates no duplicate rows (unique `(ambulance_id, ts)`, `ON CONFLICT DO NOTHING`). Killing the processor mid-run loses nothing. |
| FR-15 | Stale job (every 5 s, injectable clock): ambulance with no valid ping for 30 s becomes `STALE` and is removed from `amb:geo`. A valid ping returns it to `AVAILABLE` (conditional update from `STALE` only). | Stale ambulance receives no offers. |

### 5.4 Tracking and lifecycle

| ID | Requirement | Acceptance |
|---|---|---|
| FR-17 | `GET /v1/trips/{id}/stream?token=` returns SSE events `location`, `status`, `eta`, plus keep-alive every 15 s. Events come from the `sse-broadcaster` Kafka consumer group in the API. | Client receives an update within 1 s of ingestion in the local test. |
| FR-18 | On connect the stream first sends the **current state**, then live events. Reconnecting always sends current state again. | Disconnect and reconnect shows the current position. |
| FR-19 | Invalid or expired token → `404` with no information leak (same body as unknown trip). | Verified for wrong token, expired token, unknown id. |
| FR-21 | `GET /v1/fleet?bbox=minLon,minLat,maxLon,maxLat` (DISPATCHER) returns latest position and status of ambulances inside the box. | Matches the simulator's known positions. |
| FR-22 | `POST /v1/trips/{id}/status` (DRIVER of the assigned ambulance). State machine enforces order and role. | Illegal transition → 409 and an audit row. |
| FR-24 | Every status change and offer is written to `trip_event` (timeline). `GET /v1/trips/{id}/timeline` (DISPATCHER). | Timeline complete and ordered. |
| FR-25 | `GET /v1/trips/{id}/track` returns the recorded path in time order (from history). Simulator can replay it. | Replay equals recorded points. |

### 5.5 Offers (driver side)

`GET /v1/offers/mine` → `{offerId, tripId, pickup:{lat,lon}, expiresAt}` (DRIVER; 204 if none). `POST /v1/offers/{id}/accept` and `/decline`. A driver can act only on offers for its own ambulance (403 otherwise).

### 5.6 Operations

| ID | Requirement | Acceptance |
|---|---|---|
| FR-29 | Health endpoints, `/actuator/prometheus`, structured JSON logs with `tripId` and `ambulanceId` (MDC). | Visible in Prometheus format. |
| FR-31 | Simulator flags: `--ambulances 200 --interval 3 --city-size 20 --seed 42 --noise 0.01 --jump-rate 0.001 --auto-accept`. City is a grid around Bengaluru (12.9716, 77.5946). `--auto-accept` makes drivers poll offers, accept with a configurable probability, drive to the pickup and send status updates. Registers its ambulances at startup via `PUT /v1/ambulances/{callSign}` (idempotent, DISPATCHER token). | Same seed gives identical movement. |

## 6. Data model (Flyway migrations)

```
ambulance(id uuid pk, call_sign text unique, capability text, status text, last_ping_at timestamptz, version bigint)
trip(id uuid pk, status text, severity text, triage_source text, pickup geography(Point,4326),
     patient_count int, required_capability text, notes text, ambulance_id uuid null,
     tracking_token_hash bytea, token_expires_at timestamptz,
     idem_key text unique, request_hash text, created_at, updated_at)
offer(id uuid pk, trip_id, ambulance_id, status text /*PENDING|ACCEPTED|DECLINED|EXPIRED*/, offered_at, expires_at)
trip_event(id bigserial pk, trip_id, type text, detail jsonb, created_at)
trip_triage(id bigserial pk, trip_id, source text /*AI|RULES*/, model text null, severity text,
            confidence numeric null, reason text null, latency_ms int, fallback_reason text null, created_at)
ambulance_location(ambulance_id, ts timestamptz, location geography(Point,4326), speed_kmh, heading, anomalous boolean,
                   PRIMARY KEY (ambulance_id, ts))
audit_log(id bigserial pk, actor text, action text, resource text, detail jsonb, created_at)
```

Indexes: `offer(status, expires_at)`, `trip(status)`, `ambulance(status)`. (Table partitioning of `ambulance_location` is Phase 2.)

**Redis:** `amb:latest:{id}` (hash: lat, lon, speed, heading, ts), `amb:geo` (GEO set). **Kafka topics:** `ambulance.locations` (6 partitions, key = ambulanceId), `ambulance.locations.dlt`.

## 7. AI triage module (FR-3 in detail)

- Interface `TriageClassifier { TriageResult classify(TriageInput) }`. Implementations: `GroqTriageClassifier` (LLM) and `RuleBasedTriageClassifier` (keywords, e.g. "chest pain", "unconscious", "not breathing", "bleeding" → CRITICAL; "fracture", "fever" → MEDIUM; default LOW/MEDIUM). A `ResilientTriageService` orchestrates them.
- **Input sent to the AI: notes text and patient count only.** No coordinates, no identifiers.
- Call Groq's OpenAI-compatible chat completions API with `temperature 0`. Ask for JSON only: `{"severity":"LOW|MEDIUM|CRITICAL","confidence":0..1,"reason":"..."}`. Parse strictly; anything else counts as failure.
- **Timeout 1500 ms** (configurable). Circuit breaker (Resilience4j): open at 50% failures over 10 calls, stay open 30 s.
- On timeout, error, open circuit, invalid JSON or invalid enum → fallback to rules; record `fallback_reason`. The trip continues either way.
- **Safety rule:** final severity = `max(caller, triage)`. AI can raise, never lower.
- Config: `AMBUTRACK_TRIAGE_PROVIDER=groq|rules` (default `rules` when no key is set), `GROQ_API_KEY`, `GROQ_MODEL` (env, no hardcoded model), `AMBUTRACK_TRIAGE_TIMEOUT_MS`.
- Every result is stored in `trip_triage`. Metrics: `triage_latency`, `triage_fallback_total{reason}`, `triage_escalations_total`.
- **Tests:** WireMock for success, 500, timeout (slow response), malformed JSON, unknown severity, circuit open; caller CRITICAL + AI LOW stays CRITICAL; AI escalation changes ranking.
- **Eval set:** `src/test/resources/triage-eval.json` with 40 to 50 synthetic notes labeled by you. CI runs the rule-based classifier on it. A manual Maven profile `-Peval` runs the real AI and prints agreement %; paste only your own measured result in the README.

## 8. Non-functional requirements

| Area | Requirement |
|---|---|
| Performance (measure, never claim in advance) | Target to *test*: 200 ambulances at 1 ping/3 s (≈67 pings/s) comfortably; stretch: 1,000 ambulances. Record pings/s sustained, ingestion-to-SSE delay (p50/p99), dispatch time (p50/p99), consumer lag, and hardware. |
| Reliability | No accepted ping lost when the processor restarts. No double assignment ever. Postgres wins over Redis on any conflict. |
| Security | JWT roles; driver bound by claim; tracking tokens random, hashed, expiring; secrets from env; no tokens in logs. Dev tokens come from `POST /dev/token` **only under profile `dev`**. |
| Privacy | Synthetic data only; AI receives minimal text; caller notes visible to dispatchers only. |
| Observability | Metrics: pings/s, rejected and anomalous counts, consumer lag, dispatch latency, offers per trip, escalations, SSE client count, triage metrics. |
| Maintainability | Layered packages, OpenAPI at `/swagger-ui`, ADRs in `docs/adr/`. |
| Portability | `docker compose up` starts everything. |

## 9. Test scenarios (each becomes a named test class listed in the README)

| # | Scenario | How | Expected |
|---|---|---|---|
| S1 | Emergency near a cluster | fixed fleet fixture | nearest by ETA offered first |
| S2 | Driver does not answer | advance fake clock 20 s | next ambulance; after 5, `ESCALATED` |
| S3 | Two emergencies, one ambulance | parallel requests × 100 | exactly one holds it |
| S4 | Ambulance goes offline | stop its pings | `STALE` after 30 s; no new offers |
| S5 | GPS jumps 50 km | simulator `--jump-rate` | anomalous flag; live position unchanged |
| S6 | Out-of-order pings | shuffle within 20 s | latest unchanged by old pings |
| S7 | Kafka down | stop broker | ingestion 503; no silent loss |
| S8 | Processor crash mid-batch | kill during run | no lost or duplicate history rows |
| S9 | Browser reconnects | drop and restore SSE | current state first |
| S10 | Wrong token or role | other driver's ambulance; expired token | 403 or 404 |
| S11 | Idempotent intake | same key twice, parallel | one trip |
| S12 | AI down or slow | WireMock faults | fallback to rules; dispatch works |
| S13 | Replay | record a trip, replay | identical path |
| S14 | Load | k6 / simulator burst | record measured numbers (not a pass/fail claim) |

**Invariants checked after scenarios:** no ambulance assigned to two active trips; history unique per `(ambulance, ts)`; Redis latest never older than the newest valid ping in Postgres; no non-terminal trip stuck beyond its timeouts.

## 10. Deployment

- Multi-stage Dockerfile per service, non-root user, health checks.
- `docker-compose.yml`: postgres (postgis image), kafka (KRaft), redis, api, processor, simulator (compose profile `sim`). Prometheus + Grafana are Phase 2.
- GitHub Actions: on push, `./mvnw verify` (needs Docker for Testcontainers); on version tag, build and push images to GHCR.
- Do not expose Postgres, Kafka or Redis ports beyond localhost.
- Smoke test script: create an emergency, run the simulator briefly, confirm the SSE stream receives a `location` event.

## 11. Risks and decisions to document (ADRs, one short file each)

1. Why Kafka and Redis both (different jobs). 2. Postgres truth, Redis hint. 3. Why SSE not WebSocket. 4. Why straight-line ETA first. 5. Why conditional-update claims and SKIP LOCKED. 6. Triage fallback and never-downgrade rule. 7. What happens when Redis or Kafka fail (honest: Redis-down fallback is Phase 2).

## 12. Build plan (one step at a time, about 4 weeks part-time)

| Step | Build | Done when |
|---|---|---|
| 1 | Maven multi-module, Compose (Postgres/PostGIS), Flyway V1, health endpoint, Testcontainers base test | app starts; tables exist; test passes |
| 2 | Domain: trip state machine + ambulance status rules + unit tests | all legal and illegal transitions tested |
| 3 | JWT security: roles, ambulance claim, dev token endpoint | FR-10 role rules; S10 |
| 4 | Intake + idempotency + tracking token (rules-based triage stub) | FR-1, FR-2, FR-19; S11 |
| 5 | AI triage module with fallback + eval set | FR-3; S12 |
| 6 | Fleet simulator (movement, noise, jumps, deterministic seed) | same seed, same output |
| 7 | Ping ingestion to Kafka with validation | FR-10 to FR-11; S7 |
| 8 | Processor: Redis latest + GEO, anomaly, out-of-order, history writer, DLT | FR-12 to FR-14; S5, S6, S8 |
| 9 | Dispatch: candidates, ranking, offers, atomic claim, timeouts, cancel | FR-4 to FR-8; S1, S2, S3 |
| 10 | Stale detection | FR-15; S4 |
| 11 | SSE tracking, fleet view, status updates, timeline, track/replay, simulator `--auto-accept` | FR-17 to FR-25; S9, S13 |
| 12 | Metrics, Dockerfiles, Compose all-in-one, CI, k6, smoke test | green CI |
| 13 | README, architecture diagram, ADRs, measured results | Definition of done |

## 13. Definition of done

`docker compose up` works; `./mvnw verify` passes with Docker running; CI is green; README has quick start, architecture diagram, scenario table with test class names, **your own measured results with hardware**, the trade-offs from section 11, the AI eval result, and the inspiration credit; deployment smoke test run at least once; **no invented metrics**.
