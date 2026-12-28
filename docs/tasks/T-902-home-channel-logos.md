# T-902: Channel logos on the home channel cards

Status: implemented, **not device tested**. Own build only. Asked for by the maintainer of the fork on 28 Dec 2026.

## Goal

The channel cards on Home show the logo again. The original replaces it with the last picture seen of the channel (T-105).

## Change

- `HomeParts.kt`, `ChannelNowCard`: always the logo (as on the classic home), in every row that uses this card.
- The help text of "Home screen" no longer mentions still pictures on the live cards (all languages).
- Unchanged: the big preview at the top (muted video, last picture until it plays; switch "Live preview on the home screen").

## Risks

None known. No stored data or key changes. No JVM test: only the drawing of the card changes.

## Test steps

1. Watch a channel for a minute, go back to Home: its card shows the logo, no picture and no LIVE badge on a picture.
2. A favorite channel still has its star; a channel without a logo shows its first three letters.
3. Focus a channel card: the big preview at the top works as before.
