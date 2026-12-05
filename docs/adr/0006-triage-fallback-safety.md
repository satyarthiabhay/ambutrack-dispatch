# ADR 0006: Keep triage available and never downgrade severity

## Status
Accepted

## Decision
Use the rules classifier when no provider is configured or AI fails. For a supplied caller severity, the final severity is the maximum of caller and classifier severity.

## Consequences
Dispatch intake does not depend on AI availability, and an AI response cannot lower a caller's declared severity. Provider failures and fallbacks are recorded in triage data and metrics.
