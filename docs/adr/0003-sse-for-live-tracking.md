# ADR 0003: Use SSE for caller tracking

## Status
Accepted

## Decision
Expose a one-way Server-Sent Events stream. The stream starts with current trip state and then emits location, status, and ETA updates, with a 15-second keep-alive.

## Consequences
Browsers and simple HTTP clients can reconnect without a bidirectional protocol. WebSockets and multi-instance fan-out are unnecessary for this MVP and remain out of scope.
