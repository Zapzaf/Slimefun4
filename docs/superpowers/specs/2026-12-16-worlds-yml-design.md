# worlds.yml: whitelist / blacklist of Slimefun worlds (short design)

## Why
The server owner wants one file that says in which worlds Slimefun works at all, instead of an `enabled` switch
inside every per-world file (the two `enabled` lines confused them). Vanilla item behaviour and Soulbound must never
be affected by world restrictions.

## File
`plugins/Slimefun/world-settings/worlds.yml`. Created on first start with exactly the owner's example (decided by the owner):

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

## Rules
- Whitelist on: Slimefun works only in the listed worlds. The blacklist is ignored, even if it is also on.
- Whitelist off, blacklist on: Slimefun works in every world except the listed ones.
- Both off: Slimefun works in every world.
- World names match case-insensitively.
- On startup and after `/sf worlds reload`, the console logs the active mode and its world list. Warnings:
  - when the whitelist is on but empty;
  - when both modes are on (blacklist ignored);
  - when the file can't be read. Then both modes are treated as off, so a broken file never switches Slimefun off.
- A world switched off by worlds.yml behaves exactly like a world switched off before:
  - no Slimefun items, tools, guide or effects;
  - placed machines pause, with their data kept.
- `/sf worlds reload` re-reads worlds.yml together with the per-world files.

## Per-world files (decided by the owner: worlds.yml is the only on/off switch)
- New per-world files contain only `disabled-items`, `disabled-addons` and `disabled-effects`. Slimefun no longer
  writes or adds `enabled` to them.
- In an existing file, `enabled: true` is ignored and left in place.
- In an existing file, `enabled: false` still switches the world off, and logs one warning per load asking to move
  it to worlds.yml.
- The per-world lists still apply inside worlds that worlds.yml allows.

## Vanilla protection and Soulbound (decided by the owner: Soulbound always works)
- Slimefun never touches vanilla enchantments or item properties (Unbreaking, Unbreakable, Mending, ...). In a
  switched-off world, Slimefun tools still work as plain vanilla tools with their vanilla enchantments; only their
  Slimefun abilities stop. No change is needed for this; a test pins it.
- Soulbound items and items with the Soulbound Rune flag are kept on death in every world, whatever worlds.yml or
  the per-world lists say. They are only not soulbound if the Soulbound Rune or the soulbound item is disabled
  globally in `Items.yml`. Making a new soulbound item with the rune still needs the rune to be allowed in that world.

## Approaches considered
1. New `WorldsFile` read by `PerWorldSettingsService`, combined into the existing immutable snapshot (chosen): every
   existing check (`isWorldEnabled`, `isEnabled`, `isEffectEnabled`, paused machines) follows it automatically and
   stays thread-safe.
2. A separate check called next to every existing world check: many call sites, easy to miss one.

## Release
Changelog entry v4.9-fork.13, then build both jars, update ForMCServerDeployment and publish the GitHub release
after the owner approves.
