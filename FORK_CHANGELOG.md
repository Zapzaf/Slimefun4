# Fork Changelog

This file lists everything this fork changes compared to the upstream
[Slimefun4](https://github.com/Slimefun/Slimefun4) `experimental` branch (base commit `5374034c8`).
The upstream history is kept in [CHANGELOG.md](CHANGELOG.md), which this fork leaves untouched.

- [v4.9-fork.14 (16 Dec 2026)](#v49-fork14-16-dec-2026)
- [v4.9-fork.13 (16 Dec 2026)](#v49-fork13-16-dec-2026)
- [v4.9-fork.12 (13 Dec 2026)](#v49-fork12-13-dec-2026)
- [v4.9-fork.11 (12 Dec 2026)](#v49-fork11-12-dec-2026)
  - [Operational notes for server admins](#operational-notes-for-server-admins)
- [v4.9-fork.10 (6 Dec 2026)](#v49-fork10-6-dec-2026)
- [v4.9-fork.9 (19 Nov 2026)](#v49-fork9-19-nov-2026)
- [v4.9-fork.8 (19 Nov 2026)](#v49-fork8-19-nov-2026)
- [v4.9-fork.7 (17 Nov 2026)](#v49-fork7-17-nov-2026)
- [v4.9-fork.6 (17 Nov 2026)](#v49-fork6-17-nov-2026)
- [v4.9-fork.5 (16 Nov 2026)](#v49-fork5-16-nov-2026)
- [v4.9-fork.4 (14 Nov 2026)](#v49-fork4-14-nov-2026)
- [v4.9-fork.3 (14 Nov 2026)](#v49-fork3-14-nov-2026)
- [v4.9-fork.2 (14 Nov 2026)](#v49-fork2-14-nov-2026)
- [v4.9-fork.1 (12 Nov 2026)](#v49-fork1-12-nov-2026)
  - [Minecraft 26.3 support](#minecraft-263-support)
  - [Bug fixes from the upstream issue tracker](#bug-fixes-from-the-upstream-issue-tracker)
  - [Build and test changes](#build-and-test-changes)
  - [Known issues](#known-issues)
  - [Which jar to use](#which-jar-to-use)

## v4.9-fork.14 (16 Dec 2026)

#### Changes
* Slimefun no longer creates a settings file for every world in `world-settings/`. Since `worlds.yml` decides in which
  worlds Slimefun works, a per-world file is only needed to block specific items, addons or effects in one world. So
  new worlds, e.g. every dungeon instance, no longer leave an empty file behind
  * Existing files keep working and are no longer rewritten when they are loaded
  * Files that only contain the three empty lists can be deleted
  * To block something in one world, create `world-settings/<world>.yml` yourself, e.g.:

    ```yaml
    disabled-items: [JETPACK]
    disabled-effects: [RADIATION]
    ```

    Then run `/sf worlds reload`

#### Tests
* `TestPerWorldSettingsService`: no file is created for new worlds, and existing files are not rewritten on load

## v4.9-fork.13 (16 Dec 2026)

#### Changes
* New file `plugins/Slimefun/world-settings/worlds.yml` decides in which worlds Slimefun works at all. It is created
  on the first start of this version with this content, plus the `whitelist-items` list described below:

  ```yaml
  whitelist:
    enable: true
    worlds:
      - world
      - world_nether
      - world_end

  blacklist:
    enable: false
    worlds:
      - disabled_world
  ```

  * `whitelist.enable: true`: Slimefun only works in the listed worlds. The blacklist is then ignored
  * `blacklist.enable: true` (only used if the whitelist is off): Slimefun works in every world except the listed ones
  * Both off: Slimefun works in every world
  * World names are not case-sensitive. `/sf worlds reload` re-reads this file too. The console shows the active mode
    and its worlds on startup and after a reload
* New `whitelist-items` list in `worlds.yml`: Slimefun item IDs that keep working, including their effects and
  abilities, in worlds where Slimefun is off, e.g. dungeon instance worlds such as `worlddungeon_1`,
  `worlddungeon_2`, ... that are not on the whitelist. The new file lists Slimefun's food and medical items:
  `BEEF_JERKY`, `MONSTER_JERKY`, `DIET_COOKIE`, `FORTUNE_COOKIE`, all juices, `COOLER`, `RAG`, `BANDAGE`, `SPLINT`,
  `MEDICINE` and `VITAMINS`
  * Whitelisted items can be used and placed, keep their food and medical effects (including the Cooler's
    auto-feeding), talismans trigger, and armor keeps its potion effects. All other Slimefun items stay off there
  * A world's own `disabled-items`, `disabled-addons` and `disabled-effects` still apply to whitelisted items
  * Item IDs are not case-sensitive. Unknown IDs are reported once in the console on startup and after
    `/sf worlds reload`. Vanilla item names (e.g. `COOKED_BEEF`, `GOLDEN_APPLE`) are accepted without a warning, but
    have no effect: Slimefun never blocks vanilla items, so they always work
* **Upgrade note:** with the default file, every world other than `world`, `world_nether` and `world_end` loses
  Slimefun on the first start. Edit `worlds.yml` and run `/sf worlds reload` if you have other worlds
* In a world where Slimefun is off: Slimefun items, tools (e.g. the Wind Staff), the guide and all effects do not work,
  and placed machines pause with their data kept. Slimefun tools still work as plain vanilla tools: vanilla
  enchantments and item properties such as Unbreaking and Unbreakable are never affected
* Warnings in the console:
  * both modes are enabled (the blacklist is ignored);
  * the whitelist is enabled but empty (Slimefun is then off everywhere);
  * an `enable` value is not `true` or `false` (that mode is treated as off);
  * the file can't be read (Slimefun then works in every world, so a broken file never switches it off)
* The per-world files (`world-settings/<world>.yml`) no longer have their own `enabled` switch. New files only contain
  `disabled-items`, `disabled-addons` and `disabled-effects`, which still apply inside the worlds that `worlds.yml`
  allows. An existing `enabled: true` line is ignored. An existing `enabled: false` line still switches the world
  off and logs a warning asking you to move the world to `worlds.yml`
* The settings file of a world that is named `worlds` is now `world-settings/worlds.world.yml`, so it doesn't clash
  with `worlds.yml`

#### Fixes
* Soulbound now works in every world. Before, soulbound items were dropped on death in a world where Slimefun or the
  soulbound item was disabled. Now soulbound items are only dropped if the Soulbound Rune or the soulbound item is
  disabled globally in `Items.yml`. Making a new soulbound item with the Soulbound Rune still needs the rune to be
  allowed in that world

#### Tests
* `TestWorldsFile`, plus new cases in `TestPerWorldSettingsService`, `TestWorldSettings`, `TestWorldConsumableToggles`,
  `TestSoulboundItem` and `TestSoulboundListener`

## v4.9-fork.12 (13 Dec 2026)

#### Changes
* Per-world disabling: each world's file `plugins/Slimefun/world-settings/<world>.yml` now has four short keys. A new
  world file (also for worlds created later, e.g. by Multiverse) contains only these:

  ```yaml
  enabled: true                  # false switches Slimefun off in this world
  disabled-items: [JETPACK, NUCLEAR_REACTOR]
  disabled-addons: [ExoticGarden]
  disabled-effects: [RADIATION, TALISMANS]
  ```

  * `enabled` (default `true`): `false` disables everything of Slimefun in this world
  * `disabled-items` (default empty): Slimefun item IDs (not case-sensitive in the file, IDs are upper case)
  * `disabled-addons` (default empty): addon names (not case-sensitive); every item of that addon is disabled
  * `disabled-effects` (default empty): any of `RADIATION`, `ARMOR_EFFECTS`, `TALISMANS`, `CONSUMABLE_EFFECTS`
* Disabled items are hidden from the Slimefun Guide, cannot be used or placed in that world, and machines that are
  already placed are paused (see below)
* Disabled effects stop silently, with no message to the player, and only in that world. Players in other worlds are
  not affected:
  * `RADIATION`: no radiation exposure, damage or symptoms from radioactive items. Items can still be carried
  * `ARMOR_EFFECTS`: no potion effects from Slimefun armor (goggles, boots, hazmat, solar helmet charging, rainbow
    armor). The armor can still be worn as normal armor
  * `TALISMANS`: talismans do not trigger and are not used up. They stay in the inventory
  * `CONSUMABLE_EFFECTS`: no potion effects or healing from Slimefun food, juices, medicine, bandages, splints and the
    Cooler's auto-feeding. Food keeps its vanilla food value
* Paused machines: a placed machine or generator of an item that is disabled in its world does not tick. Its block
  data, energy and inventory are not changed or deleted. When the item is enabled again, the machine continues where
  it stopped. Machines of an item that is disabled globally (in `Items.yml`) now pause the same way
* Fixed disabling a whole addon: `disabled-addons` (or the old `<addon>.enabled: false` line) now disables every item
  of that addon in that world. Before, this switch did not work for addons
* New command `/sf worlds reload` (permission `slimefun.command.worlds`, default op): re-reads all world files
  without a restart and tells you for how many worlds it did that. Changes to the files only apply after this command
  (or a restart)
* Old files keep working: the previous per-item lines (`<addon>.<ITEM_ID>: false` and `<addon>.enabled: false`) still
  disable what they say. Lines are never removed from your files, only the missing list keys are added (empty), and
  `true` lines disable nothing
* Mistakes are reported once per world and load as a warning in the console: unknown item IDs, addon names or effect
  names are ignored. A value in `enabled` that is not `true` or `false` (e.g. a typo like `fasle`) logs a warning and
  keeps the world switched on, so a typo can not disable Slimefun in a world

#### Tests
* `TestPausedMachines`, `TestWorldsCommand`, `TestPerWorldSettingsService`, `TestWorldSettings`,
  `TestWorldEffectToggles` and `TestWorldConsumableToggles`

## v4.9-fork.11 (12 Dec 2026)

#### Changes
* Slimefun block data is now saved in a database instead of the old `.sfb`, `.sfi` and `.sfc` files. This covers block
  IDs and their data (owner, energy charge, ...), machine inventories, universal inventories and chunk data (e.g.
  GEO resources). The default is SQLite, a single file at `data-storage/Slimefun/blocks.db`. MySQL can be used instead
* Changes are written in the background: placing, breaking and moving blocks and inventory changes within about a
  second, frequent updates such as energy charge every 15 seconds, and everything that is left on shutdown. A crash
  loses at most these last seconds, instead of everything since the last auto-save. A failed write (e.g. a short MySQL
  outage) is kept and tried again, never dropped
* New `storage` section in `config.yml`. Configs without it use the defaults:
  * `storage.type`: `sqlite` (default) or `mysql`
  * `storage.flush-interval-seconds` (default `15`): how often energy charge and similar updates are written
  * `storage.structural-flush-delay-ms` (default `1000`): how soon placed, broken and moved blocks and inventory
    changes are written
  * `storage.sqlite.file` (default `data-storage/Slimefun/blocks.db`)
  * `storage.mysql.host`, `port`, `database`, `username`, `password`, `table-prefix` (default `sf_`; only letters,
    digits and `_`, at most 32 characters), `use-ssl`, `pool-size` and `connection-timeout-ms`
* The SQLite and MySQL drivers are downloaded by the server on the first start (`libraries` in `plugin.yml`), so that
  start needs internet access
* If the database can't be opened on startup (or the table prefix is invalid), Slimefun logs the error and disables
  itself, so no block data is lost
* Existing block files are imported automatically on the first start, once. Afterwards the folders `stored-blocks`,
  `stored-inventories`, `universal-inventories` and `stored-chunks` are renamed to
  `<name>.legacy-backup-<timestamp>`; they are never deleted. A corrupt file or entry is skipped with a warning, the
  rest is still imported. The console shows `Legacy migration finished: X blocks, Y inventories, Z universal
  inventories, W chunks (N entries skipped)`. Slimefun no longer creates these folders on startup
* Backups (`options.backup-data`): with SQLite, `data-storage/Slimefun/block-backups/<date>.zip` now contains
  `blocks.db`, a consistent copy of the database made while it is open. With MySQL no backup is made (an info
  message says so): back up the database with your MySQL tools. The 20 newest backups are kept; before, the
  cleanup could delete newer backups instead of the oldest
* The auto-save (`options.auto-save-delay-in-minutes`) now also writes all unsaved machine inventories, without
  database work on the main thread

#### Fixes
* Fixed Slimefun blocks no longer working (and turning into vanilla blocks after a restart) in a world that was
  unloaded and loaded again quickly, e.g. by Multiverse. The world was still registered with its old, unloaded data,
  so it kept that, and the next ticker run then removed it completely
* A world unload that another plugin cancels no longer unregisters the world's Slimefun blocks
* Shutdown now waits up to 5 seconds for a running ticker cycle, then applies all queued block moves and removals
  (e.g. moving androids) before saving. If the cycle doesn't finish in time, a warning is logged and they are applied
  anyway. All unsaved inventories are saved on shutdown
* Shutdown no longer hangs if a database write never returns: Slimefun gives up after a timeout and logs (SEVERE) how
  many changes could not be saved
* Block moves and removals that were queued for a world that is unloaded before the next ticker run are kept until
  the world is loaded again, instead of failing the whole ticker run
* Chunk data (e.g. GEO resources) is now loaded together with its world. For a world whose Slimefun data is not
  loaded, reading chunk data returns nothing and setting it is refused with a warning, so it can never replace the
  stored data of that chunk
* If a world's Slimefun data can't be read from the database when the world loads (after a few quick retries), the
  world is not registered and a SEVERE message names it: its Slimefun blocks don't work, and changes to their blocks,
  inventories and chunk data are refused, so the stored data stays untouched. Slimefun tries again the next time the
  world loads, at most once every 60 seconds

#### Tests
* `TestSqlDialectAndConfig`, `TestInventorySerializer`, `TestSqlBlockStorageBackend`, `TestBlockStorageWriteQueue`,
  `TestLegacyBlockStorageMigrator` and `TestBlockStoragePersistence`: the database, the write queue (including a
  stuck write during shutdown), the import of legacy files, restarts, world unload and reload, the ticker shutdown,
  the auto-save and the backup zip

### Operational notes for server admins
1. Before installing this version, make a backup of `data-storage/Slimefun/`
2. On the first start, check the console for `Connecting to the SQLITE block storage...` (or `MYSQL`), then
   `Migrating legacy Slimefun block storage to SQL...` and `Legacy migration finished: ...`, and check that the old
   folders were renamed to `*.legacy-backup-<timestamp>`
3. To use MySQL, set `storage.type: mysql` and the credentials before the first start of this version: the import
   only runs once, into the database that is configured then. To switch later, copy the 5 tables (`sf_blocks`,
   `sf_block_inventories`, `sf_universal_inventories`, `sf_chunks`, `sf_metadata`, with your table prefix) from the
   SQLite file to MySQL
4. Emergency rollback: stop the server, put the previous Slimefun jar back, and rename the `*.legacy-backup-<timestamp>`
   folders back to `stored-blocks`, `stored-inventories`, `universal-inventories` and `stored-chunks`. Changes made
   since the update are only in the database, so they are lost

## v4.9-fork.10 (6 Dec 2026)

#### Fixes
* Ancient Pedestal: items placed on a pedestal now come back exactly as they went down. Before, the pedestal
  wiped the item's lore, so custom enchantments shown in lore disappeared, and Magical/Ender Lumps lost their
  "Tier: I" line and no longer stacked with other lumps of the same ID. The same exact item is used for altar
  recipes and dropped when the pedestal is broken.
* Items that were already on a pedestal before this update, or already lost their lore, are not repaired.

## v4.9-fork.9 (19 Nov 2026)

#### Additions
* New option `options.disabled-items` in `config.yml`: a list of Slimefun item IDs that are turned off, the same as
  `enabled: false` in `Items.yml`. A listed item can't be crafted, is hidden from the guide, and copies players
  already have do nothing when used. Changes need a restart.
* `KNOWLEDGE_TOME` (Tome of Knowledge Sharing) is on that list by default, so players can't copy all of another
  player's researches. Existing configs get the option on the next start. Use `disabled-items: []` to turn it back on.

## v4.9-fork.8 (19 Nov 2026)

#### Additions
* New option `options.disabled-block-placement` in `config.yml`: a list of Slimefun item IDs that players and
  Block Placers can't place, for blocks that cost too much performance. The items still work otherwise (crafting,
  recipes, as ingredients), blocks placed before stay, and players with the new permission `slimefun.place.bypass`
  (nobody by default, not even operators) can still place them. Players get the message `messages.placement-disabled`
* By default it lists the cargo network, which the Networks addon replaces: `CARGO_MANAGER` (Network Controller),
  `CARGO_NODE` (Network Bridge), `CARGO_NODE_INPUT` (Network Grabber, Vanilla Grabber, Network Importer),
  `CARGO_NODE_OUTPUT` and `CARGO_NODE_OUTPUT_ADVANCED` (Network Pusher, Vanilla Pusher, Network Exporter).
  `REACTOR_ACCESS_PORT` stays placeable, since reactors only take items through it, also from Networks pushers.
  The cargo items can still be crafted, because Networks uses them in its recipes. A config that already has the
  option keeps its own list

#### Changes
* The chat prefix is now `SF » message` (`&a&lSF &7» `) instead of `Slimefun 4> message`. Configs that still have
  the old default prefix are switched on startup; a customised prefix is kept

#### Tests
* `TestDisabledBlockPlacement`: listed blocks are refused, others place, the bypass permission, an empty list,
  Block Placers, and the default list
* `TestChatPrefix`: the default prefix, and that messages read `SF » message`

## v4.9-fork.7 (17 Nov 2026)

#### Fixes
* Fixed Slimefun asking Mojang for every contributor skin on each restart, which got servers rate-limited
  (HTTP 429, "Attempted to refresh skin cache"). `GitHubTask` ignored the skins already saved in
  `cache/github/skins.yml`; it now uses them and only looks up skins it doesn't have yet. Retries no longer pile
  up: only one later run is scheduled at a time

#### Tests
* `TestGitHubTask`: a skin saved by an earlier run is used without a request (the old code made 2)

## v4.9-fork.6 (17 Nov 2026)

#### Fixes
* Fixed Slimefun blocks turning into vanilla blocks after being broken and placed again in the same spot many times.
  The energy network ticks asynchronously and still wrote charge to a machine the player had just broken. When that
  write ran at the same moment the player placed a new block there, it could replace the new block's data with data
  that had no `id`, so the block acted like a vanilla block. `BlockStorage#addBlockInfo` now gets or creates the
  data in one atomic step, and `BlockInfoConfig` uses a `ConcurrentHashMap` because it is shared between threads
* Fixed a capacitor placed where one was just broken getting the old capacitor's charge. `EnergyNetComponent`
  (`setCharge`, `addCharge`, `removeCharge`) no longer writes charge to a spot that holds no Slimefun block
* Fixed "Attempted to refresh skin cache ... Do not cast to com.destroystokyo.paper.profile.PlayerProfile" on 26.3.
  Contributor skins are now read with the Bukkit `PlayerProfile` API. When Mojang rate-limits the lookup (HTTP 429),
  Slimefun now logs "likely rate-limited (HTTP 429)" and waits before trying again
* Removed a duplicate `dough-api` dependency from `pom.xml`

#### Tests
* `TestBlockStorageRace`: places a block and writes energy to the same spot at the same instant 20,000 times.
  Before the fix 32 blocks lost their id; now none do
* `TestVersionedPlayerHead`: skins of fetched profiles, and profiles without textures (rate-limited)

## v4.9-fork.5 (16 Nov 2026)

#### Changes
* Cargo output nodes can now insert fuel into Programmable Androids. Upstream Slimefun blocks all cargo
  access to androids. Cargo only fills the fuel slot, and only with fuel that android's tier can burn
  (solid fuel for tier 1, liquid for tier 2, nuclear for tier 3). Cargo still cannot take items out of an android

#### Fixes
* Fixed an Android duplication exploit. When an android moved, its old spot was air right away, but its data
  only moved at the end of the ticker cycle. A player who placed a block into that spot in between triggered the
  "ghost block" fix (#2636), which dropped a free android item and deleted the data. The android at its new spot
  then lost its script and fuel and stopped moving. `BlockListener` now ignores spots whose data is about to be
  moved, using the new `TickerTask#isMovedSoon(Location)`

#### Tests
* Added `TestAndroidRefuel`, which checks refuelling from an Android Interface (Fuel), refuelling through the
  "Pull fuel" script instruction, and cargo insertion into the fuel slot. All 6 tests pass on the 1.21 test server
* Added `TestAndroidMove`, which checks that a moved android keeps its data and fuel, and that placing a block
  into the spot it just left does not drop an android item. Both tests pass on the 1.21 test server, and the
  duplication test fails without the fix

## v4.9-fork.4 (14 Nov 2026)

#### Fixes
* Enhanced Furnaces (including the Carbonado Edged Furnace) were very slow on 26.3 and ran at about vanilla speed.
  Their speed is now applied through `FurnaceStartSmeltEvent`: each item's total cook time is divided by the
  furnace's speed, so a Carbonado Edged Furnace smelts an item in 10 ticks instead of 200.
  The old method, which pushed the furnace's progress forward every 10 ticks, is only used on 1.16

#### Additions
* Added `EnhancedFurnaceCookTimeListener`, `EnhancedFurnace#getCookTime(int)` and
  `EnhancedFurnace#isStartSmeltEventSupported()`

#### Known issues
* The new furnace speed has not been tested on a live 26.3 server yet
* Fortune on Enhanced Furnaces was also reported as not working on 26.3. It passes its tests on 1.21,
  and this release does not change it

## v4.9-fork.3 (14 Nov 2026)

#### Tests
* Added `TestEnhancedFurnaceListener`, which checks the speed, fuel efficiency and fortune of Enhanced Furnaces
  using the Carbonado Edged Furnace's values (speed 20, efficiency 10, fortune 3). All 9 tests pass on the
  1.21 test server

#### Known issues
* Carbonado Edged Furnace speed and fortune were reported as not working on a 26.3 server.
  This is not fixed yet: the furnace logic passes its tests on 1.21 and no cause has been found for 26.3

## v4.9-fork.2 (14 Nov 2026)

#### Fixes
* Fixed `[dough: items] Failed to detect items nbt methods ... UnknownServerVersionException` on 26.3.
  The bundled dough library could not parse version strings such as `26.3.build.2658-stable`, so vanilla
  item names showed as `unknown` (machine inventory titles, locked items in the guide, Ancient Pedestal labels)
* This fork now ships its own copy of dough's `MinecraftVersion`, which reads the leading
  `<major>.<minor>[.<patch>]` numbers. Dough's original class is excluded from the shaded jar in `pom.xml`

## v4.9-fork.1 (12 Nov 2026)

### Minecraft 26.3 support

Minecraft switched to year-based version numbers (`26.1`, `26.2`, `26.3`), and Paper 26.x needs Java 25.
Slimefun now runs on Paper 26.3. On 1.16–1.21 servers it behaves exactly as before: every 26.x change
only takes effect when the server runs 26.3 or newer.

#### Additions
* Added `MinecraftVersion.MINECRAFT_26_3`
* Slimefun now reads year-based versions such as `(MC: 26.3)` and `26.3.build.249-stable`
  (`MinecraftVersion#parseVersion` and `MinecraftVersion#of`)
* Added the 26.3 biome list (`dappled_forest`, `pale_garden`, `sulfur_caves` are new)
* Added `VersionedAttribute.MAX_HEALTH`, which works with both `MAX_HEALTH` (26.x) and `GENERIC_MAX_HEALTH` (1.21)
* Added `VersionedPlayerHead`, which creates custom heads through the Bukkit `PlayerProfile` API on 26.3+

#### Changes
* Slimefun no longer uses PaperLib to detect the Minecraft version. PaperLib reads 26.x as "version 0",
  which made Slimefun run in its oldest compatibility mode
* The "wrong version of Minecraft" warning now shows the server's real version string
* Bandages, Splints, Medical Supplies and the Vampire Blade use `VersionedAttribute.MAX_HEALTH`
* Armor stands (holograms, pedestals) now detect the version themselves instead of asking PaperLib
* All custom heads (items, androids, capacitors, the debug fish, contributor heads in the credits menu)
  now go through `VersionedPlayerHead`. Heads keep the same UUID and name as before, so existing heads
  still stack with new ones
* `HeadTexture#getAsSkin()` is now deprecated, because it still crashes on 26.x

#### Fixes
* Fixed Slimefun failing to enable on Paper 26.3 with
  `IncompatibleClassChangeError: CustomGameProfile cannot inherit from final class GameProfile`,
  which made every `/sf` command report "plugin is disabled"
* Fixed Slimefun running in its oldest compatibility mode on 26.x, because PaperLib could not read the version
* Fixed contributor skin lookups ignoring Mojang's rate limit (HTTP 429) on 26.3. Slimefun now waits
  5 minutes, as it does on 1.21, instead of continuing to send requests

### Bug fixes from the upstream issue tracker

* Fixed [#4326](https://github.com/Slimefun/Slimefun4/issues/4326): Piglin barter drops always favoured
  the same items. They are now shuffled on every barter
* Fixed [#4272](https://github.com/Slimefun/Slimefun4/issues/4272): `/sf give` created stacks of 99.
  Items are now given in normal stack sizes (64, 16 or 1)
* Fixed [#4333](https://github.com/Slimefun/Slimefun4/issues/4333): the Auto Drier (and every other
  machine using the default recipe lookup) still crafted items disabled in `Items.yml`. These recipes
  are now skipped and hidden from the guide
* Fixed [#4304](https://github.com/Slimefun/Slimefun4/issues/4304): the Pickaxe of Vein Mining applied
  the Fortune amount rolled for the mined block to every other block in the vein
  (for example, mining lapis next to diamond ore gave stacks of diamonds)
* Fixed [#4268](https://github.com/Slimefun/Slimefun4/issues/4268): breaking a machine while it was
  processing deleted the item inside. It now drops exactly what was taken from the input slots
* Fixed [#4260](https://github.com/Slimefun/Slimefun4/issues/4260): items placed into the GPS Control
  Panel or Geo-Scanner menus (for example with the number keys) were lost. These menus, and the
  Teleporter, Hologram Projector and Elevator editor menus, no longer accept items
* Fixed [#3931](https://github.com/Slimefun/Slimefun4/issues/3931): Rainbow Armor recolored normal or
  custom leather armor that was swapped in right after taking it off

### Build and test changes

* Added the Maven profile `minecraft-26`, which builds against Paper API `26.3.build.249-stable`:
  `mvn clean package -P minecraft-26`. It skips unit tests, since MockBukkit has no 3.x release for 26.3
* Added the property `paper.api.version`, so the build can be compiled against any Paper API version
* Updated Mockito from 5.15.2 to 5.24.0 and JaCoCo from 0.8.12 to 0.8.14, so the tests run on Java 25
* Added tests for:
  * year-based version parsing
  * `VersionedAttribute` and `VersionedPlayerHead`
  * the 26.3 biome map
  * `/sf give` stack splitting
  * the machine changes (consumed inputs, disabled outputs)
  * Rainbow Armor
* Result: 1843 tests, 0 failures, 7 skipped (the 7 skips were already in upstream)

### Known issues

* ~~On 26.3, startup logs `[dough: items] Failed to detect items nbt methods ... UnknownServerVersionException`~~
  (fixed in v4.9-fork.2)
* 26.1 and 26.2 are reported as unsupported, because only the 26.3 API was checked
* The unit tests still run against the 1.21 test server (MockBukkit). The 26.3 build is only checked
  by compiling it and by running it on a real server
* [#3010](https://github.com/Slimefun/Slimefun4/issues/3010) (a disabled Hologram Projector keeps its
  hologram) is not fixed yet
* None of the upstream bug fixes have been tested on a live server yet

### Which jar to use

| Server | Build command | Jar |
|---|---|---|
| Paper 26.3 | `mvn clean package -P minecraft-26` | `target/Slimefun v4.9-UNOFFICIAL.jar` |
| Paper / Spigot 1.16–1.21 | `mvn clean package` | `target/Slimefun v4.9-UNOFFICIAL.jar` |

Both builds write a jar with the same name. Copy it right after running the build for your server.
