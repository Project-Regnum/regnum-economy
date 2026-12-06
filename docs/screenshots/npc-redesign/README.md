# NPC screens: before and after

Captures come from `runUiTest` (synthetic server pages, no live server) and are copied
from `build/run/uiTest/checks/captures/`. File names end with the language and the
window size: `mid` is 640×360 and `normal` is 1100×760 at GUI scale 2. `compact` is 320×240
for the conversation (`talk`, `bank`, `city`) and `editor` captures, and 1100×760 at the
automatic GUI scale (4, about 275×190 logical pixels) for the shop and buyer captures.
`long` captures use a 58-character name, a long city, long dialogue and, where it applies,
eight replies or nine offers.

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

## After (`feat/npc-presets-and-ui`)

| Capture | What it shows |
| --- | --- |
| [welcome-uk-normal](after/welcome-uk-normal.png) · [talk-en-compact](after/talk-en-compact.png) | Conversation: portrait, role and affiliation, speech box, numbered replies |
| [talk-long-en-compact](after/talk-long-en-compact.png) · [talk-long-uk-mid](after/talk-long-uk-mid.png) | Long name, city and text, eight replies |
| [bank-en-normal](after/bank-en-normal.png) · [city-en-compact](after/city-en-compact.png) | Labeled information rows |
| [shop-en-normal](after/shop-en-normal.png) · [shop-uk-compact](after/shop-uk-compact.png) | Merchant catalogue |
| [buyer-uk-compact](after/buyer-uk-compact.png) | Buyer catalogue |
| [purchase-review-en](after/purchase-review-en.png) · [sale-review-uk](after/sale-review-uk.png) | Lot review |
| [editor-overview-en-normal](after/editor-overview-en-normal.png) | Editor: overview |
| [editor-identity-unsaved-en-mid](after/editor-identity-unsaved-en-mid.png) · [editor-identity-uk-normal](after/editor-identity-uk-normal.png) | Editor: identity and presets, with unsaved changes |
| [editor-dialogue-long-uk-compact](after/editor-dialogue-long-uk-compact.png) | Editor: dialogue, defaults shown as placeholders |
| [editor-catalogue-en-normal](after/editor-catalogue-en-normal.png) · [editor-catalogue-long-uk-mid](after/editor-catalogue-long-uk-mid.png) · [editor-catalogue-buyer-en-compact](after/editor-catalogue-buyer-en-compact.png) | Editor: catalogue |
| [editor-escrow-uk-normal](after/editor-escrow-uk-normal.png) · [editor-escrow-long-en-compact](after/editor-escrow-long-en-compact.png) | Editor: escrow |

What changed, problem by problem:

- **Conversation.** A framed portrait (the live model when the entity is loaded on the client,
  otherwise the skin's face) sits beside the role, the affiliation line and a ruled speech
  box that grows with its text. Replies are one column of numbered rows, read top to bottom
  and chosen with 1–8; the recommended one is gold. **Back** and **Close** are icons in the
  title banner.
- **Bank and city pages** show labeled rows: the account in gold, silver and copper (exact
  copper on hover), the exchange rate, and city, owner and kingdom.
- **Configuration chain** is replaced by one editor with tabs. The name, role title and
  skin (with a face preview) sit on one tab; both dialogue texts are multi-line boxes with a
  character counter and the default as a placeholder. Changes are saved together.
- **Offer form.** Offers are listed and edited in place by ID, so the item no longer has to
  be held. A warning appears when an offer buys above its sale price. Adding the held item
  is one button.
- **Escrow** shows funds and the stock of any offer on one tab. Every deposit and
  collection is reviewed in a confirmation first.
- **Shop.** The list takes half of a wide folio and long prices yield to the name. The
  footer only has page buttons when there are several pages; **Back** and **Close** moved to
  the banner, like the conversation. The heading carries the NPC's face.
- **Review.** The panel has a little more room under the totals.

Still open:

- The editor's catalogue tab leaves empty space on large screens.
- The portrait is the skin's face in these captures: the live model needs a loaded entity,
  which the offline checks do not have. Check it in game (see the
  [manual checklist](../../manual-testing.md)).
- Vanilla's multi-line box shows the dialogue placeholder only while the box is empty and
  unfocused.
