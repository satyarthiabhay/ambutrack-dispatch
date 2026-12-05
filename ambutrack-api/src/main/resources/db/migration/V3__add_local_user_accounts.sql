CREATE TABLE app_user (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    username text NOT NULL,
    password_hash text NOT NULL,
    role text NOT NULL CHECK (role IN ('CALLER', 'DISPATCHER', 'DRIVER')),
    ambulance_id uuid REFERENCES ambulance(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_app_user_driver_ambulance CHECK (
        (role = 'DRIVER' AND ambulance_id IS NOT NULL)
        OR (role <> 'DRIVER' AND ambulance_id IS NULL)
    )
);

CREATE UNIQUE INDEX ux_app_user_username_lower ON app_user (lower(username));
CREATE UNIQUE INDEX ux_app_user_ambulance ON app_user (ambulance_id)
    WHERE ambulance_id IS NOT NULL;
