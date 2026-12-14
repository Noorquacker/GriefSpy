# GriefSpy model spec (what the plugin must compute)

Files in `src/main/resources/model/` (exported by the training pipeline; treat as read-only inputs):
`features.json` (input order), `model_logreg.json`, `model_xgb.json`, `priors.json`, `materials.json`,
`constants.json` (all numbers below; read them from there, don't hard-code). Golden test data in
`src/test/resources/golden/` (see the end). All times are unix seconds.

## 1. Events
The detector looks only at **direct actions of players** in a world:
- **place**: a block placed (BlockPlaceEvent; bucket emptied → place `water`/`lava`; flint and steel / fire charge
  lighting a block → place `fire`; TNT is an ordinary place). `block` = the new block.
- **break**: a block removed by a player (BlockBreakEvent; bucket filled → break of the fluid). `block` = the old block.
Block names are namespaced ids (`minecraft:oak_planks`). Category and flammable come from `materials.json`
(unknown names: category `building`, flammable false). Categories: fluid, fire, explosive, colored, redstone, utility,
light, plant, wood, terrain, building, air.

**Fluid collapse.** Some events are `flow` and are ignored by every feature (window and history):
candidates are fluid events (place or break of a block in `fluid_collapse.fluids`), places of a block in
`fluid_collapse.products`, and breaks of a block whose category is in `fluid_collapse.washable_categories`.
Per player, keep `last[cell]` = time of their most recent *fluid* event in each cell `(x//8, y//8, z//8)`
(floor division). A candidate is `flow` if any of the 27 cells around its own cell (incl. itself) has
`last >= ts - 30`. Only fluid events update `last`. Everything else is a direct event.

## 2. Per-event annotation (needs the history of each block coordinate)
For each direct event of player P at coordinate c and time ts:
- `owner` (breaks only; places don't use it): who made the last change at c before ts —
  `natural` if nothing is known (world generation), `env` if it was a non-player (fluid flow, fire spread, explosion,
  plant growth …), `self` if it was P, `other` otherwise. Overrides: a break of a block in `default_shared_blocks`
  (config `shared-blocks`, default `minecraft:dirt_path`) that would be `other` is `natural`; a break of a
  `terrain`-category block whose last change was by a player in `default_terraformers` (config `terraformers`) is
  `natural`.
- `owner_age_s` = ts − time of that last change (−1 if natural/unknown).
- `victim` = the other player (only for owner = other).
- `rebuilt_at` = time of the next change at c if that next change is by P (else +∞). Only used as `rebuilt_at < wend`,
  so online it simply means "P has already put something back at c before the window end".
- `others_here` = number of *build placements* in the same 16×16×16 cube `(x//16, y//16, z//16)` made by players
  other than P at or before ts. Build placements = places by players, excluding terrain-category places by
  terraformers. Only `others_here > 0` is used ("near someone else's build").

## 3. Windows
Scoring happens on a 60 s grid (`stride_s`): at each `wend` that is a multiple of 60, for every (player, world) with
≥ 1 direct event in `[wend − 60, wend)`. The window is the player's direct events in that world in
`[wend − 600, wend)` (`window_s`); skip it if it has < 5 events (`min_events`).

Counts over the window (brk = breaks, plc = places, oth = breaks with owner = other):
`n, n_break, n_place, break_natural, break_self, break_other(=oth), break_env, break_other_rebuilt (oth with
rebuilt_at < wend), break_other_flammable, break_other_colored (oth with category colored), break_near_others
(brk with others_here>0), place_near_others (plc with others_here>0), lava_src (plc of minecraft:lava),
water_src (plc of minecraft:water), fluid_near_others (plc of category fluid with others_here>0), fire_place
(plc of category fire), fire_near_others, explosive_place (plc of category explosive), place_<cat>, break_<cat>`
for every category in `constants.categories`, and `log_age_other` = Σ over oth of ln(1 + max(owner_age_s,0)/3600).

**Fractions** `num/den` are shrunk: `(num + K·prior[name]) / (den + K)` with K = `shrink_k` (10) and the prior from
`priors.json`. Every feature named in `priors.json` is such a fraction:

| feature | num | den |
|---|---|---|
| frac_break | n_break | n |
| frac_break_natural / _self / _other / _env | break_natural / … | n_break |
| frac_other_rebuilt / _flammable / _colored | break_other_rebuilt / … | break_other |
| frac_break_near_others | break_near_others | n_break |
| frac_place_near_others | place_near_others | n_place |
| place_frac_<cat> | place_<cat> | n_place |
| break_frac_<cat> | break_<cat> | n_break |

Other window features (ln = natural log):
- `log_n` = ln(1+n); `active_min` = (last ts − first ts)/60; `rate_per_min` = n / (active_min + 1)
- `log_break_other` = ln(1+break_other); `mean_log_age_other_h` = log_age_other / max(break_other,1)
- `n_victims` = number of distinct victims
- `log_lava_src, log_water_src, log_fluid_near_others, log_fire_place, log_fire_near_others, log_explosive_place`
  = ln(1+count)
- `place_entropy` = Shannon entropy (natural log) of the distribution of placed block names (0 if no places)
- `n_mats` = number of distinct block names over all events (place: new block, break: old block)
- `log_extent_xz` = ln(1 + max(xmax−xmin, zmax−zmin)); `log_extent_y` = ln(1 + ymax−ymin)
- `log_spread_xz` = ln(1 + sqrt(sd(x)² + sd(z)²)), sample standard deviations (ddof 1; 0 if one event)

History features (all worlds, direct events only; ws = wend − 600):
- `log_account_age_h` = ln(1 + max(ws − first_seen, 0)/3600); first_seen = first time the server saw the player
  (`OfflinePlayer#getFirstPlayed`, or the plugin's own record)
- `log_prior_events` = ln(1 + number of P's direct events with ts < ws)
- `prior_active_days` = number of distinct UTC days (ts // 86400) with a direct event that are < ws // 86400
- `prior_frac_break_other` = (P's breaks with owner = other and ts < ws) / max(prior events, 1) — NOT shrunk
- `session_min` = (wend − start of P's session containing wend)/60; sessions = runs of direct events with gaps
  ≤ 1800 s (`session_gap_s`)

## 4. Models
Input vector = features in the order of `features.json`.
- **logreg**: z_i = (x_i − mean_i) / scale_i; p = σ(intercept + Σ coef_i z_i).
- **xgb**: for each tree start at node 0; while `left[node] != -1` go to `left` if `(float) x[feature[node]] <
  (float) threshold[node]` else `right`; add `leaf[node]` (= `threshold[node]` array) at the leaf.
  p = σ(base_margin + Σ leaves). Compare in float32 exactly like that.
- **Smoothed score** (used for alerts by default): mean of the player's raw scores (all worlds) of windows with
  wend in `(wend − 300, wend]` (`smooth_s`).
- Default thresholds (`constants.thresholds.<model>.smooth`): `notify` → warn, `action` → ban. They were set on
  training players (out-of-fold) so that normal play crosses notify in ~1 alert window per active player-hour and
  action in ~0.1; on the held-out real data no normal player crossed the action threshold.

## 5. Golden tests
- `windows.jsonl.gz`: one JSON per line `{player, world, wend, y, x: [final feature vector], p_logreg, p_xgb}` for
  852 real held-out windows. Both models must reproduce p within 1e-5.
- `events_<player>.json.gz`: `{player, first_seen, events: [{ts, world, x,y,z, action, block, category, flammable,
  owner, owner_age_s, victim, rebuilt_at, others_here}], windows_raw: [... features before shrink plus _n_/_d_
  helper columns], windows_final: [{world, wend, <features in model order>}]}`. `events` are the player's full
  direct-event history (already annotated, flow removed). Feeding them through the window/feature code must reproduce
  `windows_final` (1e-6), including which wends exist. Players (pseudonymized, as are the worlds world_a/world_b):
  player_08 (griefs at the start), player_14 (lava griefer), player_09 (tiny grief visit), player_02 and player_16
  (benign).
