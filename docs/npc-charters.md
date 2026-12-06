# NPC charters (design note)

Status: **design only, nothing implemented.** This note describes a later feature where a city
(or a kingdom) buys an NPC *charter* from its treasury and an authorized member places the NPC
themselves. It records how the feature would fit the existing code and what to decide first.

## The idea in one paragraph

A charter is the right to place one NPC from one preset. A city buys it with treasury copper,
which leaves the economy (a money sink). The charter is stored with the city's market data,
not as an item. A member with the right permissions stands where the NPC should go and places
it; placement uses up the charter in the same transaction that writes the NPC's catalogue.
Removing the NPC later gives the charter back, so the city can move the NPC without paying again.

## Purchase screen

The purchase UI is an Economy panel registered through the Nations client API,
`EconomyUi.register(provider, EconomyPanel)`, in the `MARKETS` category (it is about the
city's market stalls; `ADMINISTRATION` would also work). Economy already registers its
treasury panels this way in `NationsEconomyIntegration`, so **Nations needs no changes**.

The panel lists the presets that can be chartered, their price and the city's remaining limit,
the city's unplaced charters, and a **Buy charter** action with a confirmation that names the
price and the treasury. It would use its own versioned packets
(`npc_charter_state_v1`, `npc_charter_request_v1`) with the same session, revision and
request-ID rules as `TreasuryPackets` and the NPC editor.

Permissions (all checked on the server for every request, through `NationsAccess.permits`):

| Action | Needs |
| --- | --- |
| See charters and prices | `ECONOMY_VIEW_TREASURY` |
| Buy a charter | `ECONOMY_WITHDRAW_TREASURY` (the money leaves the treasury) |
| Place a chartered NPC | `ECONOMY_CREATE_MARKET` (same as placing any city NPC today) |
| Stock the placed NPC's catalogue | `ECONOMY_WITHDRAW_TREASURY` (unchanged `Npcs.canManageStock`) |

Buying and placing are separate on purpose: a mayor can buy charters and let trusted members
choose where the stalls go.

## Which presets, at what price

A preset becomes purchasable by adding an optional block to its JSON:

```json
"charter": { "price": 25000, "limit": 2 }
```

- `price`: copper per charter, at least 1. A preset without the block cannot be chartered.
  Servers set prices in data packs like the rest of a preset.
- `limit`: how many charters of this preset one city may hold, placed and unplaced together.
- A server-wide cap on chartered NPCs per city (config, default for example 8) stops a rich
  city from filling its claim with stalls.

This block is **not added yet**: nothing would read it. The current preset codec ignores
unknown keys, so packs that add it early still load, and older builds will ignore it too.
Crown Factor is never charterable (presets cannot use the system buyer role).

**Where the price goes.** It is burned: the copper leaves the city treasury and no account
receives it, like a fee paid to the realm. One new ledger type would record it,
`npc_charter` (`source` = `treasury:city:<uuid>`, `destination` = `burn`, `context` = preset ID
and charter ID). That is the only ledger change, and it only adds a type; the record format
stays the same.

## Storing charters

Unplaced charters are stored in `MarketData` (`data/regnum_economy_markets.dat`) beside
merchant escrow, as records like:

```
charter { id: UUID, city: UUID, preset: ResourceLocation, bought: epoch ms, buyer: UUID,
          placed: UUID or absent }
```

This needs **MarketData version 5**. Version 5 reads versions 1 to 4 (no charters). An older
build cannot read version 5, so the README must repeat the backup warning, as it did for
version 4.

Why not an item? An item can be duplicated through any dupe bug in any mod, dropped, lost in a
death, or sold to another city. A record in the market file is changed only inside the
existing wallet/market transaction, which is journaled and survives crashes.

**Buying** is one transaction: check the price, limit and cap, take the copper from the
treasury through Nations (as `TreasuryPackets` does), add the charter record, append the ledger
record. Any failure rolls everything back.

**Placing** reuses the preset creation path from Phase 2 (`NpcPresetActions.create`), with
the charter instead of operator access as the reason the player may place:

1. Validate everything first: the charter exists, is unplaced and belongs to the city that
   claims the player's position; the player has `ECONOMY_CREATE_MARKET`; the spot is valid;
   the preset still exists and has the charter's role.
2. Spawn the entity, then in **one** market transaction mark the charter `placed` with the new
   NPC's UUID and, if the player may stock it, add the starter catalogue (zero stock, as now).
3. If that transaction fails, discard the entity, exactly as preset creation does today.

If the server crashes after the transaction but before the entity reaches disk, the charter
points at an NPC that does not exist. `/economy npc list` already finds escrow whose NPC is
missing; the same check would let an authorized member *release* the charter so it can be
placed again. Nothing is refunded in copper, so no money can be created this way.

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
