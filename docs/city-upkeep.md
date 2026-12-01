# City upkeep: design note (not implemented)

City upkeep, a recurring charge on city treasuries, is out of scope for this update. This note lists what Economy would need from Regnum Nations to implement it safely. Nothing here exists yet.

## What Economy can already do

- Hold city and kingdom treasuries (`treasury:city:<uuid>`, `treasury:kingdom:<uuid>`) in the journaled market data.
- Destroy copper atomically and record it in the ledger (`burn`), as the listing fee does.
- Run work on the server thread with exactly-once journal semantics.

## What is missing from the Nations API v1

1. **The size to charge for.** For example a stable count of claimed chunks, citizens or buildings per city. `NationsApi.claims(city)` exists, but there is no agreed rule for which number upkeep is based on.
2. **A policy owner.** Who sets the rate (server operator, kingdom, per city), and whether it is a Nations or an Economy setting.
3. **Consequences of non-payment.** Economy can refuse to take more than a treasury holds. What happens next (claims decay, the city goes inactive, debt accumulates) is political and belongs to Nations. That needs an API call or event, for example `NationsApi.markUnpaid(city)` or an upkeep-result callback.
4. **A billing clock that survives restarts.** Upkeep should be charged once per period even if the server was down. Economy can store `last_charged` per city in market data (with a data version bump), but Nations must agree on the period and on what happens after downtime.
5. **Change events.** Dissolved or merged cities must stop being charged, with a defined result for any remaining balance. `NationsEvents.CHANGED` exists but does not say what changed.

## Suggested shape

- Nations: `UpkeepPolicy upkeepFor(EntityRef city)` returning an amount per period, or none, and a hook to report the result (paid, partial, unpaid).
- Economy: once per period per city, in one journaled transaction, `min(amount, treasury)` moves to `burn` with ledger type `city_upkeep`, `last_charged` advances, and the result goes back to Nations.

This needs a reviewed change in `regnum-nations`, which this update is not allowed to make.
