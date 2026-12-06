# NPC charters

Status: **implemented for cities.** Cities can purchase NPC *charters* from their treasury
through Nations' Economy UI or `/economy npc charter` commands, and authorized members can place
and reclaim them without paying again.

## The idea in one paragraph

A charter is the right to place one NPC from one preset. A city buys it with treasury copper,
which leaves the economy (a money sink). The charter is stored with the city's market data,
not as an item. A member with the right permissions stands where the NPC should go and places
it; placement uses up the charter in the same transaction that writes the NPC's catalogue.
Removing the NPC later gives the charter back, so the city can move the NPC without paying again.

## Purchase screen and commands

The purchase UI (`CharterScreen`) is registered through the Nations client API,
`EconomyUi.register(provider, EconomyPanel)`, as `regnum-economy:city_charters` in the `MARKETS`
category (**Nations needs no changes**). It uses versioned session-and-revision packets
(`npc_charter_state_v1`, `npc_charter_request_v1`) with the same session, revision, rate-limit,
and political-invalidation rules as `TreasuryPackets` and the NPC editor.

| Command | Effect |
| --- | --- |
| `/economy npc charter list [city]` | List the city's charters (defaults to the city you stand in) with state and clickable place/release actions. |
| `/economy npc charter buy <preset>` | Buy one charter of `<preset>` for the city you stand in, burning treasury copper. |
| `/economy npc charter place <charter> [name]` | Place an unplaced charter at your current position inside the owning city's claim. |
| `/economy npc charter release <charter>` | Return a placed charter whose entity is no longer loaded and whose escrow is empty to unplaced (no refund). |

Permissions (all checked on the server for every request, through `NationsAccess.permits`):

| Action | Needs |
| --- | --- |
| See charters and prices | `ECONOMY_VIEW_TREASURY` |
| Buy a charter | `ECONOMY_WITHDRAW_TREASURY` (the money leaves the treasury) |
| Place a chartered NPC | `ECONOMY_CREATE_MARKET` (same as placing any city NPC) |
| Release a missing chartered NPC | `ECONOMY_MANAGE_MARKET` |
| Stock the placed NPC's catalogue | `ECONOMY_MANAGE_MARKET` + `ECONOMY_WITHDRAW_TREASURY` (`Npcs.canManageStock`) |

Buying and placing are separate on purpose: a mayor can buy charters and let trusted members
choose where the stalls go.

## Which presets, at what price

A preset becomes purchasable by adding an optional block to its JSON:

```json
"charter": { "price": 25000, "limit": 2 }
```

- `price`: copper per charter, at least 1. A preset without the block cannot be chartered.
  All 19 built-in presets define balanced charter prices and limits; data packs can override them.
- `limit`: how many charters of this preset one city may hold (1–64), placed and unplaced together.
- Server-wide cap: `/gamerule regnumEconomyCityCharterLimit <0–64>` (default `8`) caps total
  charters per city.

Crown Factor is never charterable (presets cannot use the system buyer role).

**Where the price goes.** It is burned: the copper leaves the city treasury and no account
receives it. It is recorded in the ledger as `npc_charter` (`source` = `treasury:city:<uuid>`,
`destination` = `burn`, `context` = `<preset> <charterId>`).

## Storing charters

Charters are stored in `MarketData` (`data/regnum_economy_markets.dat`) beside merchant escrow:

```text
charter { id: UUID, city: UUID, preset: ResourceLocation, bought: epoch ms, buyer: UUID,
          placed: UUID or absent }
```

This uses **MarketData version 5**. Version 5 reads versions 1 to 4 (starting with no charters).
An older build cannot read version 5, so back up the world before upgrading.

Why not an item? An item can be duplicated through any dupe bug in any mod, dropped, lost in a
death, or sold to another city. A record in the market file is changed only inside the
existing wallet/market transaction, which is journaled and survives crashes.

**Buying** (`NpcCharters.buy`) is one transaction: check permissions, price, per-preset limit and
city cap, debit the city treasury, add the charter record, and append the `npc_charter` ledger
record. Any failure rolls everything back.

**Placing** (`NpcPresetActions.placeCharter`):

1. Validate everything first: the charter exists, is unplaced and belongs to the city that
   claims the player's position; the player has `ECONOMY_CREATE_MARKET`; the spot is valid;
   the preset still exists.
2. Spawn the entity via `Npcs.createForCharter`, then in **one** market transaction
   (`NpcCharters.commitPlacement`) mark the charter `placed` with the new NPC's UUID and, if the
   player may stock it, add the starter catalogue (zero stock).
3. If that transaction fails, discard the entity.

If an entity is lost outside normal removal (for example via `/kill` or a crash before chunk save),
settle any remaining escrow with `/economy npc settle <npc>` and run
`/economy npc charter release <charter>` (or click **Release charter** in the Charter UI) to
return the charter to unplaced with no copper refund.

## Claim loss, dissolution, refunds and removal

- **Claim loss** (the spot is no longer in the city's claim): the NPC is suspended for
  visitors, as every city NPC is today. The charter stays placed. Removing the NPC returns the
  charter, and it can be placed again inside the claim.
- **City dissolved**: unplaced charters become void, with no refund, because the treasury no
  longer exists. Placed NPCs follow today's rules: their escrow can be settled by the original
  authorized account. Economy notices dissolution when the city lookup reports the city as
  missing; a Nations event (below) would make this immediate.
- **Refunds**: none in copper. Burned copper must not come back, or charters become a way to
  park money outside the treasury. Cities manage cost by placing and removing, not by selling
  charters back.
- **Removal** (`/economy npc remove`, or a future editor action): needs empty escrow, as now.
  Removing a chartered NPC clears `placed`, so the charter is unplaced again. An operator
  removal of a chartered NPC does the same.
- **Kingdom charters**: the same records with a kingdom UUID instead of a city, bought from the
  kingdom treasury with the kingdom's permissions, and placeable in any city of the kingdom
  whose policy allows it. This can come later; the record format already allows it.

## Random buyer NPCs (later)

A "market day" where buyer NPCs appear in a city with random deals could reuse preset
catalogues as the pool of possible goods:

- Pick buyer-role presets (or a dedicated tag of presets), then draw a few offers from their
  catalogues, varying bids within a band (for example -20% to +10%). The band must stay below
  any merchant preset's ask for the same item, which the built-in preset test already checks
  for fixed prices.
- The money must come from somewhere. Either the city pays (the market day is a purchase, like
  a charter, and funds the visitors' escrow from the treasury), or it is new issuance, which
  must then go through the Crown Factor's budget and limits, not a new path.
- Visiting NPCs would be temporary entities with escrow settled back to the payer when they
  leave. They should be a separate feature, not a charter flag.

## What Nations would need

Nothing is required. Useful but optional:

- A public event or callback when a city or kingdom is dissolved, so Economy can void
  charters at once instead of on the next lookup.
- A permission dedicated to charters (for example `ECONOMY_CHARTER_NPC`) if servers want
  charter buying separate from general treasury withdrawal.

## Why the current work does not block this

- Preset IDs are stable `ResourceLocation`s and are saved on each NPC (`preset` key), so a
  charter can name its preset and a placed NPC can be matched to its charter.
- Creation is one validated path (`Npcs.site`, `Npcs.create`, `NpcPresetActions.create`) that
  checks permissions before spawning and discards the entity if the catalogue write fails. A
  charter becomes another kind of permission to place; the payer is the charter, not the
  player's wallet.
- Catalogue writes already go through `NpcMerchants.addTemplates`, so a chartered NPC gets the
  same starter offers with zero stock.
- The editor's session and revision rules carry over to a charter panel unchanged.
