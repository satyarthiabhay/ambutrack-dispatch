# Contributing

Thank you for considering a contribution to AmbuTrack. This project is an educational simulation; changes must not present it as a real medical-dispatch service or imply clinical validation.

## Development setup

1. Install Java 21 and Docker Engine with Docker Compose v2.
2. Copy `.env.example` to `.env` and set a database password plus distinct JWT and tracking-token secrets (at least 32 bytes each).
3. Start the local stack with `docker compose up --build -d`.
4. Run the test suite with `.\mvnw.cmd verify` on Windows or `./mvnw verify` on Linux/macOS.

Testcontainers integration tests require a working Docker daemon. Python 3 is needed only for the smoke-test scripts; k6 is needed only for the optional load script.

## Pull requests

- Keep changes focused and preserve existing API and data contracts unless the change explicitly updates them.
- Add or update tests for behavior changes and run the narrowest relevant tests plus the full verification suite when practical.
- Update README or `docs/` when behavior, configuration, or operational requirements change.
- Never commit `.env`, credentials, provider keys, real patient data, or measured performance claims that are not reproducible.
- Include a concise description, validation commands/results, and any remaining limitations in the pull request.
