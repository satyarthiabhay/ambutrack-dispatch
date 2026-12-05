# ADR 0001: Kafka and Redis have different jobs

## Status
Accepted

## Decision
Kafka carries durable, keyed location events to independent consumer groups. Redis holds the latest location and a GEO index for low-latency candidate lookups.

## Consequences
The API acknowledges a ping only after Kafka confirms it. Consumers can independently update live positions, persist history, and broadcast SSE events. Redis is rebuildable and is not the event log.
