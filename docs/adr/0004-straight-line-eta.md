# ADR 0004: Start with a straight-line ETA

## Status
Accepted

## Decision
Estimate seconds as `haversine_km * road_factor / average_speed_kmh * 3600`. Defaults are a 1.3 road factor and 40 km/h average speed; both are configurable.

## Consequences
The estimate is deterministic and easy to test, but is not a traffic-aware route. OSRM or another routing provider is a future phase and must be introduced with a measured comparison.
