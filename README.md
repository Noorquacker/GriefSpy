# GriefSpy

GriefSpy is a PaperMC plugin that watches what players build and break and flags griefing as it happens.
A trained model (gradient-boosted trees by default, logistic regression as an alternative) scores every active
player once a minute. When the score is high enough, GriefSpy posts a warning to a Discord webhook. When it is very
high, it can ban the player automatically.

- Paper **26.3**, Java **25**. CoreProtect is optional: if it is installed, GriefSpy uses it to find out who placed
  blocks from before GriefSpy was installed.
- All model work runs off the main thread. The main thread only copies a few fields out of each block event.

## Install

1. Build the plugin (`./gradlew build`, output `build/libs/GriefSpy-<version>.jar`) or download a release jar.
2. Put the jar in `plugins/` and restart the server. GriefSpy writes `plugins/GriefSpy/config.yml` and keeps its
   history in `plugins/GriefSpy/griefspy.db` (SQLite; Paper ships the driver).
3. Set `webhook.url` to a Discord webhook URL (Server Settings → Integrations → Webhooks), check `worlds:` and
   `bypass:`, then run `/griefspy reload`.
4. Optional for the first week: set `dry-run: true`. GriefSpy then warns and reports "would ban" but never bans.

## Commands and permissions

| Command | What it does |
|---|---|
| `/griefspy score <player>` | Shows the player's latest raw scores (both models, per world), their 5-minute smoothed scores, which thresholds the score crosses, and how many actions they made recently. Works for online and offline players with recent activity. |
| `/griefspy status` | Shows the active config, queue size, tracked players, scored windows, CoreProtect use and cache sizes. |
| `/griefspy reload` | Reloads `config.yml`. Changes to `storage.*` need a restart. |
| `/griefspy testwebhook [name]` | Sends a sample "[TEST] … is suspected of griefing" alert along the normal warn path (log, chat, webhook). It never bans anyone. |

Alias: `/gspy`. Permissions:

- `griefspy.admin` (default op): use `/griefspy`.
- `griefspy.bypass` (default op): never scored, warned or banned.
- `griefspy.notify` (default op): alerts are also shown in chat.

Ops have `griefspy.bypass` by default. Test with a non-op account, or negate the permission, e.g. with LuckPerms:
`/lp user <you> permission set griefspy.bypass false`.

## Configuration reference (`config.yml`)

| Key | Default | Meaning |
|---|---|---|
| `model` | `logreg` | `logreg` (logistic regression) or `xgb` (gradient-boosted trees). |
| `score` | `smoothed` | Which score the thresholds are compared with. `smoothed` is the mean of the player's window scores over the last 5 minutes. `raw` is the latest window score. |
| `thresholds.warn` | `default` | Number in [0, 1], or `default` for the `notify` value in `constants.json` for the chosen model and score mode. |
| `thresholds.ban` | `default` | Number in [0, 1], or `default` for the `action` value in `constants.json`. |
| `warn.enabled` | `true` | Post warnings. |
| `ban.enabled` | `true` | Ban automatically. If this is off, a ban-level score only warns. |
| `ban.command` | `ban {player} GriefSpy: automatic grief detection` | Command run as console. Placeholders: `{player}` `{uuid}` `{world}` `{score}` `{model}`. A leading `/` is allowed. |
| `cooldown-minutes` | `15` | Minimum minutes between two warnings for the same player, and separately between two bans. A warning never holds back a ban. |
| `dry-run` | `false` | Score, log and post as usual, but never run the ban command. The webhook then says "would have been auto-banned (dry-run)". |
| `debug` | `false` | Log every scored window (player, world, both models' raw scores, smoothed score, decision). |
| `worlds` | `["*"]` | Worlds to watch, case-insensitive. `*` means all worlds. Block changes in other worlds are ignored completely. |
| `bypass` | `[]` | Player names or UUIDs that are never scored. Their blocks still count as theirs when someone else breaks them. |
| `shared-blocks` | `[minecraft:dirt_path]` | Block types that anyone may break. Breaking someone else's block of these types counts as breaking a natural block. |
| `terraformers` | `[Noorquacker]` | Names or UUIDs. Terrain blocks these players placed (dirt, stone, sand, …) count as natural ground, and their terrain placements don't count as "someone else's build". Use this for staff who terraform with WorldEdit. |
| `webhook.url` | `""` | Discord webhook URL. If empty, alerts only go to the console (and to chat). |
| `webhook.username` | `GriefSpy` | Display name of the webhook messages. |
| `webhook.mention` | `""` | Text put in front of each message, e.g. `<@&roleid>` to ping a role. |
| `webhook.max-actions` | `10` | How many of the player's latest actions (with coordinates) each message lists. |
| `notify-in-game` | `true` | Also send alerts in chat to online players with `griefspy.notify`. |
| `coreprotect.enabled` | `true` | Use CoreProtect, if installed, to find who last changed a block GriefSpy never saw change. |
| `coreprotect.lookup-days` | `0` | How far back to look in CoreProtect, in days. `0` means all of its history. |
| `storage.file` | `griefspy.db` | SQLite file in `plugins/GriefSpy/`. |
| `storage.block-cache` | `500000` | Per-world in-memory cache of block history entries (about 40 bytes each). |
| `storage.cube-cache` | `100000` | Per-world in-memory cache of 16³-cube placement counts. |

The default `shared-blocks` and `terraformers` come from `constants.json`. A test checks that they match.

## How it works

**The model.** The model scores *windows*. A window is one player's direct block actions in one world over the last
10 minutes (`window_s` = 600). Windows end on a 60-second grid (`stride_s` = 60). A window is built only when the
player acted in the last minute, and it is scored only if it has at least 5 actions (`min_events`).

Each window gets 54 features. They cover how many blocks the player broke and placed. For each broken block they
record whose block it was (nobody's, the player's own, another player's, or changed by the environment), how old it
was, and whether the player put it back. They also cover whether the actions happened inside a 16×16×16 cube
(`cell` = 16) where other players have built, block categories (fluid, fire, explosive, colored, redstone, …), lava,
water, fire and TNT placements, how spread out the actions are, how varied the materials are, and the player's
history: account age, previous actions, active days, how often they broke other players' blocks before, and the
length of the current session (a new session starts after a 30-minute gap, `session_gap_s` = 1800).

Fraction features are pulled toward the training average with 10 pseudo-actions (`shrink_k` = 10), so a 5-action
window can't reach 100 % "broke someone else's block". A bucket of water or lava, and the blocks it washes away or
turns into cobblestone or obsidian, count as one action. The rule: within 30 s and within the same or a
neighbouring 8×8×8 cell as the player's previous fluid action, it counts as flow and is ignored.

Both models were trained on years of real LogBlock and CoreProtect logs from two survival worlds. Confirmed
griefers were labelled from bans and rollbacks. Synthetic griefs were mixed into real players' sessions. The
*smoothed* score is the mean of the player's window scores over the last 5 minutes (`smooth_s` = 300).

Default thresholds from `constants.json`, applied to the smoothed score:

| model | warn (`notify`) | ban (`action`) |
|---|---|---|
| logreg | 0.5072 | 0.9586 |
| xgb | 0.1637 | 0.4939 |

With `score: raw` the defaults are logreg 0.5556 / 0.9719 and xgb 0.1794 / 0.5709.

The thresholds were set on training players with out-of-fold predictions. With them, normal play crosses `warn`
in about 1 window per active player-hour and `ban` in about 0.1. On held-out real data, no normal player reached the
ban threshold. `docs/MODEL_SPEC.md` is the exact specification the plugin implements.

**Threads.** Event listeners run on the main thread at MONITOR priority and skip cancelled events. They put a small
record on a lock-free queue. Then a single `GriefSpy-worker` thread takes over:

- Every second it drains the queue and annotates each block change in the order it happened.
- 2 seconds after every full minute it scores all players with a window ending at that minute, using both models.
- It applies the thresholds and cooldowns.
- Every 10 seconds it writes history to SQLite.

Webhook posts use `java.net.http` asynchronously. Failures are logged, never thrown. Ban commands and chat messages
are handed back to the main thread. `/griefspy score` and `status` read snapshots the worker publishes each minute,
so commands never wait for the worker.

**Block history (the hard part).** To know whose block a player broke, GriefSpy needs the last change at every
coordinate. It keeps its own history in SQLite. Every change it sees in a watched world updates
`block_change(world, packed xyz) → (time, actor)`, one row per coordinate that ever changed. This includes:

- direct places and breaks, bucket fills and empties, and fire lit with flint and steel or fire charges
- the other halves of beds and doors, and trees grown with bone meal (recorded as the player's changes)
- non-player changes, recorded as `env`: fluid flow, fire spread, burning, explosions, pistons (both ends of each
  moved block), leaf decay, falling blocks, endermen and other entity block changes, natural tree growth, vine,
  mushroom and sculk spread, and cobblestone, stone, obsidian or basalt made by lava and water

Grass and mycelium spreading, crops growing, snow and ice are not recorded. LogBlock and CoreProtect don't log them
either, so the training data never contained them.

Two more tables hold the rest:

- `cube_place(world, cube, player) → count` counts *build placements* per 16³ cube (terrain placed by terraformers
  is not counted). This answers "did someone else build here?".
- `player` and `player_day` hold each player's history counters: first seen, action count, breaks of other
  players' blocks, active UTC days, and the current session.

Reads go through per-world LRU caches (fastutil). Writes are buffered and committed in one transaction every
10 seconds, or earlier during huge floods. The 10-minute window, the "did the player put it back" check and the
score history stay in memory.

**CoreProtect (optional).** A player may break a block that GriefSpy's own history doesn't know about, typically
one placed before GriefSpy was installed. If CoreProtect is enabled, GriefSpy asks it on the worker thread
(`blockLookup`) for the last non-rolled-back place or break before that moment. CoreProtect's `#water`, `#tnt`, …
users count as `env`. Each coordinate is looked up at most once, because the break itself is then recorded in
GriefSpy's own history.

## Limitations

- **History before installation.** Without CoreProtect, every block that existed before GriefSpy was installed
  counts as natural, so griefing old builds looks like mining until those builds get changed again. With
  CoreProtect, "who placed this block" is backfilled, but "did someone else build in this cube" (`others_here`)
  still only counts placements since installation. The detector is weakest in its first days on an existing world.
- **First seen** comes from the server's `getFirstPlayed()`, so account age is right for old players. The other
  history counters (previous actions, active days, earlier breaks of other players' blocks) start at zero on
  installation. Long-time players therefore look new for a while, which makes the model a little more suspicious
  of them.
- **What is a direct action.** Only block placements, block breaks, buckets and lighting fire with flint and steel
  or fire charges count. Blocks that drop because their support was broken (torches, rails, …), dispensers, TNT
  set off by a player, WorldEdit and similar plugins are not attributed to the player. Their block changes are
  either recorded as `env` or not seen at all. Players who grief only with TNT explosions show up only through the
  TNT they place, which is a strong feature. LogBlock and CoreProtect attributed some of these to players in the
  training data, so the plugin's view is slightly narrower than the model's.
- **Fluids.** In the training data CoreProtect attributed fluid spread to the player who poured it. Here spread is
  `env`. Fluid collapse ignores most of these events anyway.
- **Restarts.** Windows and smoothing are in memory, so the first minutes after a restart see a shorter window, and
  history counters may be off by the last ≤ 10 s before a crash.
- **Timing.** Each action is stamped with the server clock in whole seconds when its event fires. A main thread
  more than 2 s behind can push an action into the next minute's window.
- The model has never seen modded blocks or new block types. Unknown block names count as category `building`,
  not flammable.
- The model only suggests. Read the coordinates in the alert, and use `dry-run` until you trust it on your server.

## Development

```
./gradlew build      # compile, run the tests, produce build/libs/GriefSpy-<version>.jar
./gradlew test
```

JDK 25 is required; Gradle finds it as a toolchain. The model files in `src/main/resources/model/` are exported by
the training pipeline and are read-only here.

Tests:

- `ModelGoldenTest`: both models reproduce `p_logreg` and `p_xgb` for all 852 golden windows (≤ 1e-5).
- `FeatureGoldenTest`: replaying each `events_*.json.gz` through the window and feature code reproduces
  `windows_final`: the same window ends and features within 1e-6. It runs once in strict order and once with
  5 s of lag before scoring.
- Focused tests for fluid collapse, owner annotation and overrides (on the real SQLite store), smoothing,
  thresholds, cooldowns, bypass, worlds, config parsing, and the webhook against a local HTTP server.
- An engine test runs a scripted grief end to end with the default thresholds.

### Spec decisions

`docs/MODEL_SPEC.md` leaves a few points open. They were resolved like this:

- Flow events (fluid collapse) are dropped from every feature and counter. In the block history they still count
  as the player's own change of that block, because it really was their bucket.
- `rebuilt_at`: the next change of any kind at the coordinate, including `env`, decides. If it is the player's own
  change, the block counts as put back.
- The terraformer override applies whenever the last change was by a terraformer, also when the breaking player is
  that terraformer. "Self" changes to "natural".
- The fluid-collapse cells include the world. `last[cell]` is checked before the event's own update.
- Thresholds are inclusive: score ≥ threshold. When a player has windows in several worlds in the same minute,
  the highest raw score is used in `raw` mode, and the alert names that window's world.
- `first_seen` is the earlier of the server's `getFirstPlayed()` and GriefSpy's own first record.
