# Manual two-player test checklist

GameTests cover the server logic with mock players, and `runUiTest` checks screen layouts with synthetic data. The checks below need two real clients (A and B) on a dedicated server running this build, with Regnum Nations and, where noted, Regnum Auth. Use a disposable world. **Back up any real world first: older Economy builds cannot read market data version 4.**

Before you start, record `/economy balance A` and `/economy balance B`, and after each section compare the balances with `/economy history <player>`.

## Death penalty (1.1)
1. Give B 1,000 copper. B opens the inventory and holds an item on the cursor. A kills B.
   Expect: B loses 100, A gains 100, and the cursor item lies with B's death drops.
2. A holds an item on the cursor while killing B. Expect: B is charged at death, A sees "you will receive…", and A is paid within about a second of putting the item down.
3. A logs out right after the kill, before being paid. Restart the server. A logs back in. Expect: A is paid exactly once (`/economy history A` shows `death_penalty_settle` once).

## Market limits, expiry, moderation and fee (1.2, 4.3)
1. Set `/gamerule regnumEconomyMarketOrdersPerPlayer 2`. A posts three offers. Expect: the third is refused and A keeps the items.
2. Set `/gamerule regnumEconomyMarketListingFee 10`. Expect: the market screen and the chat listing show the fee; posting takes 10 copper, and the ledger shows `listing_fee`.
3. A city official (B) removes A's offer from the screen (**Remove**). Expect: A, if online, gets a notice; the items wait in A's claim at that market, and B receives nothing.
4. Optional: set `/gamerule regnumEconomyMarketOrderExpiryDays 1` and change the server clock, or wait. Open the market. Expect: expired offers move to the owner's claim.

## Market screen (6)
1. Right-click a registered market. Expect: the screen opens on all offers; `/market` commands still work.
2. A sells 12 emeralds at 40 each from the screen. While B's screen is open on the old list, A cancels the offer. B presses **Buy**. Expect: "The market changed…" and no copper moves.
3. B buys 2 of a fresh offer and immediately presses **Buy** again. Expect: each press is one purchase; a slow server reply shows "Waiting for the server…" and the button stays disabled.
4. Walk more than 5 blocks away with the screen open and press **Buy**. Expect: the action is refused and the screen says to move closer.
5. **Collect** delivers waiting goods and coins; with a full inventory it reports the problem and keeps the claim.
6. Repeat steps 1–5 with the Ukrainian language and with GUI scale "Auto" on a small window (320×240 logical).

## Pending claims and notifications (4.1)
1. B buys from A's offer while A is online. Expect: A gets a sale notice.
2. A logs out, B buys again, A logs back in (and signs in with Regnum Auth). Expect: one summary line after sign-in. `/market pending` lists the market with items and copper.

## Trade requests (4.2)
1. A runs `/trade B`. B runs `/decline trade`. Expect: both are told; `/accept trade` then fails for B.
2. A runs `/trade B`, then `/cancel trade`. Expect: both are told.

## NPC screens (5)
1. Browse a merchant with more than 5 offers: pages of 5 with prices. Hover for the full item tooltip and exact copper.
2. Buy 3 lots with **+**. Expect: one purchase of 3 lots; **Buy again** opens the review and still needs **Confirm**.
3. While A reviews 3 lots, B (operator) changes the price. A confirms. Expect: refused as changed, no assets move.
4. As the operator, open **Configure NPC → Edit held-item offer**: separate fields; **Save** updates the offer. **Stock and funds**: deposit and collect funds and stock; check with `/economy npc info`.
5. `/kill` an NPC with escrow, then run `/economy npc list`. Expect: the record is listed as not loaded, and `settle` returns everything.

## Admin and ledger (3)
1. `/economy take B 50` with B holding a cursor item. Expect: refused. Then without the cursor item: B loses 50.
2. `/economy history B` on a busy server: the server keeps ticking while the history loads.
3. Stop the server while a trade completes (kill the process). Restart. Expect: no duplicated ledger lines for that transaction and balances matching the history.
