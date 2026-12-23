# Deal screen preview

A private, read-only page that sorts open deals by five basic money checks. It is off by default. Set
`DEAL_SCREEN_PREVIEW_ENABLED=true` and open `/api/radar/deal-screen` in a signed-in browser. Email never uses it.

It reads what the bot already stores. It adds no table, query, source, schedule or AI call.

| Check | Clear | Warning |
| --- | --- | --- |
| Recent cash | Never, because the bot stores only year-end cash | Year-end cash is zero, or would last under 6 more months at last year's loss |
| Accountant's doubt | Never, because it is not read | Never |
| Debt | Short- and long-term debt below year-end cash | Debt equal to or above cash |
| Revenue | Above zero and higher than the year before | Zero, equal or lower |
| Losses | A profit, or a smaller loss than the year before | Equal or larger loss |

Anything else is unknown, and unknown never counts as clear.

- **Fewest warning signs:** at least 4 clear, including the first two. Stored data cannot reach this group.
- **Has warning signs:** at least 3 known, sorted by the number clear. Ties are listed by name, then id. A deal with no
  warnings can be here, because the first two checks are still unknown.
- **Not enough information:** fewer than 3 known. Listed by name, not ranked.

Closed deals, other industries and rejected company matches are left out and counted.

Figures are not used when:

- the year ended over 18 months ago or, if no year-end is stored, the filing is over 12 months old;
- their date is unknown;
- cash, debt or revenue is negative, or profit is exactly zero or larger than revenue;
- the newest filing with figures omits them and only an older filing has them.

The 6, 12 and 18 month limits are judgment, not tested predictors. The checks do not predict returns.
