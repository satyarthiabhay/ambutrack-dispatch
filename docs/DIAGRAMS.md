# AmbuTrack Diagrams

These diagrams describe the current implementation, not a proposed production architecture. Deployment ports and database fields are taken from `docker-compose.yml` and Flyway migrations V1–V3.

## 1. System architecture

```mermaid
flowchart LR
    Caller[Caller browser] -->|HTTP / SSE| API[Spring Boot API]
    Dispatcher[Dispatcher browser] -->|HTTP| API
    Driver[Driver browser / simulator] -->|HTTP pings| API
    API -->|transactions, queries| PG[(PostgreSQL + PostGIS)]
    API -->|latest location, GEO lookup| Redis[(Redis)]
    API -->|keyed location events| Kafka[(Kafka)]
    API -->|optional HTTP chat completion| Groq[Groq-compatible provider]
    Kafka --> LU[location-updater]
    Kafka --> HW[history-writer]
    Kafka --> SSE[sse-broadcaster in API]
    LU --> Redis
    HW --> PG
    SSE -->|location events| Caller
    API -->|static /app and /demo| Browser[Browser]
    Simulator[fleet-simulator CLI or local in-process simulation] --> API
```

Postgres stores authoritative trip, offer, ambulance, event, triage, audit, and location-history state. Redis holds latest-location and GEO data used as a fast lookup hint. Kafka fans location events out to three independent consumer groups. The optional model provider is used only for triage; browser maps additionally load Leaflet and OpenStreetMap tiles from external CDNs.

## 2. Compose deployment and ports

```mermaid
flowchart TB
    Browser[Browser] -->|127.0.0.1:API_HOST_PORT (default 8080)| API[api :8080]
    Browser -->|Leaflet 1.9.4 and map tiles| CDN[External CDNs]
    API -->|postgres:5432| DB[(postgres :5432)]
    API -->|kafka:9092| K[Kafka :9092]
    API -->|redis:6379| R[(Redis :6379)]
    Processor[processor :8080] -->|postgres:5432| DB
    Processor -->|kafka:9092| K
    Processor -->|redis:6379| R
    Simulator[simulator, Compose profile sim] -->|api:8080| API
    Host[Host] -->|127.0.0.1:POSTGRES_HOST_PORT (default 5432)| DB
    Host -->|127.0.0.1:29092| K
    Host -->|127.0.0.1:6379| R
    Host -->|127.0.0.1:8081| Processor
```

Compose publishes API port 8080, Postgres 5432, Kafka's external listener 29092, Redis 6379, and processor actuator port 8081 on loopback. `API_HOST_PORT` and `POSTGRES_HOST_PORT` can change the first two host mappings. The simulator service is not assigned a host port and is disabled unless profile `sim` is enabled. Compose services use internal addresses such as `kafka:9092` and `postgres:5432`.

## 3. Use cases

```mermaid
flowchart LR
    Caller((Caller)) --> AuthC[Register or log in in local profile]
    Caller --> Intake[Submit emergency with idempotency key]
    Caller --> Track[Follow trip with tracking token over SSE]
    Dispatcher((Dispatcher)) --> Register[Register or update ambulance]
    Dispatcher --> Fleet[View fleet and active trips]
    Dispatcher --> Timeline[Inspect timeline and recorded track]
    Dispatcher --> Cancel[Cancel trip with reason]
    Dispatcher --> Reset[Reset local demo]
    Driver((Driver)) --> AuthD[Log in or receive dev token]
    Driver --> Offer[Poll, accept, or decline own offer]
    Driver --> Status[Advance assigned trip status]
    Driver --> Ping[Send location pings]
    Operator((Operator)) --> Health[Read health and Prometheus endpoints]
    Operator --> Logs[Inspect structured container logs]
```

The local UI provides the caller, dispatcher, and driver flows, while the API also supports direct HTTP clients and the standalone simulator. The dev-token endpoint is profile-gated; local account registration and login are likewise available only under the local profile.

## 4. Domain and service class relationships

```mermaid
classDiagram
    class TripStateMachine {
      +transition(from, to) TripTransition
    }
    class TripStatus
    class AmbulanceStatusRules {
      +transition(from, to) AmbulanceStatus
    }
    class AmbulanceStatus
    class TriageClassifier {
      <<interface>>
      +classify(input) TriageResult
    }
    class RuleBasedTriageClassifier
    class ResilientTriageService
    class DispatchRanker {
      +rank(pickup, severity, capability, candidates)
      +etaSeconds(...)
    }
    class EmergencyIntakeService {
      +create(idempotencyKey, request)
      +requireValidTrackingToken(tripId, token)
    }
    class DispatchService {
      +dispatchNext(tripId)
      +acceptOffer(offerId, ambulanceId)
      +declineOffer(offerId, ambulanceId)
      +expirePendingOffers()
      +cancelTrip(tripId, reason, actor)
    }
    class TripTrackingService {
      +fleet(box)
      +trips(status)
      +timeline(tripId)
      +track(tripId)
      +changeStatus(tripId, ambulanceId, target)
    }
    class TripEventWriter
    class SseBroadcaster
    class KafkaPingPublisher
    class LocationUpdaterListener
    class RedisLocationUpdater
    class LocationHistoryWriterListener
    class LocationHistoryWriter

    TriageClassifier <|.. RuleBasedTriageClassifier
    TriageClassifier <|.. ResilientTriageService
    ResilientTriageService --> RuleBasedTriageClassifier : fallback
    EmergencyIntakeService --> TriageClassifier
    EmergencyIntakeService --> DispatchService
    EmergencyIntakeService --> TripEventWriter
    DispatchService --> DispatchRanker
    DispatchService --> TripStateMachine
    DispatchService --> TripEventWriter
    TripTrackingService --> TripStateMachine
    TripTrackingService --> TripEventWriter
    SseBroadcaster --> EmergencyIntakeService : validates token
    SseBroadcaster ..> TripEventWriter : TripEventPublished events
    KafkaPingPublisher --> LocationUpdaterListener : Kafka topic
    LocationUpdaterListener --> RedisLocationUpdater
    LocationHistoryWriterListener --> LocationHistoryWriter
```

Domain types implement the trip/ambulance transition rules, severity/capability values, triage interface, and deterministic ranking. Spring-facing services connect those rules to JDBC, Redis, Kafka, scheduling, security, and SSE. The processor's Redis updater and history writer are independent consumers of the same keyed Kafka topic.

## 5. Entity relationship diagram

```mermaid
erDiagram
    AMBULANCE {
      uuid id PK
      text call_sign UK
      text capability
      text status
      timestamptz last_ping_at
      bigint version
      timestamptz registered_at
    }
    TRIP {
      uuid id PK
      text status
      text severity
      text triage_source
      geography_point pickup
      int patient_count
      text required_capability
      text notes
      uuid ambulance_id FK
      bytea tracking_token_hash
      timestamptz token_expires_at
      text idem_key UK
      text request_hash
      timestamptz created_at
      timestamptz updated_at
    }
    OFFER {
      uuid id PK
      uuid trip_id FK
      uuid ambulance_id FK
      text status
      timestamptz offered_at
      timestamptz expires_at
    }
    TRIP_EVENT {
      bigserial id PK
      uuid trip_id FK
      text type
      jsonb detail
      timestamptz created_at
    }
    TRIP_TRIAGE {
      bigserial id PK
      uuid trip_id FK
      text source
      text model
      text severity
      numeric confidence
      text reason
      int latency_ms
      text fallback_reason
      timestamptz created_at
    }
    AMBULANCE_LOCATION {
      uuid ambulance_id PK, FK
      timestamptz ts PK
      geography_point location
      double speed_kmh
      double heading
      boolean anomalous
    }
    AUDIT_LOG {
      bigserial id PK
      text actor
      text action
      text resource
      jsonb detail
      timestamptz created_at
    }
    APP_USER {
      uuid id PK
      text username
      text password_hash
      text role
      uuid ambulance_id FK
      timestamptz created_at
    }
    AMBULANCE ||--o{ TRIP : assigned_to
    TRIP ||--o{ OFFER : receives
    AMBULANCE ||--o{ OFFER : considered_for
    TRIP ||--o{ TRIP_EVENT : records
    TRIP ||--o{ TRIP_TRIAGE : records
    AMBULANCE ||--o{ AMBULANCE_LOCATION : reports
    AMBULANCE o|--o| APP_USER : driver_account
```

V1 creates the core seven tables, V2 adds `ambulance.registered_at`, and V3 adds `app_user` with role/driver-ambulance checks and unique lower-case username and ambulance-account indexes. `AUDIT_LOG` has no foreign key to a trip; its `resource` is text. `AMBULANCE_LOCATION` uses the composite key `(ambulance_id, ts)`, and PostGIS stores pickup/location points as geography.

## 6. Trip state machine

```mermaid
stateDiagram-v2
    [*] --> DISPATCHING
    REQUESTED --> DISPATCHING
    REQUESTED --> CANCELLED
    DISPATCHING --> ASSIGNED
    DISPATCHING --> ESCALATED
    DISPATCHING --> CANCELLED
    ASSIGNED --> EN_ROUTE_TO_PATIENT
    ASSIGNED --> CANCELLED
    EN_ROUTE_TO_PATIENT --> ON_SCENE
    EN_ROUTE_TO_PATIENT --> CANCELLED
    ON_SCENE --> TRANSPORTING
    ON_SCENE --> CANCELLED
    TRANSPORTING --> AT_HOSPITAL
    TRANSPORTING --> CANCELLED
    AT_HOSPITAL --> COMPLETED
    AT_HOSPITAL --> CANCELLED
    ESCALATED --> CANCELLED
    COMPLETED --> [*]
    CANCELLED --> [*]
```

These are the legal transitions in `TripStateMachine`. Current emergency intake persists a new trip directly as `DISPATCHING` and records `REQUESTED -> DISPATCHING` as its initial event; it does not first persist a `REQUESTED` row. `ESCALATED` is not terminal in the domain model because it can still be cancelled; `COMPLETED` and `CANCELLED` cannot transition further. Illegal driver transitions are recorded in `audit_log` before the API maps them to HTTP 409.

## 7. Ambulance status transitions

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE
    AVAILABLE --> OFFERED
    AVAILABLE --> STALE
    AVAILABLE --> OFFLINE
    OFFERED --> AVAILABLE
    OFFERED --> ASSIGNED
    OFFERED --> STALE
    OFFERED --> OFFLINE
    ASSIGNED --> AVAILABLE
    ASSIGNED --> STALE
    ASSIGNED --> OFFLINE
    STALE --> AVAILABLE
    STALE --> OFFLINE
    OFFLINE --> AVAILABLE
```

The domain rules allow only the shown status transitions. Normal offer acceptance changes `OFFERED` to `ASSIGNED`; decline/expiry releases it to `AVAILABLE`; stale detection removes it from Redis GEO; a later valid ping can restore a stale ambulance to `AVAILABLE`. `OFFLINE` in the local demo is implemented by suppressing simulation pings and removing its GEO member.

## 8. Emergency intake and triage fallback

```mermaid
sequenceDiagram
    actor Caller
    participant API as EmergencyController / IntakeService
    participant Triage as ResilientTriageService
    participant Groq as Groq-compatible endpoint
    participant Rules as RuleBasedTriageClassifier
    participant DB as PostgreSQL
    participant Dispatch as DispatchService

    Caller->>API: POST /v1/emergencies + Idempotency-Key
    API->>API: Validate request and hash canonical body
    API->>DB: Find existing idempotency key
    alt Existing key, same body hash
        API->>API: Recreate deterministic token and replay response
        API-->>Caller: 200 OK, same trip/token
    else Existing key, different body hash
        API-->>Caller: 422 Unprocessable Entity
    else New key
        API->>Triage: classify(notes, patientCount)
        alt Rules configured or no API key
            Triage->>Rules: classify
            Rules-->>Triage: RULES severity/result
        else Provider enabled
            Triage->>Groq: JSON-only chat completion
            alt Success and strict JSON valid
                Groq-->>Triage: AI severity/result
            else Timeout, provider error, invalid response, or circuit open
                Triage->>Rules: fallback classify
                Rules-->>Triage: RULES severity/result
            end
        end
        API->>API: Never lower caller-provided severity
        API->>DB: Insert trip, token hash, triage row, initial event
        API->>Dispatch: dispatchNext(tripId)
        API-->>Caller: 201 Created, trip ID and tracking token
    end
```

The same-key/same-body replay is `200` while the tracking token remains valid; replay after the six-hour token expiry returns `410 Gone`. New intake returns `201`; a body mismatch is `422`. Triage happens before the trip insert, and the trip, triage row, initial event, and dispatch call are in the intake service's transactional flow. The tracking token is a 32-byte HMAC-SHA256 value derived from the trip UUID and secret, then returned Base64URL-encoded while only its SHA-256 hash is stored.

## 9. Dispatch, offer timeout, and escalation

```mermaid
sequenceDiagram
    participant Intake as Intake / retry scheduler
    participant Dispatch as DispatchService
    participant Redis as Redis GEO + latest hash
    participant DB as PostgreSQL
    participant Driver
    participant Clock as Injected Clock

    Intake->>Dispatch: dispatchNext(tripId)
    Dispatch->>DB: Lock trip row; confirm DISPATCHING/no pending offer
    Dispatch->>Redis: Search 10 km; expand to 25 km if none
    Redis-->>Dispatch: Candidate IDs
    Dispatch->>DB: Recheck AVAILABLE and capability
    Dispatch->>Redis: Read latest position and timestamp
    Dispatch->>Dispatch: Rank by ETA (including applicable ALS penalty)
    loop Ranked candidates not previously offered
        Dispatch->>DB: Conditional claim WHERE status = AVAILABLE
        alt One row claimed
            Dispatch->>Clock: Read time; calculate expiry (default 20 s)
            Dispatch->>DB: Insert PENDING offer and ETA/OFFER_CREATED events
            Dispatch-->>Driver: Offer appears in /v1/offers/mine
        else Claim lost
            Dispatch->>Dispatch: Try next candidate
        end
    end
    alt Driver accepts before expiry
        Driver->>Dispatch: POST accept
        Dispatch->>DB: Mark offer ACCEPTED, ambulance ASSIGNED, trip ASSIGNED
    else Driver declines or expiry scheduler reaches expiresAt
        Dispatch->>DB: Mark DECLINED/EXPIRED; release OFFERED ambulance
        Dispatch->>DB: Count non-accepted offers
        alt Count is at least five
            Dispatch->>DB: Set trip ESCALATED and write event
        else Fewer than five
            Dispatch->>Dispatch: Dispatch next candidate
        end
    end
```

Candidate search uses Redis GEO, but Postgres rechecks current status and owns the conditional claim. The expiry scheduler polls every second by default and selects due offers with `FOR UPDATE SKIP LOCKED`; a separate retry scheduler revisits up to 100 eligible trips per pass. Escalation counts declined and expired offers, not an absence of candidates.

## 10. Atomic claim race

```mermaid
sequenceDiagram
    participant T1 as Trip A dispatch transaction
    participant T2 as Trip B dispatch transaction
    participant DB as PostgreSQL ambulance row

    T1->>DB: UPDATE ... SET status=OFFERED WHERE id=X AND status=AVAILABLE
    T2->>DB: UPDATE ... SET status=OFFERED WHERE id=X AND status=AVAILABLE
    DB-->>T1: One row updated (winner)
    DB-->>T2: Zero rows updated after lock/condition recheck
    T1->>DB: Insert one offer and events; commit
    T2->>T2: Skip candidate; no offer for ambulance X
```

The guard is the database predicate, not an in-process mutex or a Redis lock. The integration test races two trips for the same ambulance over 100 iterations and asserts one winner and one offer in every iteration.

## 11. Ping ingestion, Kafka consumers, Redis, history, and SSE

```mermaid
sequenceDiagram
    actor Driver
    participant API as AmbulancePingController
    participant Kafka as ambulance.locations
    participant Updater as location-updater
    participant Redis as Redis latest + GEO
    participant History as history-writer
    participant DB as Postgres history
    participant Broadcaster as sse-broadcaster
    participant Caller

    Driver->>API: POST /v1/ambulances/{id}/pings (up to 50)
    loop Each item
        API->>API: Validate item independently
        alt Valid
            API->>Kafka: Publish keyed by ambulance UUID; wait for ack
        else Invalid
            API->>API: Add rejected[index, reason]
        end
    end
    API-->>Driver: 202 accepted count + rejected list
    par Latest position
        Kafka-->>Updater: LocationPing
        Updater->>Redis: Update hash and GEO only if timestamp newer and implied speed <= 250 km/h
    and History
        Kafka-->>History: Batch, up to 500 records per poll
        History->>DB: Batch insert; ON CONFLICT DO NOTHING
        History->>DB: Update last_ping_at and recover STALE -> AVAILABLE
        History-->>Kafka: Manual acknowledgement after DB persistence
    and Live tracking
        Kafka-->>Broadcaster: LocationPing
        Broadcaster->>DB: Find non-terminal trips assigned to ambulance
        Broadcaster-->>Caller: SSE location event for active subscribers
    end
```

The API waits for Kafka acknowledgement before returning its HTTP response; valid batch elements are published individually. The updater does not replace Redis latest with out-of-order or anomalous coordinates. The history consumer acknowledges a batch only after persistence. Processor failures use retries and then the `ambulance.locations.dlt` dead-letter topic. The SSE consumer receives the same raw Kafka event independently and does not apply the updater/history anomaly or ordering filters; a caller's live map may see a GPS jump that the Redis-backed fleet view rejects. SSE fan-out is in-memory within the API process.

## 12. SSE reconnect

```mermaid
sequenceDiagram
    actor Browser
    participant API as SseBroadcaster
    participant DB as PostgreSQL
    participant Redis
    participant Kafka as sse-broadcaster consumer

    Browser->>API: GET /v1/trips/{id}/stream?token=...
    API->>DB: Validate trip and tracking-token hash/expiry; load current status/call sign
    API->>Redis: Read latest location if an ambulance is assigned
    API-->>Browser: Initial status and available latest location
    Kafka-->>API: Subsequent location/status/ETA source events
    API-->>Browser: Named SSE events and 15 s keep-alive comments
    Note over Browser,API: Connection drops; browser EventSource reconnects
    Browser->>API: Reopen same trip stream with token
    API->>DB: Read current status again
    API->>Redis: Read latest location again if available
    API-->>Browser: Current state is rendered again
```

On each new connection the server re-reads current state, so the browser can restore its current display after reconnection. There are no SSE event IDs or durable event replay in this implementation; intermediate events that occurred while disconnected are not guaranteed to be replayed. Keep-alive comments are sent every 15 seconds.

## 13. Stale detection and recovery

```mermaid
sequenceDiagram
    participant Scheduler as API stale scheduler
    participant DB as PostgreSQL
    participant Redis
    participant Driver
    participant Kafka
    participant Processor as history-writer

    loop Default poll every 5 s
        Scheduler->>DB: Find non-STALE/non-OFFLINE ambulances older than 30 s
        DB-->>Scheduler: Updated rows, using FOR UPDATE SKIP LOCKED
        Scheduler->>Redis: Remove each stale ambulance from amb:geo
    end
    Driver->>Kafka: Valid ping after recovery
    Kafka-->>Processor: LocationPing
    Processor->>DB: Advance last_ping_at; conditionally set STALE -> AVAILABLE
    Kafka-->>Redis: location-updater writes latest position and GEO member
```

The age check uses `last_ping_at`, or `registered_at` if there has never been a ping. `OFFLINE` ambulances are excluded from stale marking. The location processor's independently consumed valid ping refreshes the database timestamp/status and the Redis updater re-adds the location to GEO.

## 14. Kafka topics and consumer groups

```mermaid
flowchart LR
    API[API ping publisher] -->|ambulance.locations, key=ambulance UUID| Topic[(ambulance.locations<br/>6 partitions)]
    Topic -->|group location-updater| LU[Redis latest + GEO]
    Topic -->|group history-writer| HW[Postgres batch history]
    Topic -->|group sse-broadcaster| SSE[API in-memory SSE subscribers]
    LU -. failure after retries .-> DLT[(ambulance.locations.dlt<br/>6 partitions)]
    HW -. failure after retries .-> DLT
```

The topic and DLT are configured with six partitions and one replica. The API publisher uses acknowledgements-all and a key per ambulance; consumers have independent offsets. The processor error handler retries with a fixed 500 ms backoff twice after the original attempt, then routes failed records to the DLT. The SSE consumer group runs in the API and has no cross-instance subscriber synchronization.
