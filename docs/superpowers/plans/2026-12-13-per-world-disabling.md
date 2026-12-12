# Per-World Disabling Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let admins disable Slimefun items, whole addons, and four kinds of Slimefun effects per world via short lists in `world-settings/<world>.yml`, pause placed machines of disabled items, and reload without a restart.

**Architecture:** Parse each world file into an immutable `WorldSettings` snapshot held in a `ConcurrentHashMap` inside the existing `PerWorldSettingsService`; reload swaps snapshots atomically, so async tasks (ticker, armor, radiation) read without locks. Effect sources and `TickerTask` ask the service; a new `/sf worlds reload` sub-command calls `reload()`.

**Tech Stack:** Java (main source level 16, tests 21), Paper API, dough `Config`, JUnit 5 + MockBukkit 3.133.2, Maven.

**Spec:** `docs/superpowers/specs/2026-12-13-per-world-disabling-design.md`

## Global Constraints

- Branch `per-world-disabling` (on top of `sql-blockstorage`); work in `C:/zapzaf-studios-project/Slimefun4-sql`.
- File keys exactly: `enabled` (boolean, default `true`), `disabled-items`, `disabled-addons`, `disabled-effects` (string lists, default empty).
- Effect names exactly: `RADIATION`, `ARMOR_EFFECTS`, `TALISMANS`, `CONSUMABLE_EFFECTS`.
- Command `/sf worlds reload`; permission `slimefun.command.worlds`, `default: op`.
- Item IDs matched upper case; addon names and effect names case-insensitive.
- Unknown item IDs / addon names / effect names: one WARNING per world per load, otherwise ignored.
- Existing world files keep working: legacy `<addon>.<ITEM_ID>: false` and `<addon>.enabled: false` still disable. Existing files are never stripped of lines; only missing list keys are added (empty).
- New world files contain only the four keys (no per-item dump).
- Existing public methods of `PerWorldSettingsService` and `SlimefunItem` keep signatures and meaning; `isAddonEnabled` is fixed to return `true` unless the world is off or the addon is listed/legacy-disabled.
- Settings must be safe to read from async threads (TickerTask, armor/radiation tasks) while a reload runs.
- Disabled effects stop silently — no chat/action-bar message for the disabled effect.
- Paused machines: no change to their stored block data or inventory.
- Unit tests must never write into the real `plugins/Slimefun/world-settings/` folder of the repo (MockBukkit data folder only) and output must be pristine.
- Commit messages end with a blank line + `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- Reload while async tasks read settings: a read during `reload()` sees either the old or the new snapshot, never a half-built one, and never throws. (Task 2 test `reloadSwapsSnapshotAtomically`.)
- A world created/loaded after startup (Multiverse): its file is created with only the four keys and it is fully enabled. (Task 2 test `newWorldFileHasOnlyListKeys`.)
- A legacy file containing thousands of `<addon>.<ID>: true` lines: nothing becomes disabled, and the lines are still there after load/save. (Task 1 `legacyAllTrueDisablesNothing`, Task 2 `legacyLinesSurviveLoadAndSave`.)
- An item disabled then re-enabled via reload: its placed machine resumes ticking with its data unchanged. (Task 5 `pausedMachineResumesAfterReEnable`.)
- An effect disabled in world A does not affect a player standing in world B. (Tasks 3 and 4: each effect test uses two worlds.)

---

### Task 1: `SlimefunEffect` and `WorldSettings` parsing

**Files:**
- Create: `src/main/java/io/github/thebusybiscuit/slimefun4/api/worlds/SlimefunEffect.java`
- Create: `src/main/java/io/github/thebusybiscuit/slimefun4/core/services/worlds/WorldSettings.java`
- Test: `src/test/java/io/github/thebusybiscuit/slimefun4/core/services/worlds/TestWorldSettings.java`

**Interfaces:**
- Produces:
  - `public enum SlimefunEffect { RADIATION, ARMOR_EFFECTS, TALISMANS, CONSUMABLE_EFFECTS; static Optional<SlimefunEffect> parse(String name) }` (case-insensitive, trims).
  - `public final class WorldSettings` (immutable): `static WorldSettings fromConfig(Config config, String worldName, Collection<SlimefunItem> items, Logger logger)`, `static WorldSettings allEnabled()`, `boolean isWorldEnabled()`, `boolean isItemDisabled(SlimefunItem item)` (by ID list, addon list, or legacy lines), `boolean isAddonDisabled(String addonName)`, `boolean isEffectDisabled(SlimefunEffect effect)`, `Set<String> getDisabledItemIds()` (unmodifiable, upper case, includes legacy-disabled IDs).
  - `fromConfig` adds missing list keys as empty and the `enabled: true` default via `config.setDefaultValue`; it does NOT write per-item defaults and does NOT save (Task 2 saves).
  - Addon name of an item = `item.getAddon().getName()`; legacy line key = `<addon lower case>.<ITEM_ID>`, legacy addon key = `<addon lower case>.enabled`.

- [ ] **Step 1: Write failing tests** (dough `Config` over a `@TempDir` file; MockBukkit for registered items — reuse existing test helpers that register test `SlimefunItem`s, e.g. `TestUtilities.mockSlimefunItem`)
  - `listsDisableItemsAddonsAndEffects` — `disabled-items: [jetpack]`, `disabled-addons: [Slimefun]`, `disabled-effects: [radiation, Talismans]` → JETPACK disabled, every Slimefun item disabled, `isEffectDisabled(RADIATION)` and `(TALISMANS)` true, `(ARMOR_EFFECTS)` false.
  - `legacyFalseLinesStillDisable` — `slimefun.TEST_ITEM: false` → disabled; `slimefun.enabled: false` → all items of that addon disabled and `isAddonDisabled("Slimefun")` true.
  - `legacyAllTrueDisablesNothing` — every registered item as `<addon>.<ID>: true` → `getDisabledItemIds()` empty, no addon disabled.
  - `unknownNamesWarnOnceAndAreIgnored` — `disabled-items: [NOPE]`, `disabled-effects: [LASERS]`, `disabled-addons: [Ghost]` → capturing handler on the logger records exactly 3 WARNINGs naming the world; nothing disabled.
  - `worldOffDisablesEverything` — `enabled: false` → `isWorldEnabled()` false.
  - `missingKeysGetEmptyDefaults` — empty file → after `fromConfig`, config contains the four keys with `true`/empty lists.

- [ ] **Step 2: Run** `mvn test -Dtest=TestWorldSettings` → compilation failure.
- [ ] **Step 3: Implement** both classes.
- [ ] **Step 4: Run** `mvn test -Dtest=TestWorldSettings` → 6 tests pass.
- [ ] **Step 5: Commit** `feat(worlds): parse per-world disabled items, addons and effects`.

---

### Task 2: Thread-safe `PerWorldSettingsService` with reload

**Files:**
- Modify: `src/main/java/io/github/thebusybiscuit/slimefun4/core/services/PerWorldSettingsService.java`
- Test: `src/test/java/io/github/thebusybiscuit/slimefun4/core/services/TestPerWorldSettingsService.java`

**Interfaces:**
- Consumes: Task 1 `WorldSettings`, `SlimefunEffect`.
- Produces (existing signatures unchanged): `load(Iterable<World>)`, `load(World)`, `isEnabled(World, SlimefunItem)`, `setEnabled(World, SlimefunItem, boolean)`, `setEnabled(World, boolean)`, `isWorldEnabled(World)`, `isAddonEnabled(World, SlimefunAddon)` (fixed), `save(World)`. New: `boolean isEffectEnabled(World world, SlimefunEffect effect)` (false if world off), `int reload()` (re-reads every `Bukkit.getWorlds()` file, returns count).
- State: `ConcurrentHashMap<UUID, WorldSettings>`; every change (load, reload, `setEnabled`) builds a new `WorldSettings` and `put`s it. Remove `disabledItems`, `disabledAddons`, `disabledWorlds` fields.
- New files: written with only the four keys (header comment kept, rewritten to describe the lists). Existing files: saved only when a list key was missing. Never save during unit tests (keep the existing `MinecraftVersion.UNIT_TEST` guard), except that tests exercising file content use a world whose file the test inspects via the service's config path — expose package-private `File getFile(World)` for that.
- `save(World)`: writes `disabled-items` (sorted) and `enabled`; for each legacy `<addon>.<ID>` line already present, sets it to match current state.

- [ ] **Step 1: Write failing tests** (MockBukkit worlds `world_a`, `world_b`)
  - `isEffectEnabledFollowsList` — `world_a` lists `ARMOR_EFFECTS` → false in `world_a`, true in `world_b`.
  - `isAddonEnabledIsFixed` — no lists → `isAddonEnabled(world, Slimefun)` true; `disabled-addons: [slimefun]` → false.
  - `setEnabledThenSaveRoundTrips` — `setEnabled(world, item, false)`, `save`, `reload()` → still disabled; `disabled-items` contains the ID.
  - `reloadPicksUpFileEdits` — edit the file's `disabled-items` on disk, `reload()` returns ≥ 2 and the item is now disabled.
  - `reloadSwapsSnapshotAtomically` — reader thread calls `isEnabled`/`isEffectEnabled` in a loop while main thread calls `reload()` 50×; no exception, every result is either the old or the new answer.
  - `newWorldFileHasOnlyListKeys` — load a fresh world with saving enabled for the test → file keys are exactly `enabled`, `disabled-items`, `disabled-addons`, `disabled-effects`.
  - `legacyLinesSurviveLoadAndSave` — file with `slimefun.TEST_ITEM: true` lines → after load + `save` the lines are still present.
- [ ] **Step 2: Run** `mvn test -Dtest=TestPerWorldSettingsService` → failures.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `mvn test -Dtest=TestPerWorldSettingsService,TestWorldSettings` → all pass; then `mvn test -Dtest='Test*Listener,TestSlimefunItem*'` → no regressions (existing `isDisabledIn`/`canUse` users).
- [ ] **Step 5: Commit** `feat(worlds): thread-safe per-world settings with effects and reload`.

---

### Task 3: Radiation and armor effects respect the world

**Files:**
- Modify: `src/main/java/io/github/thebusybiscuit/slimefun4/implementation/tasks/armor/RadiationTask.java`
- Modify: `.../tasks/armor/SlimefunArmorTask.java`, `.../tasks/armor/SolarHelmetTask.java`, `.../tasks/armor/RainbowArmorTask.java`
- Test: `src/test/java/io/github/thebusybiscuit/slimefun4/implementation/tasks/armor/TestWorldEffectToggles.java`

**Interfaces:**
- Consumes: `Slimefun.getWorldSettingsService().isEffectEnabled(World, SlimefunEffect)`.
- RADIATION off in the player's world: behave like the existing "protected" branch of `onPlayerTick` (no new exposure, no symptoms, no radiation message/action bar, existing exposure decays by 1 per tick).
- ARMOR_EFFECTS off: `SlimefunArmorTask` applies no potion effects, `SolarHelmetTask` charges nothing, `RainbowArmorTask` doesn't recolor. Check once per player per tick, before iterating armor.

- [ ] **Step 1: Write failing tests** (call `onPlayerTick` directly; MockBukkit players in `world_a` (effect off) and `world_b` (on))
  - `radiationOffMeansNoExposure` — player holding a radioactive item in `world_a`: exposure stays 0 after 3 ticks; same item in `world_b`: exposure > 0.
  - `radiationOffDecaysExistingExposure` — exposure 5 in `world_a` → 4 after one tick.
  - `armorEffectsOffAppliesNoPotionEffects` — player wearing a Slimefun armor piece with potion effects: `world_a` → no active effects; `world_b` → has them.
- [ ] **Step 2: Run** `mvn test -Dtest=TestWorldEffectToggles` → failures.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `mvn test -Dtest=TestWorldEffectToggles` → pass.
- [ ] **Step 5: Commit** `feat(worlds): per-world radiation and armor effect toggles`.

---

### Task 4: Talismans and consumable effects respect the world

**Files:**
- Modify: `src/main/java/io/github/thebusybiscuit/slimefun4/implementation/items/magical/talismans/Talisman.java`
- Modify: every class in `implementation/items/food/` and `implementation/items/medical/` that calls `addPotionEffect`, `removePotionEffect`, `setHealth`, `setFireTicks` or clears effects for the consumer, and `implementation/listeners/CoolerListener.java`
- Test: `src/test/java/io/github/thebusybiscuit/slimefun4/implementation/items/TestWorldConsumableToggles.java`

**Interfaces:**
- TALISMANS off: `Talisman.trigger(...)` returns `false` before any activation (talisman not consumed, event untouched, no message).
- CONSUMABLE_EFFECTS off:
  - `ItemConsumptionHandler` items (eaten via `PlayerItemConsumeEvent`): the vanilla eat still happens; the Slimefun extra effects are skipped.
  - `ItemUseHandler` items (MagicSugar, Bandage, Splint, …): nothing happens and the item is not consumed.
  - `CoolerListener`: does not auto-feed juices.
  - One shared check: add `static boolean areConsumableEffectsEnabled(Player p)` to a small helper used by all of them (place it in `implementation/items/food/` as package-visible is not reachable from medical — make it `public final class ConsumableEffects` in `implementation/items/` with that one static method).

- [ ] **Step 1: Write failing tests** (worlds `world_a` off / `world_b` on)
  - `talismanDoesNotTriggerWhenDisabled` — a talisman that triggers on an event: `world_a` → `trigger` false and talisman still in inventory; `world_b` → true.
  - `juiceGivesNoEffectWhenDisabled` — consume a Juice: `world_a` → no potion effect; `world_b` → effect present.
  - `bandageNotUsedWhenDisabled` — right-click Bandage at low health in `world_a` → health unchanged and item amount unchanged.
  - `coolerDoesNotFeedWhenDisabled` — CoolerListener hunger event in `world_a` → juice untouched.
- [ ] **Step 2: Run** `mvn test -Dtest=TestWorldConsumableToggles` → failures.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `mvn test -Dtest='TestWorldConsumableToggles,Test*Talisman*,TestCoolerListener'` → pass.
- [ ] **Step 5: Commit** `feat(worlds): per-world talisman and consumable effect toggles`.

---

### Task 5: Paused machines, `/sf worlds reload`, docs

**Files:**
- Modify: `src/main/java/io/github/thebusybiscuit/slimefun4/implementation/tasks/TickerTask.java` (`tickLocation`)
- Create: `src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/subcommands/WorldsCommand.java`
- Modify: `.../core/commands/subcommands/SlimefunSubCommands.java`, `src/main/resources/plugin.yml`, `src/main/resources/languages/en/messages.yml`, `FORK_CHANGELOG.md`
- Test: `src/test/java/io/github/thebusybiscuit/slimefun4/core/commands/TestWorldsCommand.java`, `src/test/java/io/github/thebusybiscuit/slimefun4/implementation/tasks/TestPausedMachines.java`

**Interfaces:**
- `tickLocation`: if `item.isDisabledIn(l.getWorld())` (or the world is off), return without ticking and without touching data.
- `WorldsCommand` (package-private, like `ChargeCommand`): name `worlds`, not hidden; `/sf worlds reload` → permission check `slimefun.command.worlds` (else `messages.no-permission`), calls `reload()`, sends `commands.worlds.reloaded` with `%worlds%` replaced by the count; any other/missing argument → `commands.worlds.usage`. Description key `commands.worlds.description`.
- messages.yml (en) under `commands:`:
  ```yaml
  worlds:
    description: Reloads the per-world Slimefun settings
    usage: '&cUsage: /sf worlds reload'
    reloaded: '&aReloaded Slimefun settings for %worlds% worlds'
  ```
- plugin.yml: `slimefun.command.worlds: { description: Allows you to do /sf worlds reload, default: op }` in the existing style.
- FORK_CHANGELOG: new entry `v4.9-fork.12 (13 Dec 2026)` above fork.11 (and in the table of contents): the four keys with an example, the four effects and what still happens, paused machines, the addon fix, the command + permission, "old per-item lines keep working".

- [ ] **Step 1: Write failing tests**
  - `pausedMachineDoesNotTick` — a ticking test block in a world where its item is disabled: ticker not called after a `TickerTask` run; stored data unchanged.
  - `pausedMachineResumesAfterReEnable` — re-enable via `setEnabled(world, item, true)` → ticks again; data equals the original.
  - `reloadRequiresPermission` — player without permission → `messages.no-permission`, `reload()` not called.
  - `reloadReportsWorldCount` — op → message contains the number of loaded worlds.
  - `missingArgumentShowsUsage`.
- [ ] **Step 2: Run** `mvn test -Dtest=TestPausedMachines,TestWorldsCommand` → failures.
- [ ] **Step 3: Implement** code, messages, plugin.yml, changelog.
- [ ] **Step 4: Run** `mvn test -Dtest='TestPausedMachines,TestWorldsCommand,TestPerWorldSettingsService,TestWorldSettings,TestWorldEffectToggles,TestWorldConsumableToggles'` → all pass; then `mvn clean package -P minecraft-26 -DskipTests` → BUILD SUCCESS.
- [ ] **Step 5: Commit** `feat(worlds): pause disabled machines and add /sf worlds reload`.
