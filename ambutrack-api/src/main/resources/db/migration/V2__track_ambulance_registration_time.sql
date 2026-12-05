ALTER TABLE ambulance
    ADD COLUMN registered_at timestamptz NOT NULL DEFAULT now();
