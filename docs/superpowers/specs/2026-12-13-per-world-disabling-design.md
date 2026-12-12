# Per-World Disabling of Slimefun Items and Effects — Design

Date: 13 Dec 2026 · Branch: `per-world-disabling` (built on top of `sql-blockstorage`, because both touch `TickerTask`)

## Intent

Server admins want full control, world by world, over which Slimefun items and which Slimefun effects work.
Typical use: a spawn/lobby or resource world where certain items are too strong, too laggy, or harmful
(radiation), while the survival world keeps everything.

## What exists today

`plugins/Slimefun/world-settings/<world>.yml` (`PerWorldSettingsService`) already lets an admin set every item to
`true`/`false` per world and switch the whole world off with `enabled: false`. A disabled item is hidden from the
guide, can't be used or placed, and its armor effects stop. Gaps: already-placed machines keep running; radiation,
talismans and food/medical buffs ignore the world; the files list every item of every addon (thousands of lines);
the "disable whole addon" switch is broken (it is keyed to Slimefun itself, and `isAddonEnabled` returns the wrong
answer); changes need a restart.

## Decisions (from the admin's answers)

- Effects that can be switched off per world: **radiation, armor effects, talismans, food & medical buffs** — all four.
- Machines of a disabled item already placed in that world are **paused**: they stay, stop ticking, and resume when
  re-enabled. Nothing is deleted.
- Configuration lives in **short lists in each world's `world-settings/<world>.yml`**; the old per-item `true/false`
  lines keep working.
- A **reload command** applies changes without a restart.

## Approaches considered

1. **Extend `PerWorldSettingsService` and its files (chosen).** Existing servers keep working, every existing check
   (`isDisabledIn`, `canUse`) picks up the new lists for free, and addons that already call the service need nothing.
2. A new, separate per-world system in `config.yml`. Rejected: the admin chose per-world files, and two systems
   answering "is this item allowed here?" would disagree.
3. Only fix the existing files (no lists, no effects). Rejected: doesn't cover effects or paused machines.

## Design

### File format (`plugins/Slimefun/world-settings/<world>.yml`)

```yaml
enabled: true
disabled-items: []        # Slimefun item IDs, e.g. [JETPACK, NUCLEAR_REACTOR]
disabled-addons: []       # addon plugin names, e.g. [ExoticGarden]
disabled-effects: []      # any of: RADIATION, ARMOR_EFFECTS, TALISMANS, CONSUMABLE_EFFECTS
```

- An item is disabled in a world if it is in `disabled-items`, its addon is in `disabled-addons`, or an existing
  legacy line `<addon>.<ITEM_ID>: false` / `<addon>.enabled: false` says so. The lists are the documented way.
- New files are written with just the four keys above (no more per-item dump). Existing files are left as they are;
  missing list keys are added empty.
- Unknown item IDs, addon names or effect names log one warning per world on load and are ignored.
- Matching is case-insensitive for addon and effect names; item IDs are matched as upper case.

### Effects

| Key | What stops in that world | What still happens |
|---|---|---|
| `RADIATION` | Radiation exposure, damage and symptoms from radioactive items | Items can still be carried |
| `ARMOR_EFFECTS` | Potion effects from Slimefun armor (goggles, boots, hazmat, solar helmet charging, rainbow armor) | Armor can be worn as normal armor |
| `TALISMANS` | Talismans trigger and are not consumed | Talismans stay in the inventory |
| `CONSUMABLE_EFFECTS` | Potion effects / healing from Slimefun food, juices, medicine, bandages, splints, cooler auto-feed | Vanilla food value |

Effects stop silently (no chat message each tick). The world of the player decides.

### Paused machines

`TickerTask` skips a location whose Slimefun item is disabled in that world (`isDisabledIn`). Its data and inventory
stay untouched and it resumes on re-enable. Breaking it still works and drops it as today.

### Addon switch fix

`disabled-addons` (and the legacy `<addon>.enabled: false`) disables every item of that addon in that world.
`isAddonEnabled(world, addon)` returns `true` unless the world is off or the addon is listed.

### Reload command

`/sf worlds reload` re-reads every loaded world's file; permission `slimefun.command.worlds` (default: op).
Replies with how many worlds were reloaded and any warnings. Changes take effect on the next check/tick.

### API

`PerWorldSettingsService` gains `isEffectEnabled(World, SlimefunEffect)` and `reload()`. New enum
`SlimefunEffect { RADIATION, ARMOR_EFFECTS, TALISMANS, CONSUMABLE_EFFECTS }`. Existing public methods keep their
signatures and meaning.

## Goals / non-goals

- Goals: everything above; existing world-settings files keep working; no addon breakage.
- Non-goals: disabling effects of addon items (addons can call `isEffectEnabled` themselves); per-region
  (WorldGuard) control; a GUI editor.
- Anti-goals: deleting or altering stored block data of paused machines; per-tick log or chat spam.

## Left to the builder

Exact hook points per effect, message wording (in the language files), tests (MockBukkit), changelog entry
v4.9-fork.12.
