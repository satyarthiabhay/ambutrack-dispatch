# AmbuTrack Manual

This manual describes the repository as implemented. AmbuTrack is a portfolio/demo application, not an emergency-care system.

## Prerequisites

| Requirement | Version or note |
|---|---|
| Windows | PowerShell is used in the commands below. |
| Java | JDK 21. |
| Docker | Docker Desktop with the Compose v2 plugin; the Docker daemon must be running. Testcontainers also needs Docker. |
| Maven | No separate installation is required; `mvnw.cmd` downloads Maven 3.9.15. |
| Python | Python 3 for the standard-library smoke scripts. |
| k6 | Optional; required only for the load script. The repository does not pin a k6 version. |
| Browser and internet access | Required for the `/app/` page's Leaflet 1.9.4 and OpenStreetMap tile CDNs. |

Compose currently pins PostGIS `16-3.4`, Kafka `3.8.0`, and Redis `7-alpine`. The browser UI uses Leaflet `1.9.4`.

Verify the local tools before continuing:

```powershell
java -version
docker compose version
python --version
```

## Windows: start the complete local stack

Open PowerShell in the repository root:

```powershell
Set-Location D:\Project\AmbuTrack
Copy-Item .env.example .env
```

Edit `.env` before starting. Set `POSTGRES_PASSWORD`, `AMBUTRACK_JWT_SECRET`, and `AMBUTRACK_TRACKING_TOKEN_SECRET`; the two secrets must be different and at least 32 bytes. The sample file leaves sensitive values blank, and Compose refuses to start until they are set. Never expose this local demo setup to the public internet.

Start the services and inspect their health:

```powershell
docker compose up --build -d
docker compose ps
Invoke-RestMethod http://localhost:8080/actuator/health
```

The default Compose profile is `local`. It starts the API, processor, PostgreSQL/PostGIS, Kafka, and Redis. The API seeds the demo users and fleet and runs the local simulation. The separate CLI simulator is not part of the default profile.

| Service | Host address / port | Notes |
|---|---|---|
| API, UI, Prometheus | `http://localhost:8080` | Host binding is `127.0.0.1`; change with `API_HOST_PORT`. |
| PostgreSQL/PostGIS | `localhost:5432` | Change with `POSTGRES_HOST_PORT`. |
| Kafka external listener | `localhost:29092` | Containers use `kafka:9092`. |
| Redis | `localhost:6379` | |
| Processor actuator | `http://localhost:8081/actuator/health` | Container listens on 8080; Compose maps host 8081. |
| Simulator | No published port | Enabled with the `sim` Compose profile. |

Open [http://localhost:8080/app/](http://localhost:8080/app/). The health endpoint is `/actuator/health`; Prometheus exposition is `/actuator/prometheus`. The UI contains a navigation link to `/swagger-ui`, but the repository has no springdoc dependency or matching controller, so do not assume that route is available.

To stop containers but retain database data:

```powershell
docker compose down
```

## Run services from an IDE

First start only the infrastructure containers so the API and processor can run in the IDE without port conflicts:

```powershell
docker compose up -d postgres kafka redis
```

Open the Maven project in the IDE. Create run configurations for:

1. `com.ambutrack.api.AmbuTrackApiApplication`
2. `com.ambutrack.processor.AmbuTrackProcessorApplication`
3. Optionally, `com.ambutrack.simulator.FleetSimulatorApplication`

Set these environment variables on the API run configuration. Use the same database credentials as `.env`; do not copy the Compose-internal hostnames into an IDE process.

```text
SPRING_PROFILES_ACTIVE=local
DATABASE_URL=jdbc:postgresql://localhost:5432/ambutrack
DATABASE_USERNAME=ambutrack
DATABASE_PASSWORD=<the POSTGRES_PASSWORD value from .env>
KAFKA_BOOTSTRAP_SERVERS=localhost:29092
REDIS_HOST=localhost
REDIS_PORT=6379
AMBUTRACK_JWT_SECRET=<a distinct local secret of at least 32 bytes>
AMBUTRACK_TRACKING_TOKEN_SECRET=<a different local secret of at least 32 bytes>
```

Set the processor's database, Kafka, and Redis variables as above; it does not need the API's JWT or tracking-token secrets. The API's `local` profile starts its seeded-fleet simulation by default. To use the independent CLI simulator instead, start the API with the `dev` profile and configure the simulator run configuration with program arguments such as:

```text
--api-url http://localhost:8080 --ambulances 25 --interval 3 --city-size 20 --seed 42 --noise 0.01 --jump-rate 0.001 --auto-accept --accept-probability 1.0
```

The CLI simulator requests `/dev/token`, so it requires the API's `dev` profile; it does not work with the `local` profile. The simulator registers its fleet on startup and sends pings on each tick.

## Local UI and demo accounts

The local UI is plain HTML, CSS, and JavaScript served by the API at `/app/`. Leaflet 1.9.4 and OpenStreetMap tiles load from external CDNs. On the landing page, select a role and either log in or register. The **Use demo account** button logs in as the selected role. Each form has a **Fill sample data** button.

Seeded accounts (password `demo123`):

| Role | Username | Local demo behavior |
|---|---|---|
| Caller | `demo-caller` | Creates emergencies and follows a trip with its tracking token. |
| Dispatcher | `demo-dispatcher` | Views fleet/trips, selects timelines, cancels trips, replays recorded tracks, and resets demo state. |
| Driver | `demo-driver` | Owns the seeded ambulance `AMB-0001` (ALS); receives manual offers and can move it with the UI. |

The local profile seeds 25 ambulances (`AMB-0001` through `AMB-0025`) around Bengaluru. The other seeded ambulances move and auto-accept offers; `AMB-0001` is reserved for the manual driver flow. This is a simulation, not real fleet data.

### Caller walkthrough

1. Log in as `demo-caller`, or register a new caller.
2. Click the map to set pickup coordinates. **Fill sample data** also chooses a nearby sample pickup if none is set.
3. Submit the emergency. The UI creates a fresh `Idempotency-Key`, displays the returned trip ID, severity, and triage source, and opens an SSE stream using the tracking token.
4. Follow status, ETA, call sign, and the ambulance marker/path in the live tracking card.
5. **Retry same request** resends the saved body and key; it demonstrates idempotent replay rather than creating a second trip.

### Dispatcher walkthrough

1. Log in as `demo-dispatcher`.
2. The fleet map and active-trip table refresh every two seconds. The table shows up to 50 non-terminal trips by default; escalated trips are highlighted.
3. Select a trip ID to load its timeline. Use **Replay track** to animate stored, non-anomalous track points.
4. For a non-terminal trip, enter a cancellation reason and cancel it. **Reset demo** deletes trip/demo history and restores seeded fleet state while preserving demo accounts.

The HTTP endpoint also accepts `GET /v1/trips?status=...`; the UI table itself does not expose a status-filter control.

### Driver walkthrough

1. Log in as `demo-driver` (ALS, `AMB-0001`).
2. The driver view polls for an offer every second and displays its expiry countdown. Accept or decline the pending offer.
3. Use **Drive to pickup** to send periodic pings along a straight-line simulated path and transition the trip to `EN_ROUTE_TO_PATIENT` and then `ON_SCENE`.
4. Use the status button to advance through `TRANSPORTING`, `AT_HOSPITAL`, and `COMPLETED`.
5. **Go offline** removes this ambulance from the Redis GEO index; after no valid ping for 30 seconds it can become `STALE`. **Send GPS jump** submits a synthetic large displacement; the history processor records it as anomalous and the Redis-backed latest/fleet position is not moved. The independent SSE consumer currently forwards raw Kafka pings without applying that filter, so a caller's live marker may still reflect the jump.

## Simulator flags

The standalone CLI accepts these options (see `FleetSimulatorConfig`):

| Flag | Default | Meaning |
|---|---:|---|
| `--ambulances` | `200` | Number of simulated ambulances; must be at least 1. |
| `--interval` | `3` seconds | Delay between movement/ping loops; must be at least 1. |
| `--city-size` | `20` km | Movement area size; must be positive. |
| `--seed` | `42` | Seed for repeatable movement and acceptance decisions. |
| `--noise` | `0.01` | Movement noise, from 0 to 1. |
| `--jump-rate` | `0.001` | Probability parameter for injected GPS jumps, from 0 to 1. |
| `--api-url` | `http://localhost:8080` | API base URL. |
| `--auto-accept` | off | Poll offers, accept according to the configured probability, and drive toward pickup. |
| `--accept-probability` | `1.0` | Auto-accept probability, from 0 to 1; used with `--auto-accept`. |

The simulator requires `/dev/token` and therefore a `dev`-profile API. Its seed test verifies identical movement for identical seeds. The local profile's in-process simulation is separate and is controlled by `application-local.yml`.

## Tests and verification

Run all Maven checks from the repository root:

```powershell
.\mvnw.cmd verify
```

Testcontainers integration tests start their own Postgres/PostGIS, Redis, and Kafka containers; keep Docker running. They do not require the application Compose stack to be up. The full suite includes database, Kafka, Redis, dispatch concurrency, SSE, and local-profile tests.

Run focused, non-container unit tests:

```powershell
.\mvnw.cmd -pl ambutrack-api -am "-Dtest=TripStateMachineTest,AmbulanceStatusRulesTest,DispatchRankerTest,RuleBasedTriageClassifierTest,EmergencySeverityPolicyTest" -Dsurefire.failIfNoSpecifiedTests=false test
```

Run the processor integration test (Docker required):

```powershell
.\mvnw.cmd -pl ambutrack-processor -am -Dtest=LocationProcessorIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

Run the local-profile test (Docker required):

```powershell
.\mvnw.cmd -pl ambutrack-api -am -Dtest=LocalProfileIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

### Smoke tests

With the default local Compose stack healthy:

```powershell
python scripts/local-smoke-test.py
```

It registers a temporary caller, logs in as that caller and the seeded driver/dispatcher, creates an emergency, accepts the offer, advances the trip through completion, and checks that the dispatcher trip list contains the completed trip. Set `AMBUTRACK_URL` if the API is not at `http://localhost:8080`.

The alternate Compose/CLI-simulator SSE smoke test selects the `dev` profile itself:

```powershell
$env:API_URL = "http://localhost:8080"
python scripts/smoke-test.py
```

It starts Compose with `--profile sim`, creates a synthetic emergency, and waits for a live SSE location event. It stops the simulator in a `finally` block; it does not stop the rest of Compose.

### k6 load script

The script requires a `dev`-profile API, an ambulance ID, and a driver JWT. It posts one ping and one emergency per k6 iteration. Start or recreate Compose with the dev profile first (this does not seed local demo accounts):

```powershell
$env:SPRING_PROFILES_ACTIVE = "dev"
docker compose up --build -d
```

In PowerShell, create a dev dispatcher token, register a load-test ambulance, and issue its driver token:

```powershell
$dispatcher = Invoke-RestMethod -Method Post -Uri http://localhost:8080/dev/token -ContentType "application/json" -Body '{"role":"DISPATCHER"}'
$ambulance = Invoke-RestMethod -Method Put -Uri http://localhost:8080/v1/ambulances/LOAD-001 -Headers @{ Authorization = "Bearer $($dispatcher.accessToken)" } -ContentType "application/json" -Body '{"capability":"BLS"}'
$driver = Invoke-RestMethod -Method Post -Uri http://localhost:8080/dev/token -ContentType "application/json" -Body "{`"role`":`"DRIVER`",`"ambulanceId`":`"$($ambulance.ambulanceId)`"}"
$env:AMBULANCE_ID = $ambulance.ambulanceId
$env:DRIVER_TOKEN = $driver.accessToken
k6 run scripts/ping-and-emergency.js
```

The script defaults to `API_URL=http://localhost:8080`, `PINGS_PER_SECOND=10`, and `DURATION=30s`; set those variables before `k6 run` to change them. It has no performance thresholds and does not report a repository-verified capacity number.

### Triage evaluation

The offline rule-classifier evaluation needs no API key:

```powershell
.\mvnw.cmd -pl ambutrack-api -am -Dtest=TriageEvaluationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

It evaluates the synthetic labeled set (40–50 cases) and prints agreement; its assertion only requires at least one match. The real-provider evaluation requires a Groq API key and model and makes external API calls:

```powershell
$env:GROQ_API_KEY = "<your key>"
$env:GROQ_MODEL = "<provider model name>"
.\mvnw.cmd -pl ambutrack-api -am -Peval -Dtest=RealAiTriageEvaluationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

Optionally set `GROQ_CHAT_COMPLETIONS_URL` for the real-provider test. Do not put credentials in source control or documentation.

## Environment variables

Defaults differ between a direct IDE run and Compose. `.env` supplies Compose interpolation values; it does not automatically pass every variable into every container. The API container explicitly receives the database connection, Kafka/Redis endpoints, JWT/tracking secrets, triage provider, and Groq key/model. In particular, changing a variable in `.env` that Compose does not reference will not change the container's setting.

The Compose API container does not forward the `.env.example` tuning variables for triage timeout, offer expiry/retry intervals, ETA, or stale polling. It uses the defaults in the application configuration unless you supply those values directly to the process or add them to the Compose service environment.

| Variable | Default or requirement | Meaning / where used |
|---|---|---|
| `POSTGRES_DB` | `ambutrack` in Compose | Database created by the Postgres container. |
| `POSTGRES_USER` | `ambutrack` in Compose | Postgres user. |
| `POSTGRES_PASSWORD` | Required in `.env` | Postgres password used by Compose. |
| `POSTGRES_HOST_PORT` | `5432` | Host port mapped to Postgres. |
| `API_HOST_PORT` | `8080` | Host port mapped to the API. |
| `DATABASE_URL` | Direct run: `jdbc:postgresql://localhost:5432/ambutrack`; Compose API constructs an internal `postgres:5432` URL | JDBC URL for API and processor. |
| `DATABASE_USERNAME` | `ambutrack` | JDBC username; Compose derives it from `POSTGRES_USER`. |
| `DATABASE_PASSWORD` | Required for a direct IDE run; Compose derives it from `POSTGRES_PASSWORD` | JDBC password. |
| `KAFKA_BOOTSTRAP_SERVERS` | Direct run: `localhost:29092`; Compose containers: `kafka:9092` | Kafka bootstrap address. |
| `REDIS_HOST` | `localhost` direct; `redis` in Compose | Redis hostname. |
| `REDIS_PORT` | `6379` | Redis port. |
| `SPRING_PROFILES_ACTIVE` | Compose API: `local`; no profile is selected by Spring for a plain IDE run unless configured | `local` enables accounts, seed data, and in-process simulation; `dev` exposes `/dev/token`. |
| `AMBUTRACK_JWT_SECRET` | Required in `.env` | HS256 JWT key; at least 32 bytes. |
| `AMBUTRACK_TRACKING_TOKEN_SECRET` | Required in `.env` | HMAC tracking-token key; at least 32 bytes and distinct from the JWT key. |
| `AMBUTRACK_TRIAGE_PROVIDER` | Blank in Spring; `.env.example` says `rules`; Compose defaults to `rules` | `rules` or `groq`. To enable Groq, configure `groq` plus `GROQ_API_KEY` and `GROQ_MODEL`; without a key, the service uses rules. |
| `GROQ_API_KEY` | Empty | Optional provider credential. Forwarded by Compose. |
| `GROQ_MODEL` | Empty | Required model name for real Groq calls. Forwarded by Compose. |
| `GROQ_CHAT_COMPLETIONS_URL` | `https://api.groq.com/openai/v1/chat/completions` | Groq-compatible chat completions URL. Changing it in `.env` does not affect the Compose API container; set it in the direct API process environment to override the default. |
| `AMBUTRACK_TRIAGE_TIMEOUT_MS` | `1500` | Groq request timeout in milliseconds. The Compose API container uses the code default unless its environment is separately configured. |
| `AMBUTRACK_OFFER_TIMEOUT_SECONDS` | `20` | Pending offer lifetime. |
| `AMBUTRACK_OFFER_EXPIRY_POLL_MS` | `1000` | Offer-expiration scheduler delay. |
| `AMBUTRACK_DISPATCH_RETRY_POLL_MS` | `1000` | Retry scheduler delay for unassigned trips. |
| `AMBUTRACK_ETA_ROAD_FACTOR` | `1.3` | Multiplier in the straight-line ETA estimate. |
| `AMBUTRACK_ETA_AVERAGE_SPEED_KMH` | `40` | Average speed used in ETA calculation. |
| `AMBUTRACK_STALE_POLL_MS` | `5000` | Stale-ambulance scan interval. |
| `API_URL` | `http://localhost:8080` | Base URL for `scripts/smoke-test.py` and the k6 script. |
| `AMBUTRACK_URL` | `http://localhost:8080` | Base URL for `scripts/local-smoke-test.py`. |
| `AMBULANCE_ID` | Required by the k6 script | Ambulance UUID to ping. |
| `DRIVER_TOKEN` | Required by the k6 script | Driver bearer token for that ambulance. |
| `PINGS_PER_SECOND` | `10` | k6 constant-arrival-rate iteration rate; one ping is sent per iteration. |
| `DURATION` | `30s` | k6 scenario duration. |

## Metrics and logs

Open `http://localhost:8080/actuator/prometheus` for API metrics and `http://localhost:8081/actuator/prometheus` for processor metrics. Metrics registered in the code include:

- Ping ingestion and processing: `ping_accepted_total`, `ping_rejected_total` (tagged by reason), `pings_processed_total`, `ping_anomalous_total`, `ping_out_of_order_total`.
- Dispatch: `dispatch_latency`, `dispatch_offers_total`, `dispatch_escalations_total`, `dispatch_offers_per_trip`.
- Triage: `triage_latency`, `triage_fallback_total` (tagged by reason), `triage_escalations_total`.
- Tracking and Kafka: `sse_clients`, `kafka_consumer_lag_records`.

Micrometer/Prometheus may render timers and counters with Prometheus-specific suffixes. The API and processor configure structured Logstash-style console output. Trip event persistence logs set `tripId` in MDC and set `ambulanceId` when the event detail contains it; this context is not added to every application log. Follow container logs with:

```powershell
docker compose logs -f api processor
```

## Reset data

As `demo-dispatcher`, use the UI's **Reset demo** button or call `POST /v1/demo/reset`. This endpoint is available only in the `local` profile and requires a dispatcher JWT. It deletes trip/event/offer/triage/location/audit rows, resets ambulance status and latest-position Redis keys, and reseeds the fleet; it preserves app users.

For a complete destructive reset, including all persisted Postgres data, stop Compose and remove its named volume:

```powershell
docker compose down -v
```

This deletes the local database volume. The next `docker compose up --build -d` recreates and migrates an empty database.

## Troubleshooting

| Symptom | Check / action |
|---|---|
| Docker or Testcontainers cannot start | Start Docker Desktop and wait for the daemon. Run `docker info` and `docker compose ps`. Testcontainers integration tests launch their own containers. |
| Host port already in use | Change `API_HOST_PORT` or `POSTGRES_HOST_PORT` in `.env`, then recreate Compose with `docker compose up --build -d`. Update the browser URL or smoke-test `API_URL`/`AMBUTRACK_URL` accordingly. Kafka and Redis host mappings are fixed at 29092 and 6379 in the current Compose file. |
| Testcontainers reports an incompatible Kafka image | The tests use `apache/kafka:3.8.0`. Use the repository's current test source and a working Docker daemon; do not substitute another broker image without changing and validating the test configuration. |
| Kafka is unavailable | Check `docker compose ps kafka` and `docker compose logs kafka`. Ping ingestion waits up to two seconds for Kafka acknowledgement and returns `503` when publication fails. |
| Redis is unavailable | Check `docker compose ps redis` and `docker compose logs redis`. Dispatch depends on Redis GEO/latest-position lookups and has no database-scan fallback. |
| `POST /dev/token` returns 404 | `/dev/token` is registered only under `SPRING_PROFILES_ACTIVE=dev`. The local UI should use `/v1/auth/login` or `/v1/auth/register`; local mode intentionally does not expose the dev-token route. |
| API fails at startup with a secret error | Set `AMBUTRACK_JWT_SECRET` and `AMBUTRACK_TRACKING_TOKEN_SECRET` to distinct values, each at least 32 bytes. |
| Login is unauthorized | Check the selected role, username, and password. Seeded local accounts use `demo123`; usernames are normalized to lowercase, but passwords are case-sensitive. |
| SSE returns 404 | Check the trip ID, exact tracking token, and six-hour expiry. Wrong, expired, and unknown tracking tokens use the same not-found response. |
| Map is blank | The UI loads Leaflet and map tiles from public CDNs; check browser internet access and the browser console. |

## Scenario checklist (S1–S14)

Run commands from the repository root. Maven selectors below run only the named test(s); `-am` builds required upstream modules, and `-Dsurefire.failIfNoSpecifiedTests=false` allows those upstream modules to have no matching test.

| Scenario | Verification command | Expected result and scope |
|---|---|---|
| S1 — nearby fleet ranking | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=DispatchServiceIntegrationTest#offersTheExpectedFixedFleetCandidateAndDeclineMovesToNext" -Dsurefire.failIfNoSpecifiedTests=false test` | The fixed fixture offers the expected BLS ambulance first; after decline, the next candidate receives the offer. |
| S2 — driver ignores offers | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=DispatchServiceIntegrationTest#expiresFiveOffersThenEscalatesUsingTheInjectedClock" -Dsurefire.failIfNoSpecifiedTests=false test` | Advancing the injected clock by five 20-second offer periods expires five offers and sets the trip to `ESCALATED`. |
| S3 — competing emergencies | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=DispatchServiceIntegrationTest#simultaneousEmergenciesNeverClaimTheSameAmbulanceAcrossOneHundredRaces" -Dsurefire.failIfNoSpecifiedTests=false test` | Across 100 two-trip races, exactly one offer claims the shared ambulance in each iteration. |
| S4 — stale ambulance | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=DispatchServiceIntegrationTest#staleAmbulanceIsRemovedFromTheCandidateSet" -Dsurefire.failIfNoSpecifiedTests=false test` | After the fixture clock advances 31 seconds, stale detection marks the ambulance stale/removes its GEO candidate and dispatch returns no offer. |
| S5 — GPS jump | `.\mvnw.cmd -pl ambutrack-processor -am "-Dtest=LocationProcessorIntegrationTest#gpsJumpIsPersistedAsAnomalousAndDoesNotMoveRedisLatest" -Dsurefire.failIfNoSpecifiedTests=false test` | The jump is stored with `anomalous=true`; Redis latest latitude remains at the previous valid ping. |
| S6 — out-of-order ping | `.\mvnw.cmd -pl ambutrack-processor -am "-Dtest=LocationProcessorIntegrationTest#olderPingIsStoredButNeverOverwritesRedisLatest" -Dsurefire.failIfNoSpecifiedTests=false test` | The older point is recorded in history, but Redis latest remains the newer location. |
| S7 — Kafka down | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=KafkaPingIngestionIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false test` | Valid items are accepted and invalid batch items are rejected individually; stopping Kafka makes ingestion return `503`. |
| S8 — history writer interruption/redelivery | `.\mvnw.cmd -pl ambutrack-processor -am "-Dtest=LocationProcessorIntegrationTest#recoveryAfterDatabaseWriteBeforeOffsetCommitReplaysBatchWithoutDuplicates" -Dsurefire.failIfNoSpecifiedTests=false test` | Replayed rows after a write-before-ack interruption do not duplicate history because of the `(ambulance_id, ts)` key and `ON CONFLICT DO NOTHING`. This is a controlled recovery test, not a process-kill test. |
| S9 — SSE reconnect | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=SseTrackingIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false test` | Reopening the stream starts with current trip status; the Kafka SSE consumer emits a live location event. Browser-level network interruption is not exercised by this test. |
| S10 — token roles and ambulance binding | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=SecurityIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false test` | Missing auth returns `401`; wrong role and another ambulance's driver token return `403`; the owning driver's token is accepted. The class does not test JWT expiry. |
| S11 — idempotent intake | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=EmergencyIntakeIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false test` | Same key/body replays one trip while its token is valid; expired retries return `410`; different bodies return `422`; parallel requests create one trip; invalid tokens share the not-found result. |
| S12 — AI failure and rules fallback | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=GroqTriageClassifierTest,ResilientTriageServiceTest,TriageEvaluationTest" -Dsurefire.failIfNoSpecifiedTests=false test` | WireMock covers valid/invalid provider replies, timeout, provider error, and open circuit; the rules evaluation prints its synthetic-set agreement. These tests do not establish clinical accuracy or an AI performance SLA. |
| S13 — recorded track | `.\mvnw.cmd -pl ambutrack-api -am "-Dtest=DispatchServiceIntegrationTest#trackReturnsRecordedPingsInTimestampOrderForReplay" -Dsurefire.failIfNoSpecifiedTests=false test` | The track API returns the fixture's recorded points in timestamp order. It does not assert pixel-level equivalence between a live map and the UI replay animation. |
| S14 — load | Set `API_URL`, `AMBULANCE_ID`, and `DRIVER_TOKEN` as in the k6 section, then run `k6 run scripts/ping-and-emergency.js`. | k6 issues ping and emergency requests and reports its run statistics/checks. The script defines no pass/fail throughput or latency target; record your own hardware and measured values. |

Other useful focused tests include `TripStateMachineTest`, `AmbulanceStatusRulesTest`, `DispatchRankerTest`, `LocalProfileIntegrationTest`, and `AmbulanceMovementSimulatorTest`.
