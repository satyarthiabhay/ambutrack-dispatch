# ADR 0005: Claim ambulances atomically

## Status
Accepted

## Decision
An offer is created only after `UPDATE ambulance ... WHERE status='AVAILABLE'` affects one row. Offer-expiry workers select rows using `FOR UPDATE SKIP LOCKED`.

## Consequences
Concurrent dispatchers can race safely without relying on process-local locks. A claim and its offer/event are committed in the same database transaction. A 100-round competing-trip integration test protects the invariant.
