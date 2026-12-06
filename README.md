# regnum-economy

Economy module for Project Regnum (Minecraft Fabric 1.21.1).

## Merchant interface

The final alpha uses Regnum UI 0.2.4. Open the wallet with `/wallet` or the
inventory coin button. A registered market opens its catalogue on interaction.
Search covers the selected catalogue and matches localized item types, custom
item names and known account names. The review shows quantity, unit price,
charges and the quoted tax before a market operation is sent. Use the
[matching alpha build](https://github.com/Project-Regnum/regnum-ui/releases/tag/v0.2.4)
for the other modules. See the [Minecraft gallery](docs/screenshots/economy-overhaul).

## Crown Factor

Operators can create the system buyer with
`/economy npc create regnum-economy:system_buyer Crown Factor`. Its catalogue
and minting limits come from `config/regnum-economy-system-buyers.json`.
Use `/economy systembuyer status`, `reload`, `enable` and `disable` to manage
controlled issuance. Sales use the server's configured lots and credit the
seller's wallet through the transaction journal.

## Coins

- Your persistent wallet appears in a dedicated inventory UI slot. Click it (or use `/wallet`) to deposit a selected coin stack, deposit all coins, or withdraw physical coins. Withdrawals require inventory space. Amounts use copper units: 1 silver = 100 copper; 1 gold = 10,000 copper.
- Coin exchange inventory cells select stacks without moving them. Use the gold selection border, arrows/Tab, and **Deposit stack**. If a request times out, refresh the authoritative state before retrying; a missing acknowledgement does not mean a transfer failed.
- Use the trade GUI for player transfers. Physical coins go in item slots; virtual coins go in the money field.
- Administrators can issue new currency with `/economy grant <player> <amount>` after enabling `/gamerule regnumEconomyIssuanceEnabled true`. Configure `regnumEconomyIssuanceMaxGrant` and `regnumEconomyIssuanceDailyPlayerLimit` for issuance limits. Issuance receipts persist with the recipient's account; withdrawal never issues new value.
- Administrators (permission level 2) can run `/economy balance <player>` to see a wallet, `/economy history <player> [page]` or `/economy history player|city|kingdom|npc <target> [page] [type]` to inspect ledger records (including offline players by name/UUID, city/kingdom treasuries, and NPC escrows; 10 per page, newest first, UTC; hover for transaction ID and actor), `/economy summary` for a live supply/escrow/monthly-mint-burn overview, `/economy take <player> <amount>` to destroy copper from an online wallet, and (permission level 3) `/economy treasury orphans` / `/economy treasury sweep <city|kingdom> <uuid>` to inspect and burn orphaned treasuries of dissolved entities.
- When Minecraft credits a player with your death, they can receive a configurable share of your balance, rounded down to whole coins. New worlds default to 0%; existing worlds retain their saved rule. Use `/gamerule regnumEconomyDeathDropPercent <0–100>` to change the rate. Deaths without a credited player leave your balance intact.
- The amount is fixed and taken from the victim's wallet at the moment of death. Any open menu is closed first, so an item on the cursor or in the crafting grid drops with the rest of the death loot instead of blocking the transfer. If the killer cannot receive copper right away (disconnected, dead, not signed in, or holding a cursor or crafting-grid item), the amount is saved as a pending penalty in `data/regnum_economy_markets.dat`. The killer is paid within about a second of becoming available, including after a restart, and each penalty is paid exactly once. If the save fails at the moment of death, no copper moves and the failure is logged.
- Old pouch balances retain their value and legacy coin items remain spendable through explicit coin deposits. Coins carried at login or picked up remain physical items.

## Player trades

Use `/trade <player>` to send a trade request. The recipient has 60 seconds to accept with `/accept trade` or refuse with `/decline trade`. If they have multiple requests, add the player name (`/accept trade <player>`, `/decline trade <player>`). The sender can withdraw a pending request with `/cancel trade`. Both players are told when a request is declined or cancelled. Both players must be within 8 blocks in the same dimension when the request is sent and accepted.

Once the trade opens, drag items into your offer slots or enter a coin amount. Either player can offer items or coins. Both players must confirm. After both confirm, there is a three-second countdown. Press **Pause** to edit again, or **Cancel** to end the trade and return the offered items. If an inventory is full, make room to finish the trade or to receive pending returns.

Trade drops are disabled because spawned world entities cannot participate in an inventory rollback. Completion and cancellation each commit both players together; unsuccessful cancellation keeps returns in persistent escrow. Client and server must use matching Economy builds.

## NPCs

Place a persistent merchant, buyer, banker, official, sentinel or resident with the in-game NPC commands. Right-click a buyer to see what it buys. Merchants and buyers use the existing wallet and recoverable stock escrow. See [NPC setup, permissions and testing](docs/npcs.md).

**Presets and city charters.** Built-in and data-pack NPC presets (baker, blacksmith, miller, herald and more) supply a role, skin, names, localized dialogue, a starter catalogue with zero stock, and optional charter pricing/limits. Cities can buy NPC charters from their treasury via **Economy → Markets → NPC Charters** in Nations or `/economy npc charter`, burning copper and capping charters with `/gamerule regnumEconomyCityCharterLimit` (default 8). Optional gamerules `/gamerule regnumEconomyNpcTaxEnabled` (default `false`) and `/gamerule regnumEconomyBlockInvertedNpcSpread` (default `false`) enable city trade tax on city NPCs and forbid inverted spreads server-wide. See [NPC presets](docs/npc-presets.md) and [NPC charters](docs/npc-charters.md).

**NPC data and downgrades.** An NPC placed from a preset stores the preset ID as an optional `preset` key inside the existing version-1 `RegnumNpc` entity tag. The version is unchanged, so older Economy builds still load every NPC and keep it active; they ignore the key and drop it the next time they save that NPC, after which it shows role-default dialogue instead of the preset's. A malformed `preset` value is treated like other malformed NPC data: it is preserved and the NPC stays inactive. A preset ID that no longer exists (data pack removed) is kept, and the NPC works with role defaults.

## City markets

Requires the verified Regnum Nations 0.14.1 build, exposing the API v1 originally introduced in PR #20. Place a `regnum-economy:market` block in a claimed chunk and look at it while running `/market register`. Current Nations city permissions control market creation, management, tax and treasury actions; kingdom authority does not grant city authority. With Regnum Auth installed, both participants must log in before trading; visitors also log in before using a market.

**Market screen.** Right-clicking a registered market opens the market screen (players without a matching Economy client get the chat listing instead). It lists all offers or only yours, five per page, with item tooltips and prices; select an offer to buy from it or deliver to it (with a quantity), cancel your own, or, with Nations `ECONOMY_MANAGE_MARKET`, remove another player's offer. **Sell item** and **Buy order** pick an item from your inventory, then take a quantity and a price per item, and show the reserved amount, listing fee and city fee before you post. **Collect** claims waiting goods and coins. Every action runs the same server operation as the matching `/market` command for the market you right-clicked, so distance, claim, permissions, limits, fees, rate limits and the journal apply unchanged. The server rechecks the order's kind and exact price, reads posted items from its own copy of your inventory, rejects a view that no longer matches, and ignores repeated request IDs. Pages are bounded to five rows. The screen uses the `market_request_v1` and `market_state_v1` packets; client and server need matching Economy builds. Leaving interaction range closes the session view. All `/market` commands keep working. For tests needing two players, see the [manual checklist](docs/manual-testing.md).

A market block is crafted from 6 planks of any type around a chest, with an iron ingot on each side of the chest (`PPP / ICI / PPP`). It also appears in the Functional Blocks creative tab. Placing the block does not create a market: registration still requires the Nations `ECONOMY_CREATE_MARKET` permission for the city.

Right-click a registered market to see its offers and **My trades**. Each row shows the item's full tooltip (enchantments, damage, custom data) on hover. A renamed item is shown as `"Name" (Real item)`, so a renamed stick cannot pass for a diamond sword. Use `/market sell <quantity> <price-per-item>` while holding the item, or `/market order <item> <quantity> <price-per-item>` to reserve coins for a purchase. Buy items with `/market buy <id> <quantity>` and fulfill buy orders with `/market deliver <id> <quantity>`. The owner of an offer can cancel it with `/market cancel <id>`. Use `/market claim` at the same market to collect goods, proceeds, and refunds. A purchase order matches the specified item and its components.

Offer owners who are online and signed in are told when their offer sells or receives goods, expires, or is removed. After logging in (and signing in with Regnum Auth), a player with goods or coins waiting at any market sees one short summary (also noting wilderness NPCs that need restocking or funds). `/market pending` lists every market where you have something to collect, with its location, item count and copper. Collecting still happens at the market with `/market claim`.

`regnumEconomyMarketListingFee` (default 0, in copper) charges a fee for each new offer. The fee is destroyed (not paid to anyone and never refunded, also not when the offer is cancelled or expires), is charged in the same transaction as the post, and is recorded in the ledger as `listing_fee`. When the fee is above 0, the market listing shows it before you post. You need enough copper for the fee (plus the reserved price for a buy order). City upkeep is not implemented; see [the design note](docs/city-upkeep.md).

Each player can have at most `regnumEconomyMarketOrdersPerPlayer` active offers per market (default 8, range 1–128). **My trades** shows how many you have. Offers expire after `regnumEconomyMarketOrderExpiryDays` real-time days (default 7; 0 disables expiry). Expiry is checked whenever someone uses the market, not on a timer. Unsold items or reserved coins of an expired offer move to its owner's claim at that market. Players with Nations `ECONOMY_MANAGE_MARKET` for the market's city can run `/market remove <id>` to take down any offer. The assets go to the offer owner's claim, never to the moderator. The owner is notified if online and signed in. A market with open offers or unclaimed assets still cannot be closed.

Use `/market tax <percent>` to set the city's fee for new offers, `/market treasury` to check the city funds, and `/market treasury withdraw <amount>` to withdraw as a city owner or operator. The buyer pays the listed price and the fee is taken from the seller's proceeds. Orders retain the fee shown when posted. Registered market blocks are protected until the owner closes an empty market with `/market close`.

When a city loses the market's claim, open orders stop trading. Their owners can still cancel them and collect goods or refunds. An operator can withdraw city funds from an inactive market. Withdraw remaining funds before closing the last market in a city. If an administrator replaced a registered market block, restore it at the same coordinates to regain access.

Open Economy → Treasury in Nations for separate city and kingdom virtual accounts. Deposits and withdrawals move funds to or from the same player balance used by markets. Existing city treasuries migrate once to scoped city accounts, even where a legacy kingdom shares the city UUID. Economy operations journal player data and market escrow together and recover interrupted commits on startup. Restore the complete world backup for a manual rollback.

**Money ledger.** Every committed money movement is appended to `<world>/regnum_economy_ledger/YYYY-MM.jsonl` (one file per UTC month, one JSON object per line): `tx` (journal transaction ID), `seq`, `time` (epoch milliseconds), `type`, `source`, `destination`, `amount` (copper), `actor` (player UUID or command source) and `context`. Types: `grant`, `take`, `dungeon_reward`, `coin_deposit`, `coin_withdraw`, `death_penalty`, `death_penalty_hold`, `death_penalty_settle`, `player_trade`, `market_post`, `market_fill`, `market_tax`, `market_cancel`, `market_expiry`, `market_removal`, `market_claim`, `treasury_deposit`, `treasury_withdraw`, `npc_trade`, `npc_tax`, `npc_charter`, `npc_funding`, `npc_funding_return`, `npc_settlement`, `orphan_treasury_sweep`, `listing_fee`, plus `issuance_archive` (history only, see below) and `unclassified` (a wallet change no code path described; this indicates a bug and is logged as a warning). Accounts look like `player:<uuid>`, `treasury:city:<uuid>`, `market_order:<id>`, `market_claim:<market>:<uuid>`, `npc:<uuid>`, `penalty:<id>`, `mint`, `burn` and `coin_items`. Item movements are not recorded. The records travel inside the wallet journal (journal format version 2), are appended and fsynced after the files are installed, and the journal is deleted only afterwards. A journal replayed at startup appends only the records that are missing, after removing a half-written last line, so each committed transaction is recorded exactly once and a rolled-back one never. Journals written by older builds (version 1) still recover; they carry no records. If the ledger cannot be written after a commit, the server stops for recovery, like a failed file install. Economy never deletes ledger files: retention is up to the operator, who can archive or remove whole past months while the server is stopped. History reads run on a background thread.

**Issuance receipts.** The daily issuance limit needs only today's receipts (UTC). On each grant, receipts from earlier days are removed from the player's data. Receipts written before the ledger existed are first copied into the ledger as `issuance_archive` records (no copper moves). Dungeon reward receipts (`dungeon_receipts`) are never pruned, because they stop a reward from being paid twice; see "Known limitations".

**Rate limit and server load.** Market commands that change data (`register`, `close`, `sell`, `order`, `buy`, `deliver`, `cancel`, `remove`, `claim`, `tax`, `treasury withdraw`) and treasury/charter screen transfers share a per-player limit: a burst of 6, then 3 per second. A limited command replies "trading too quickly"; a limited treasury or charter request gets an explicit "too many requests" reply and can be retried. NPC trades, offer, stock and fund changes, preset commands, charter actions and NPC editor saves share the same limit; a limited NPC action replies "too many requests". Player trade menus are not limited. Requests that cannot succeed (wrong market, missing order, no permission, not enough coins or items, offer limit) are rejected by read-only checks before any data is written; the transaction repeats every check. Writes stay synchronous and fsynced. Encoded NBT tags for immutable market order items and merchant good samples are cached across saves to reduce serialization overhead. With a large data set (65 markets, 8,193 offers, 204 NPC merchants, 2,049 claims, 368 KB compressed) a committed market operation still takes hundreds of milliseconds because each commit serializes and writes the whole market file twice (journal and install). Run `runGameTest -Peconomy_measure` to repeat the measurement on your hardware.

**Market data version 5.** This build writes `data/regnum_economy_markets.dat` as version 5, which adds city NPC charters alongside offer creation times and pending death penalties. It reads versions 1 to 4. Existing offers and merchants stay valid with no charters. Data that cannot be read is preserved unchanged and markets stay locked until it is repaired. **Back up the world before updating: older Economy builds cannot read version 5 and will lock the markets.**

Political changes invalidate open treasury and charter contexts. Funds belonging to dissolved entities remain in their original scoped accounts and are not reassigned to another government; level-3 administrators can inspect them with `/economy treasury orphans` and burn confirmed-orphaned accounts with `/economy treasury sweep <city|kingdom> <uuid>`. Economic changes roll back on rejected/exceptional exits, and committed results are synchronized afterward. A pending recovery journal blocks further economic saves during shutdown. This covers player/market files; vanilla chunk/container/item-entity persistence is outside the journal. Gameplay, multiplayer and crash-recovery behavior still require runtime verification.

Use JDK 25 for Gradle; the mod targets Java 21. Economy consumes the existing sibling Nations project output at `../regnum-nations/build/libs/regnum-nations-0.14.1.jar`. Run `./gradlew test build` (Windows: `.\gradlew.bat test build`). Override the sibling directory with `-Pnations_project=<directory>` or supply a prebuilt artifact with `-Pnations_jar=<jar>`. Neither override changes the compatibility lock. Install Nations and Regnum UI 0.2.4 as separate mods. Supply Regnum UI via the sibling build output `../regnum-ui/build/libs/regnum-ui-0.2.4.jar` or `-Pregnum_ui_jar=<jar>`.

For a fresh checkout, build Nations commit `925ec306345b4d5380866155fc0c62f07963923b` using
JDK 25 for Gradle and the Temurin `21.0.12.1+1` compiler. In a separate
clean checkout of the pinned source run `./gradlew remapJar --no-daemon --console=plain`.
CI provisions and verifies that build before running Economy's complete build.
Economy consumes the supplied artifact without rebuilding a sibling checkout.

The approved normalized Nations JAR-content SHA-256 is
`343d8a8fc210657e0e010ebfe1f3b23224db13aafd6f56671af0adb302a54465`. Local builds, CI and Fabric prelaunch use the same fingerprint. Both Gradle and Fabric prelaunch
verify the archive's contents, and Fabric metadata requires Nations 0.14.1.
ZIP timestamps or compression can differ. Install the same approved artifact
on the server and clients. Loom development runs verify the original input JAR.

The Nations API v1 common and client panel signatures remain compatible with
Economy.

### Economy UI verification

The coin exchange has separate Deposit and Withdraw modes. Selecting inventory coins never moves them; the deposit preview shows their copper value. Enter in the withdrawal amount field moves focus to the explicit Withdraw button. Treasury transfers show source, destination and amount before confirmation; Cancel is initially focused, and political invalidation clears the review. Trade draws slot frames from the menu's positions and shows virtual coins separately from physical items. The trade header shows your wallet in gold, silver and copper on one line (hover for exact copper), and each side shows its coin total, or "Locked" during the countdown. NPC catalogues show five priced offers per page (with dimmed out-of-stock prices and stock tooltips), a lot stepper in the purchase or sale review, a repeat button after a successful trade, and a tabbed editor for operators (overview with Face me / Remove / attention alerts, identity, dialogue, catalogue with inverted-spread confirmation, escrow with Max buttons and live coin preview; see [NPCs](docs/npcs.md#editor)). City NPC charters open through **Economy → Markets → NPC Charters** in Nations (`npc_charter_state_v1` / `npc_charter_request_v1`). NPC pages use the `npc_page_v5` packet, and the editor uses `npc_editor_state_v1` and `npc_editor_request_v1`. Client and server need matching Economy builds: an older client cannot open NPC pages, the editor, or charters on a newer server.

Run native client checks with an approved artifact:

```sh
./gradlew runUiTest test build -Pnations_jar=/path/to/approved/regnum-nations-0.14.1.jar --no-daemon --console=plain
```

`runUiTest` uses a disposable `build/run/uiTest` directory and synthetic snapshots in EN/UK at 320×240, 640×360 and 1100×760. It checks layout, mode visibility, explicit submission, stale replies/reviews, permissions, charters and market command suggestions, and writes captures under `checks/captures/`. It does not perform transfers or validate escrow/crash recovery in multiplayer. Pure JUnit 5 unit tests in `src/test/java` run under `test` without launching Minecraft. Neither task changes the Nations compatibility lock.

`./gradlew runUiTest test build --no-daemon --console=plain` uses the approved
Nations artifact, checks native client layouts in both languages and runs required Fabric server
GameTests in `build/run/gameTest/world` only. Server regressions cover Nations
ownership/financial policies and revocation, transactional balance rollback,
transfer/overflow, player-NBT balance persistence, conversion/inventory-full
rejection and escrow persistence/recovery without duplicate returns. They do not
replace live multiplayer or process-crash recovery testing.

Preserve the wallet journal, receipts and market save when upgrading. The
static dungeon reward integration was retired with the World mailbox.

## Known limitations

- A committed market operation rewrites the whole market data file twice (journal, then install). With very large data sets this takes hundreds of milliseconds on the server thread (see "Rate limit and server load").

CI checks out the Regnum UI revision in `regnum_ui_commit`. Configure
`REGNUM_UI_READ_TOKEN` in Actions with read access scoped to the private
Regnum UI repository. Local builds use the sibling JAR or `-Pregnum_ui_jar=<jar>`.
