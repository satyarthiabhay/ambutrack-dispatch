# ADR 0002: Postgres is authoritative

## Status
Accepted

## Decision
Trips, offers, ambulance assignments, audit events, and location history are authoritative in Postgres/PostGIS. Redis GEO results only suggest candidates; a Postgres conditional update must claim an ambulance before an offer is created.

## Consequences
Redis inconsistency cannot authorize a duplicate assignment. Redis failure currently blocks dispatch, rather than falling back to an unbounded database scan; recovery behavior is explicit and can be extended later.
