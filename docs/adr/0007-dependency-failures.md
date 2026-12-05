# ADR 0007: Fail honestly when a dependency is unavailable

## Status
Accepted

## Decision
Kafka publish failures return `503`; Redis lookup failures do not produce a success-shaped dispatch result. The application does not silently substitute an unverified candidate source.

## Consequences
Callers and operators see that a request could not be completed. Redis-down dispatch fallback is deferred; Kafka durability and Postgres ownership remain explicit rather than obscured by in-memory buffering.
