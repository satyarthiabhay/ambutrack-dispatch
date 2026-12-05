# Senior Interviewer Analysis

This review evaluates the repository as an interview project, not as a production medical-dispatch system. Findings are based on the implementation, tests, Compose configuration, and migrations in this repository.

## Strengths mapped to senior-level skills

| Skill | Evidence |
|---|---|
| Concurrency and data integrity | Ambulance claims use a conditional Postgres update; pending-offer expiry uses `FOR UPDATE SKIP LOCKED`; the integration test races two trips for one ambulance over 100 iterations. |
| Idempotent API design | Intake uses a unique idempotency key plus a canonical request hash; same-body retries replay the response and changed-body retries return 422. A parallel eight-request test checks that only one trip is created. |
| Explicit domain modeling | Trip and ambulance transitions are represented by domain state rules, use an injectable `Clock`, and test legal and illegal transitions. |
| Distributed systems boundaries | Kafka carries keyed location events to independent consumers; Postgres owns durable state, while Redis stores derived latest/GEO lookup data. |
| Failure handling | Ping ingestion waits for Kafka acknowledgement and returns 503 on failure; processor listeners retry before using a DLT; optional AI triage falls back to rules. |
| Security fundamentals | HS256 JWTs carry a role and driver ambulance claim; method-level checks scope driver operations to their own ambulance. Local passwords are BCrypt encoded. |
| Test strategy | Testcontainers exercise Postgres/PostGIS, Redis, and Kafka; WireMock simulates AI provider success and failures; fake-clock dispatch tests avoid wall-clock waits. |
| Operational awareness | Actuator exposes health and Prometheus metrics; structured logs and selected trip-event MDC fields exist; Compose defines service health checks. |
| Delivery pragmatism | Four Maven modules separate shared types, API, processor, and simulator. The static demo uses plain JavaScript with no frontend build chain. |

## Weaknesses and risks

### Concurrency

- The core assignment invariant is well-protected and has a meaningful 100-round race test, but that test calls the service directly rather than racing the full HTTP flow and external clients.
- Offer retry and stale-detection scheduling are process-local Spring schedulers. Database locking helps with multiple instances for expiry/stale rows, but scheduler ownership, fairness, and high-contention behavior are not load-tested.
- `dispatchNext` queries candidate status and Redis hashes per candidate after the GEO result, which may become an N+1 query/lookup pattern at larger fleet sizes. No scale benchmark is committed.

### Consistency and recovery

- Postgres is authoritative for assignments and history; the Redis index is consulted for dispatch. Redis failure blocks dispatch instead of falling back to a DB scan.
- Redis is derived, but there is no dedicated recovery/rebuild job after a Redis data loss. New valid pings repopulate locations; local application startup seeds the local demo positions.
- The `sse-broadcaster` consumes raw location-topic records independently; it does not apply the Redis updater's anomaly/out-of-order filtering. A caller marker can therefore reflect a point that the dispatcher fleet map (Redis latest) ignores.
- The history writer is idempotent on `(ambulance_id, ts)`, and its controlled write-before-ack test verifies replay safety. That test does not kill a running processor process mid-batch.
- `ambulance.locations.dlt` is configured, but the repository does not include a DLT browser, alert, or replay tool.
- The database uses plain text for most status/capability columns; only local user role and driver/ambulance association receive explicit checks.
- Trip events and audit rows are written to Postgres. There is no transactional outbox between database state changes and an external event bus; current SSE status/ETA publication uses in-process application events after transaction commit.

### Security

- There is no production profile or production identity provider. `dev` exposes a token-minting endpoint and permits public emergency intake for local demonstrations; the default profile requires a caller JWT.
- Compose requires explicit local database and signing secrets and does not provide known fallback credentials. The local and dev profiles still contain demo-only behavior and must not be exposed to the internet.
- JWTs are HS256 tokens with a one-hour lifetime; no rotation, refresh, revocation, key separation service, or external identity integration is implemented.
- `GET /v1/trips/{id}/track` requires a dispatcher role. Caller-facing tracking is limited to the separate trip-token-protected SSE stream.
- The SSE tracking token is sent in a query parameter and is usable for six hours. No explicit access-log or telemetry redaction policy is implemented.
- The local profile has fixed demo credentials (`demo123`) by design. It should remain local and synthetic.

### Observability

- Useful counters, timers, gauges, Kafka lag, health, and Prometheus exposition exist, but there are no alert rules, dashboards, service-level objectives, or retention configuration in the repository.
- Trip-event logs set MDC `tripId`, and optionally `ambulanceId`; the rest of the application logs are not uniformly correlated.
- Redis client failures are not normalized by a dedicated API error handler. Operators may see an unhandled server error rather than a dependency-specific response.
- DLT count/age, database pool saturation, dispatch queue age, and per-stage ping latency are not explicitly monitored.

### Test gaps and fidelity

- S8 is a controlled redelivery test around a database write and offset acknowledgement, not an actual process-kill test.
- S9 tests backend SSE reconnect/current state and Kafka location delivery, not a browser network interruption/reconnect end-to-end.
- S10 covers missing authentication, wrong role, and driver-to-ambulance binding, but not JWT expiry or authorization of every protected endpoint.
- S13 verifies stored track points are returned in timestamp order. It does not assert equality between a live route and visual UI replay.
- The offline rule evaluation prints agreement on synthetic data but asserts only that at least one case matches. The real-AI evaluation checks sample bounds and prints the agreement; it has no minimum accuracy threshold.
- k6 script has no thresholds. It sends a ping and an emergency per iteration, so a configured iteration rate is not a published performance result.
- UI behavior has no Playwright/browser automation in the repository. The local smoke script exercises the API flow, not browser rendering.
- The project has no performance measurements or committed hardware/environment details.

## Prioritized improvement list

1. **Define a production security boundary:** add production identity management and key rotation, and continue reviewing role/ownership rules for every trip/fleet/history endpoint.
2. **Protect tracking data:** keep tracking tokens excluded from access logs, browser telemetry, and error reporting; the trip-history endpoint is dispatcher-only.
3. **Specify and test recovery:** add an operator-visible DLT workflow and a Redis rebuild/resynchronization procedure; test broker restart and processor process termination rather than only controlled redelivery.
4. **Align live tracking with filtering:** share or reproduce the anomaly/out-of-order decision for SSE so the caller view cannot show a location the Redis-backed fleet view rejected.
5. **Make cross-component delivery explicit:** if requirements demand durable status/ETA fan-out, introduce an outbox or another recoverable publication mechanism instead of relying solely on in-process events.
6. **Add operational signals:** dashboards/alerts for DLT growth, consumer lag, Redis/Kafka dependency health, dispatch backlog, and stale fleet; define SLOs only after measuring.
7. **Expand end-to-end verification:** browser-level SSE reconnect and dispatcher/driver flows, authorization matrix tests, expiry tests, and failure injection for Redis/Postgres.
8. **Measure before optimizing:** benchmark query counts and dispatch/ingestion latency at stated fleet sizes; then address candidate lookup round trips if results justify it.
9. **Improve triage evaluation responsibly:** label dataset provenance, establish review criteria, add minimum test/evaluation thresholds only when justified, and retain an explicit statement that the model is not clinically validated.

## 25 likely interview questions and concise answers

1. **Why is Postgres the assignment source of truth?**  
   It provides transactional durable state; Redis GEO only suggests candidate IDs, and a conditional Postgres update must claim the ambulance.

2. **How do you prevent two trips from claiming one ambulance?**  
   The claim updates only rows whose status is still `AVAILABLE`; exactly one concurrent update can change that status.

3. **Why use a row lock on the trip as well?**  
   `dispatchNext` locks its trip row and checks for a pending offer so concurrent attempts for the same trip do not create multiple active offers.

4. **How does idempotency work?**  
   The API hashes a canonical representation of the request and stores it with a unique idempotency key. Identical retries replay; changed payloads return 422.

5. **How is the tracking token stored?**  
   It is a 32-byte HMAC-SHA256 of the trip UUID under a configured secret. The database stores a SHA-256 hash, validates with constant-time comparison, and expires it after six hours. An expired idempotent retry returns `410 Gone` rather than an unusable token.

6. **Is the tracking token random?**  
   No. The implementation derives it deterministically from the trip UUID and secret so a same-key replay can return the same token. That differs from generating a fresh random token per request.

7. **Why Kafka for location pings?**  
   A keyed durable topic fans the same event stream to independent Redis, history, and SSE consumer groups without coupling the API request to all consumers.

8. **Does the system provide exactly-once processing?**  
   No end-to-end exactly-once guarantee is claimed. Kafka can redeliver; Postgres history uses a composite primary key and `ON CONFLICT DO NOTHING`, while Redis ignores non-newer timestamps.

9. **How is per-ambulance ordering supported?**  
   The producer uses the ambulance UUID as the Kafka key; Kafka orders records within the resulting partition, and Redis adds a timestamp check.

10. **What happens when Kafka is unavailable to the API?**  
    The producer waits up to two seconds for an acknowledgement; publish failure is mapped to HTTP 503.

11. **What happens when a processor listener fails?**  
    The configured error handler retries twice with a 500 ms fixed backoff after the initial attempt, then publishes to `ambulance.locations.dlt`.

12. **What if Redis is down during dispatch?**  
    Dispatch cannot perform GEO/latest-location lookup and has no full database scan fallback; a dedicated Redis exception response is not configured.

13. **How are GPS jumps treated?**  
    The processor calculates implied distance/time speed against Redis latest. Above 250 km/h it does not update Redis latest; history records the ping as anomalous.

14. **How are out-of-order pings treated?**  
    A timestamp that is not newer than Redis latest is ignored for latest-position update. History may still record it, subject to its unique key.

15. **How does stale detection work?**  
    The API checks every five seconds by default; a non-offline ambulance with no valid ping for 30 seconds, measured from last ping or registration, becomes stale and is removed from GEO.

16. **How does an ambulance recover from stale?**  
    A valid processed ping advances `last_ping_at` and conditionally changes `STALE` to `AVAILABLE`; the updater restores its GEO position.

17. **How is ETA calculated?**  
    Haversine distance times road factor divided by average speed. Defaults are 1.3 and 40 km/h; there is no road-network or traffic provider.

18. **How does ALS ranking work?**  
    ALS can satisfy either capability. For non-critical BLS requests only, an ALS candidate receives a 120-second ETA ranking penalty; critical requests rank on ETA.

19. **What causes escalation?**  
    Five offers marked declined or expired cause a dispatching trip to become `ESCALATED`. No candidates alone does not count as an offer attempt.

20. **How does optional AI triage fail safely?**  
    A 1.5-second default request timeout and Resilience4j circuit breaker guard the provider; provider failures, invalid responses, and an open circuit fall back to rules.

21. **What does the never-downgrade rule mean?**  
    If the caller supplied a severity, the final trip severity is the maximum of caller and classifier severity.

22. **What does an SSE reconnect guarantee?**  
    A new connection gets current trip status and the latest Redis location when assigned. It does not replay every event missed while disconnected.

23. **How are local and dev authentication different?**  
    `local` supports BCrypt-backed account login/register and seeded demo users, with no `/dev/token`; `dev` exposes a token-minting endpoint for synthetic clients.

24. **What parts of the concurrency and recovery story are actually tested?**  
    Dispatch uses a 100-iteration service-level competing-trip race. The history test performs controlled redelivery after a write and checks deduplication, but does not kill a processor process.

25. **What would you measure before claiming production readiness?**  
    Throughput, dispatch p50/p99, ingestion-to-SSE delay, consumer lag, DLT behavior, recovery time, and security/authorization coverage on named hardware and configuration. The repository currently publishes no measured values.
