# Better with Rollback

Chunk snapshots, full world backups, and griefing rollback for [Better than Adventure](https://betterthanadventure.net/) servers.

Requires [Melib](https://github.com/MelonMojito/Melib).

Chunks that players actually modify are queued and periodically snapshot to disk. Whole-world backups are taken on a slower timer. An admin can then list every capture for a chunk (or an area) and roll it back to any of them.

## Commands

All commands require admin.

| Command                          | Description                                                             |
|----------------------------------|-------------------------------------------------------------------------|
| `/rollback`                      | List every capture for the chunk you are standing in.                   |
| `/rollback area <x1 z1> <x2 z2>` | List captures for a rectangular area of chunks.                         |
| `/rollback apply <number>`       | Roll back to the numbered capture from the last list.                   |
| `/rollback archive <number>`     | Move that capture into the archive so it is never pruned.               |
| `/rollback unarchive <number>`   | Move an archived capture back into normal rotation.                     |
| `/rollback status`               | Show disk usage against the size limit, archive size, and timer states. |
| `/rollback takesnapshot`         | Snapshot all modified chunks now.                                       |
| `/rollback takebackup`           | Back up the whole world now.                                            |
| `/rollback prunesnapshots`       | Prune snapshots now.                                                    |
| `/rollback prunebackups`         | Prune backups now.                                                      |
| `/rollback toggle autosnapshots` | Toggle automatic snapshots.                                             |
| `/rollback toggle autobackups`   | Toggle automatic backups.                                               |

Rolling back removes non-player entities in the affected chunks and restores blocks, tile entities, heightmap, biomes, temperature, and humidity from the capture.

## Backups are drag-and-drop worlds

A backup is a **complete copy of the world folder** — `level.dat`, `players/`, `data/`, every `dimensions/<id>/dimension.dat`, and every region file. Only `session.lock` is skipped.

That means a backup folder can be dropped straight in as a world: copy it into `saves/`, or point `level-name` at it, and it loads as-is. No reassembly needed.

## Storage

```
rollbackdata/
  snapshots/<dimensionId>/c[x.<x>-z.<z>]/<millis> [date].dat
  backups/<millis> [date]/                     <- full world copy
  archived/
    snapshots/<dimensionId>/c[x.<x>-z.<z>]/<millis> [date].dat
    backups/<millis> [date]/
```

Snapshots are single chunks; backups are whole worlds. Both are listed together as "captures", newest first, and archived captures appear in the list marked `*archived`.

## Retention

Pruning is governed by three limits, applied in this order:

1. **Immunity** - the newest `snapshotsImmune` snapshots *per chunk* and `backupsImmune` backups are never deleted.
2. **Count limit** - `snapshotsLimit` (per chunk) and `backupsLimit` (server-wide). Over the limit, captures are *thinned* by dropping every other eligible capture, so old history gets coarser instead of disappearing; only if thinning cannot reach the limit are the oldest dropped outright. Trimming 40 backups to 8 with 4 immune keeps the newest 4 plus a spread across the rest.
3. **Size limit** - `sizeLimit` caps the total of `snapshots/` + `backups/`. If usage is still over after count pruning, the oldest non-immune captures are deleted (across snapshots and backups alike) until it fits.

**The archive is exempt from all three.** Archived captures are never pruned and are not counted against `sizeLimit`, so archiving a lot of backups can push disk usage past your configured budget. `/rollback status` reports archive size separately for this reason. If the size limit cannot be met because everything left is immune or archived, a warning is logged rather than deleting protected data.

Anything with `archived` in its name is also skipped by pruning, so a manually renamed folder is still respected.

## Config

`config/betterwithrollback/config.json`:

| Key                          | Default  | Description                                                                                                        |
|------------------------------|----------|--------------------------------------------------------------------------------------------------------------------|
| `snapshotsEnabled`           | `true`   | Take automatic snapshots.                                                                                          |
| `backupsEnabled`             | `true`   | Take automatic backups.                                                                                            |
| `timeBetweenSnapshots`       | `300`    | Seconds between snapshots.                                                                                         |
| `timeBetweenBackups`         | `12`     | Hours between backups.                                                                                             |
| `timeBetweenSnapshotPruning` | `12`     | Hours between snapshot prunes.                                                                                     |
| `timeBetweenBackupPruning`   | `96`     | Hours between backup prunes.                                                                                       |
| `snapshotsImmune`            | `8`      | Newest snapshots per chunk that are never pruned.                                                                  |
| `backupsImmune`              | `4`      | Newest backups that are never pruned.                                                                              |
| `snapshotsLimit`             | `16`     | Max snapshots per chunk. `0` = unlimited.                                                                          |
| `backupsLimit`               | `8`      | Max backups. `0` = unlimited.                                                                                      |
| `sizeLimit`                  | `"50GB"` | Disk budget for snapshots + backups. Accepts `KB`/`MB`/`GB`/`TB`, a plain number for bytes, or `""` for unlimited. |

The `last*` keys are saved timers, not settings - they persist so a restart doesn't immediately re-fire every job.

## Compatibility warning

Rollback reads captures through the game's own `ChunkReader` classes, chosen by the `Version` field written into each chunk. BTA **8.0.1 writes Version 3**, and this mod maps versions 1, 2, and 3 to their readers, falling back to the legacy reader.

If a future BTA release bumps the chunk format to Version 4, that fallback will silently misread new captures instead of failing loudly. `RollbackManager.getChunkReaderByVersion` must be updated whenever the game adds a chunk reader version.

All of this to say, DO NOT UPDATE YOUR SERVER USING THIS MOD without first checking this repository for an updated version. You could inadvertently delete chunks out of your world, or worse.

Backups made by MelonUtilities stored dimensions at the backup root rather than under `dimensions/`. Those are detected and still readable for rollback, but they are not drag-and-drop worlds - only backups taken by this mod are.
