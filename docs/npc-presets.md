# NPC presets

A preset is a template for a complete NPC: role, skin, a pool of names, a localized role
title, greeting and second dialogue page, and (for merchants and buyers) a starter
catalogue. Placing an NPC from a preset is one command instead of a dozen. Presets are
server data: clients never receive preset files, only a preset's ID, name, role and skin.

## Built-in presets

| ID | Role | Skin | Starter catalogue |
| --- | --- | --- | --- |
| `regnum-economy:baker` | Merchant | merchant | bread, cookies, pumpkin pie, cake (+ Professions flour) |
| `regnum-economy:greengrocer` | Merchant | merchant | carrots, potatoes, beetroot, apples, melon, pumpkins, berries |
| `regnum-economy:butcher` | Merchant | default | cooked and raw meat |
| `regnum-economy:fishmonger` | Merchant | merchant | raw and cooked fish, dried kelp (+ Professions smoked fish) |
| `regnum-economy:blacksmith` | Merchant | default | iron ingots, tools, shears, bucket, lantern, chain (+ Professions steel billet) |
| `regnum-economy:mason` | Merchant | default | cobblestone, stone, bricks, sand, gravel, glass |
| `regnum-economy:timber_merchant` | Merchant | default | logs, planks, sticks (+ Professions wooden beam) |
| `regnum-economy:weaver` | Merchant | merchant | wool, string, carpet, bed, leather clothing |
| `regnum-economy:scribe` | Merchant | official | paper, books, book and quill, ink, feathers, map, bookshelf |
| `regnum-economy:innkeeper` | Merchant | merchant | bread, meals, stews, honey, milk, water bottle (+ Farmer's Delight stews) |
| `regnum-economy:miller` | Buyer | merchant | buys wheat, carrots, potatoes, beetroot, pumpkins, melon, sugar cane |
| `regnum-economy:tanner` | Buyer | default | buys leather, rabbit hide, string, feathers, wool (+ Professions cured hide) |
| `regnum-economy:assayer` | Buyer | official | buys coal, raw iron, copper and gold, copper ingots, lapis, redstone |
| `regnum-economy:lumber_buyer` | Buyer | default | buys six kinds of logs |
| `regnum-economy:banker` | Banker | banker | — |
| `regnum-economy:town_clerk` | Civil official | official | — |
| `regnum-economy:herald` | Civil official | official | — |
| `regnum-economy:sentinel` | Sentinel | guard | — |
| `regnum-economy:townsfolk` | Resident | default | — |

Every preset has English and Ukrainian texts and a pool of six names per language. The
creator's client language picks the pool (English for any other language). Presets use the
five existing skins; no new skins were added.

## Commands

`/economy npc preset list [page]`, `/economy npc preset create <preset> [name]` and
`/economy npc preset apply <npc> <preset>`. See [NPCs](npcs.md#presets) for permissions and
what applying changes.

## File format

A preset is a JSON file at `data/<namespace>/regnum_npc_preset/<path>.json`; its ID is
`<namespace>:<path>`. Example (the built-in innkeeper, shortened):

```json
{
  "role": "regnum-economy:merchant",
  "appearance": "merchant",
  "name": { "translate": "npc.regnum-economy.preset.innkeeper.title", "fallback": "Innkeeper" },
  "role_title": { "translate": "npc.regnum-economy.preset.innkeeper.title", "fallback": "Innkeeper" },
  "greeting": "Come in, shake off the road.",
  "details": { "translate": "my-pack.innkeeper.details", "fallback": "Rooms upstairs are clean." },
  "names": { "en_us": ["Barnaby", "Gwen"], "uk_ua": ["Барнабі", "Ґвен"] },
  "catalogue": [
    { "item": { "id": "minecraft:bread" }, "quantity": 2, "ask": 8 },
    { "item": { "id": "minecraft:potion",
                "components": { "minecraft:potion_contents": { "potion": "minecraft:water" } } },
      "quantity": 1, "ask": 4 }
  ]
}
```

| Field | Required | Meaning |
| --- | --- | --- |
| `role` | yes | An NPC role ID. `regnum-economy:system_buyer` (Crown Factor) is not allowed. |
| `appearance` | yes | `default`, `merchant`, `banker`, `official` or `guard`. |
| `name` | yes | Text component shown in preset lists (up to 48 characters). |
| `names` | yes | Name pools by language code. `en_us` is required; each pool has 1–32 names of up to 48 characters. |
| `role_title`, `greeting`, `details` | no | Text components (a plain string, or `translate` with a `fallback`). Role title up to 48 characters, dialogue up to 240. Missing text uses the role default. |
| `catalogue` | no | Only for merchant and buyer roles. Up to 16 offers. |
| `charter` | no | `{ "price": <copper ≥ 1>, "limit": <1–64> }`. Makes the preset purchasable as a city NPC charter; see [NPC charters](npc-charters.md). |

A catalogue offer has `item` (the vanilla item format: `id` and optional `components`; the
count is always 1), `quantity` (items per lot, 1–64), `ask` (copper per lot the visitor pays,
default 0) and `bid` (copper per lot the NPC pays, default 0). Matching is by exact item and
components, as for offers made by hand.

Use `translate` with a `fallback` for localized text. The fallback is shown when no resource
pack provides the key, and the server checks the length of the fallback (or of the English
text when the key is built in).

## Adding or overriding presets

Put files in a data pack under `data/<your-namespace>/regnum_npc_preset/`. A file with the
same ID as a built-in preset (for example `data/regnum-economy/regnum_npc_preset/baker.json`)
replaces it. Run `/reload` to apply changes; NPCs already placed keep their stored texts and
switch to the new preset texts where they had none of their own.

## Validation

Each file is checked on load and on `/reload`:

- Keys this build does not know are ignored, so a pack can carry fields for a newer build.
- An invalid file is logged with its ID and the reason (`Skipping invalid NPC preset …`) and
  skipped. Other presets still load. If the whole reload fails, the previous presets stay.
- A catalogue entry whose item is not registered (an optional mod is missing) is skipped
  with one log line per preset. Use optional-mod items only next to vanilla ones.
- Limits match hand-made offers: at most 16 offers, lots of 1–64 items, no negative prices,
  no duplicate items, text within the length limits and without control characters.
- If `charter` is present, `price` must be at least 1 and `limit` must be in 1–64.
- At least one of ask and bid must be above 0. Buyers must have ask 0.
- **Spread guard.** A merchant offer that both sells and buys must have ask ≥ bid. Otherwise
  a player could buy a lot and sell it straight back for more, draining the NPC's escrow.
  For hand-made offers, the editor warns and asks for confirmation, and servers can enforce
  the rule via `/gamerule regnumEconomyBlockInvertedNpcSpread true` (default `false`).
- **Crown Factor guard.** If a preset sells an item for less per unit than the Crown Factor
  pays for it (`config/regnum-economy-system-buyers.json`), a warning is logged, because
  players could buy from the NPC and resell to the Crown at a profit. The preset still loads.

Creating or applying a preset never moves money or items: catalogue offers start with zero
stock, and the owner deposits stock and funds as usual.

## Prices

All prices are copper per lot. The table lists the per-unit price (price ÷ lot size).

**Anchors.** The only existing price reference is the Crown Factor, which pays per unit:
bread 2.5, honey bottle 16.25, iron block 45 (5 per ingot), copper block 15 (1.67 per ingot)
and dried kelp block 6.875 (0.76 per kelp). From those, a reference value per unit was set
for the other items by their crafting inputs and effort, for example wheat 0.75 (three make a
loaf worth 2.5), cooked meat 3.5, raw ore below its smelted ingot, a log 0.5 and a plank
0.15, and tools by their ingot count.

**Rules.**

1. Merchants ask about 1.5–2× the reference value, so buying from a merchant always costs
   more than the Crown or a buyer NPC pays for the same item.
2. Buyers bid about 0.25–0.6× the reference value.
3. For every item that a merchant preset sells and a buyer preset buys, the merchant's
   per-unit ask is above the buyer's per-unit bid (checked by a GameTest), so preset NPCs never
   form a buy-low/sell-high loop.
4. No merchant preset sells below the Crown Factor payout for the same item (bread 4.00 >
   2.50, honey 32.00 > 16.25, iron ingot 10.00 > 5.00).
5. Merchant presets only sell (bid 0). Owners can add bids by hand.

| Preset | Item | Lot | Price per lot | Copper per unit |
| --- | --- | --- | --- | --- |
| assayer | `minecraft:coal` | 16 | bid 12 | 0.75 |
| assayer | `minecraft:raw_iron` | 8 | bid 12 | 1.50 |
| assayer | `minecraft:raw_copper` | 16 | bid 8 | 0.50 |
| assayer | `minecraft:raw_gold` | 4 | bid 12 | 3.00 |
| assayer | `minecraft:copper_ingot` | 16 | bid 12 | 0.75 |
| assayer | `minecraft:lapis_lazuli` | 16 | bid 8 | 0.50 |
| assayer | `minecraft:redstone` | 16 | bid 8 | 0.50 |
| baker | `minecraft:bread` | 4 | ask 16 | 4.00 |
| baker | `minecraft:cookie` | 8 | ask 16 | 2.00 |
| baker | `minecraft:pumpkin_pie` | 2 | ask 16 | 8.00 |
| baker | `minecraft:cake` | 1 | ask 24 | 24.00 |
| baker | `regnum-professions:wheat_flour` | 8 | ask 128 | 16.00 |
| blacksmith | `minecraft:iron_ingot` | 4 | ask 40 | 10.00 |
| blacksmith | `minecraft:iron_pickaxe` | 1 | ask 40 | 40.00 |
| blacksmith | `minecraft:iron_axe` | 1 | ask 40 | 40.00 |
| blacksmith | `minecraft:iron_sword` | 1 | ask 28 | 28.00 |
| blacksmith | `minecraft:iron_shovel` | 1 | ask 16 | 16.00 |
| blacksmith | `minecraft:shears` | 1 | ask 20 | 20.00 |
| blacksmith | `minecraft:bucket` | 1 | ask 32 | 32.00 |
| blacksmith | `minecraft:lantern` | 2 | ask 24 | 12.00 |
| blacksmith | `minecraft:chain` | 4 | ask 16 | 4.00 |
| blacksmith | `regnum-professions:steel_billet` | 1 | ask 64 | 64.00 |
| butcher | `minecraft:cooked_beef` | 4 | ask 28 | 7.00 |
| butcher | `minecraft:cooked_porkchop` | 4 | ask 28 | 7.00 |
| butcher | `minecraft:cooked_mutton` | 4 | ask 24 | 6.00 |
| butcher | `minecraft:cooked_chicken` | 4 | ask 20 | 5.00 |
| butcher | `minecraft:beef` | 4 | ask 16 | 4.00 |
| butcher | `minecraft:porkchop` | 4 | ask 16 | 4.00 |
| fishmonger | `minecraft:cod` | 4 | ask 12 | 3.00 |
| fishmonger | `minecraft:salmon` | 4 | ask 16 | 4.00 |
| fishmonger | `minecraft:cooked_cod` | 4 | ask 24 | 6.00 |
| fishmonger | `minecraft:cooked_salmon` | 4 | ask 28 | 7.00 |
| fishmonger | `minecraft:dried_kelp` | 16 | ask 24 | 1.50 |
| fishmonger | `regnum-professions:smoked_fish` | 2 | ask 70 | 35.00 |
| greengrocer | `minecraft:carrot` | 8 | ask 8 | 1.00 |
| greengrocer | `minecraft:potato` | 8 | ask 8 | 1.00 |
| greengrocer | `minecraft:beetroot` | 8 | ask 8 | 1.00 |
| greengrocer | `minecraft:apple` | 4 | ask 12 | 3.00 |
| greengrocer | `minecraft:melon_slice` | 16 | ask 8 | 0.50 |
| greengrocer | `minecraft:pumpkin` | 2 | ask 6 | 3.00 |
| greengrocer | `minecraft:sweet_berries` | 8 | ask 8 | 1.00 |
| innkeeper | `minecraft:bread` | 2 | ask 8 | 4.00 |
| innkeeper | `minecraft:baked_potato` | 4 | ask 12 | 3.00 |
| innkeeper | `minecraft:cooked_chicken` | 2 | ask 10 | 5.00 |
| innkeeper | `minecraft:mushroom_stew` | 1 | ask 10 | 10.00 |
| innkeeper | `minecraft:rabbit_stew` | 1 | ask 20 | 20.00 |
| innkeeper | `minecraft:beetroot_soup` | 1 | ask 8 | 8.00 |
| innkeeper | `minecraft:honey_bottle` | 1 | ask 32 | 32.00 |
| innkeeper | `minecraft:milk_bucket` | 1 | ask 32 | 32.00 |
| innkeeper | `minecraft:potion (water)` | 1 | ask 4 | 4.00 |
| innkeeper | `farmersdelight:beef_stew` | 1 | ask 60 | 60.00 |
| innkeeper | `farmersdelight:fish_stew` | 1 | ask 60 | 60.00 |
| lumber_buyer | `minecraft:oak_log` | 16 | bid 4 | 0.25 |
| lumber_buyer | `minecraft:spruce_log` | 16 | bid 4 | 0.25 |
| lumber_buyer | `minecraft:birch_log` | 16 | bid 4 | 0.25 |
| lumber_buyer | `minecraft:dark_oak_log` | 16 | bid 5 | 0.31 |
| lumber_buyer | `minecraft:jungle_log` | 16 | bid 4 | 0.25 |
| lumber_buyer | `minecraft:acacia_log` | 16 | bid 4 | 0.25 |
| mason | `minecraft:cobblestone` | 64 | ask 16 | 0.25 |
| mason | `minecraft:stone` | 64 | ask 24 | 0.38 |
| mason | `minecraft:stone_bricks` | 32 | ask 24 | 0.75 |
| mason | `minecraft:smooth_stone` | 32 | ask 24 | 0.75 |
| mason | `minecraft:bricks` | 16 | ask 24 | 1.50 |
| mason | `minecraft:sand` | 64 | ask 16 | 0.25 |
| mason | `minecraft:gravel` | 64 | ask 16 | 0.25 |
| mason | `minecraft:glass` | 16 | ask 16 | 1.00 |
| miller | `minecraft:wheat` | 16 | bid 6 | 0.38 |
| miller | `minecraft:carrot` | 16 | bid 4 | 0.25 |
| miller | `minecraft:potato` | 16 | bid 4 | 0.25 |
| miller | `minecraft:beetroot` | 16 | bid 4 | 0.25 |
| miller | `minecraft:pumpkin` | 4 | bid 3 | 0.75 |
| miller | `minecraft:melon_slice` | 32 | bid 4 | 0.12 |
| miller | `minecraft:sugar_cane` | 16 | bid 4 | 0.25 |
| scribe | `minecraft:paper` | 16 | ask 24 | 1.50 |
| scribe | `minecraft:book` | 4 | ask 28 | 7.00 |
| scribe | `minecraft:writable_book` | 1 | ask 16 | 16.00 |
| scribe | `minecraft:ink_sac` | 4 | ask 8 | 2.00 |
| scribe | `minecraft:feather` | 8 | ask 4 | 0.50 |
| scribe | `minecraft:map` | 1 | ask 48 | 48.00 |
| scribe | `minecraft:bookshelf` | 1 | ask 32 | 32.00 |
| tanner | `minecraft:leather` | 4 | bid 4 | 1.00 |
| tanner | `minecraft:rabbit_hide` | 8 | bid 2 | 0.25 |
| tanner | `minecraft:string` | 16 | bid 4 | 0.25 |
| tanner | `minecraft:feather` | 16 | bid 2 | 0.12 |
| tanner | `minecraft:white_wool` | 8 | bid 6 | 0.75 |
| tanner | `regnum-professions:cured_hide` | 4 | bid 40 | 10.00 |
| timber_merchant | `minecraft:oak_log` | 16 | ask 16 | 1.00 |
| timber_merchant | `minecraft:spruce_log` | 16 | ask 16 | 1.00 |
| timber_merchant | `minecraft:birch_log` | 16 | ask 16 | 1.00 |
| timber_merchant | `minecraft:dark_oak_log` | 16 | ask 20 | 1.25 |
| timber_merchant | `minecraft:oak_planks` | 64 | ask 20 | 0.31 |
| timber_merchant | `minecraft:stick` | 64 | ask 8 | 0.12 |
| timber_merchant | `regnum-professions:wooden_beam` | 4 | ask 80 | 20.00 |
| weaver | `minecraft:white_wool` | 8 | ask 24 | 3.00 |
| weaver | `minecraft:red_wool` | 8 | ask 28 | 3.50 |
| weaver | `minecraft:blue_wool` | 8 | ask 28 | 3.50 |
| weaver | `minecraft:string` | 16 | ask 16 | 1.00 |
| weaver | `minecraft:white_carpet` | 8 | ask 16 | 2.00 |
| weaver | `minecraft:white_bed` | 1 | ask 20 | 20.00 |
| weaver | `minecraft:leather_chestplate` | 1 | ask 24 | 24.00 |
| weaver | `minecraft:leather_boots` | 1 | ask 16 | 16.00 |

Offers for `regnum-professions` and `farmersdelight` items appear only where those mods are
installed. Their asks are above the Crown Factor payouts (flour 16 vs 8.1, smoked fish 35 vs
17.5, steel billet 64 vs 30, wooden beam 20 vs 10, stews 60 vs 35 per unit).

## Findings

By default, `NpcMerchants.offer` (used by `/economy npc offer`) does not require ask ≥ bid for a merchant
offer. An owner can therefore create an offer that pays more than it charges, and any visitor
can buy and sell back in a loop until the escrow is empty. Only the owner's own funds are at
risk, but it is an easy mistake. Presets reject such terms, the editor warns and asks for
confirmation before saving inverted spreads, and servers can block them completely with
`/gamerule regnumEconomyBlockInvertedNpcSpread true`.
