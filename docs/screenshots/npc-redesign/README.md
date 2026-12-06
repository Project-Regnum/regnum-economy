# NPC screens: before and after

Captures come from `runUiTest` (synthetic server pages, no live server) and are copied
from `build/run/uiTest/checks/captures/`. File names end with the language and the
window size: `compact` is 320×240, `mid` is 640×360 and `normal` is 1100×760 (GUI scale 2).

## Before (`main` at `6902d43`)

| Capture | What it shows |
| --- | --- |
| [welcome-uk-normal](before/welcome-uk-normal.png) | Conversation greeting |
| [offer-form-en-normal](before/offer-form-en-normal.png) | Held-item offer form (merchant) |
| [buyer-form-uk-normal](before/buyer-form-uk-normal.png) | Held-item offer form (buyer) |
| [shop-en-normal](before/shop-en-normal.png) · [shop-uk-compact](before/shop-uk-compact.png) | Merchant catalogue |
| [buyer-uk-compact](before/buyer-uk-compact.png) | Buyer catalogue |
| [purchase-review-en](before/purchase-review-en.png) · [sale-review-uk](before/sale-review-uk.png) | Lot review |

Problems seen in these captures and in the page code (`NpcInteractions`, `NpcScreen`):

- **Conversation.** There is no portrait and no city or affiliation line. The greeting sits
  at the top and about 60% of the folio is empty. Replies are a two-column grid of equally
  sized buttons, and **Close** is one of the grid cells, so the page reads like a context menu.
- **Bank and city pages** (not captured before) are one paragraph each: the bank prints the
  wallet as raw copper followed by the coin ratios, and the official prints
  `City / Owner / Kingdom` as text lines instead of labeled rows.
- **Configuration chain.** Changing the name takes four pages (Configure NPC → Name and
  appearance → Display name → field → Save). Each page holds one field. The appearance is
  chosen from five text buttons without a preview. The 240-character greeting is edited in a
  one-line field with no counter and no default shown.
- **Offer form.** Only the held item can be edited, so changing an existing offer means
  finding and holding the exact item again. Prices have no gold/silver/copper preview and
  nothing warns when the bid is above the ask. Most of the folio is empty and **Close** spans
  the whole bottom row.
- **Escrow pages.** Stock is managed one offer at a time through a five-per-page picker, and
  funds use a single amount field where **Deposit** and **Collect** act immediately, without a
  review.
- **Shop.** Long item names are cut ("Enchanted…") because the price may take half of the
  row; in Ukrainian at 320×240 the price itself is cut ("123з 45с 6…"). The "Купити ще"
  label touches its button frame. A disabled **Previous** keeps a full navigation slot. The
  shop header (coin icon, no portrait) does not match the conversation, so switching between
  them feels like two different screens.
- **Review.** The total line sits close to the bottom edge of its panel while a wide empty
  band remains below it.
