CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE ambulance (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    call_sign text NOT NULL UNIQUE,
    capability text NOT NULL,
    status text NOT NULL,
    last_ping_at timestamptz,
    version bigint NOT NULL DEFAULT 0
);

CREATE TABLE trip (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    status text NOT NULL,
    severity text NOT NULL,
    triage_source text NOT NULL,
    pickup geography(Point, 4326) NOT NULL,
    patient_count int NOT NULL,
    required_capability text NOT NULL,
    notes text,
    ambulance_id uuid REFERENCES ambulance(id),
    tracking_token_hash bytea NOT NULL,
    token_expires_at timestamptz NOT NULL,
    idem_key text NOT NULL UNIQUE,
    request_hash text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE offer (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    trip_id uuid NOT NULL REFERENCES trip(id),
    ambulance_id uuid NOT NULL REFERENCES ambulance(id),
    status text NOT NULL,
    offered_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL
);

CREATE TABLE trip_event (
    id bigserial PRIMARY KEY,
    trip_id uuid NOT NULL REFERENCES trip(id),
    type text NOT NULL,
    detail jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE trip_triage (
    id bigserial PRIMARY KEY,
    trip_id uuid NOT NULL REFERENCES trip(id),
    source text NOT NULL,
    model text,
    severity text NOT NULL,
    confidence numeric,
    reason text,
    latency_ms int NOT NULL,
    fallback_reason text,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ambulance_location (
    ambulance_id uuid NOT NULL REFERENCES ambulance(id),
    ts timestamptz NOT NULL,
    location geography(Point, 4326) NOT NULL,
    speed_kmh double precision NOT NULL,
    heading double precision NOT NULL,
    anomalous boolean NOT NULL DEFAULT false,
    PRIMARY KEY (ambulance_id, ts)
);

CREATE TABLE audit_log (
    id bigserial PRIMARY KEY,
    actor text NOT NULL,
    action text NOT NULL,
    resource text NOT NULL,
    detail jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_offer_status_expires_at ON offer (status, expires_at);
CREATE INDEX idx_trip_status ON trip (status);
CREATE INDEX idx_ambulance_status ON ambulance (status);
