# FragGuard
**Block Logging, History Lookup & Rollback Protection for Paper Servers**

FragGuard records block changes, lets administrators investigate activity, and restores unwanted changes caused by griefing, accidents, or other supported events. Everything is managed in Minecraft—**no client mods, resource packs, or external database server required**.

## Features

- **Detailed history:** Tracks player block changes, explosions/TNT, fire, liquids, pistons, natural changes, and other supported world events, with time, world, coordinates, cause, and before/after block data.
- **Player attribution:** Identifies direct player actions and confidently traceable indirect TNT, projectile, and machinery changes. Ambiguous causes remain unattributed rather than guessing.
- **Area and player lookups:** Search nearby blocks or a player's retained history across worlds; filter GUI results by player, action, or material.
- **In-game GUI:** `/fg` opens menus for lookup, condensed activity summaries, exact raw events, rollback, undo, diagnostics, and maintenance. Large lookups use paged SQLite queries; grouping never deletes or hides original events.
- **Protected rollback and undo:** Preview changes before confirming, inspect conflicts, perform radius or player-specific rollbacks, and undo eligible rollback jobs. Player rollbacks protect other players' later work; force mode does **not** bypass that protection.
- **Local storage:** Uses SQLite in `plugins/FragGuard/fragguard.db`. History and completed rollback jobs are retained for **30 days by default**, with bounded background cleanup.

## What's new in 26.4.1-1.2.3? (In development)

- Paper 26.4.1 support: improved brittle ice, icicle and ice crystal history, plus expanded dispenser block-change logging.
- Improved jukebox record history and protected unsafe playlist-chest restoration.
- Historical block-entity validation before rollback/undo; existing schema-v9 history is retained.
- SQLite compile/test driver matched to Paper; improved protection against stale logging across maintenance pauses.
- Existing automatic STRICT maintenance, retention, GUI and player rollback features remain available.

**Coverage limits:** FragGuard records observable block changes, not every inventory transfer, entity effect or playback event. Automatic jukebox playlist transfers without paired API events are not tracked. Disc-bearing jukeboxes and known playlist chests cannot be restored safely, even with force. Custom dispenser behaviors and natural mutations that expose no usable API event may be unlogged. Unsupported historical states are rejected, not replaced with air.

See the [changelog](changelog.md) and [final compatibility checklist](docs/26.4-1.2.3-integrated-validation.md). Development builds are not stable releases.

## Requirements & installation

- **Paper 26.4.1** and **Java 25** for the in-development 26.4.1-1.2.3 build (currently Paper API build 88-beta). Use the published 26.3-1.2.2 release for Paper 26.3. Stable 26.4.1 release follows upstream stabilization and compatibility validation.
- Download the compatible plugin JAR from [GitHub Releases](https://github.com/mccreeper1318/fragguard/releases), place it in your server's `plugins/` folder, and **restart Paper**.
- Use `/fg` as an OP to open the main menu. No separate database setup is needed.

**SQLite:** Paper supplies the runtime JDBC driver; FragGuard does not bundle it. The current development build tests against Paper 26.4.1 build 88's SQLite JDBC 3.49.1.0. Check the actual driver in the startup log.

**Java native access:** SQLite uses a native library. On Java 24+, adding `--enable-native-access=ALL-UNNAMED` to your Java startup arguments suppresses native-access warnings and supports stricter future JVM policies:

~~~bash
java --enable-native-access=ALL-UNNAMED -jar paper.jar nogui
~~~

Use your actual Paper JAR name and existing startup options. If your host does not expose startup arguments, consult its Java configuration options.

## Commands

`/fg` and `/fragguard` open the main GUI. All administrative commands require OP status and `fragguard.admin`.

| Command | Purpose |
| --- | --- |
| `/fg help` | In-game command help |
| `/fg lookup r:30` | Look up recent changes around you |
| `/fg lookup r:30 p:2` | Open another results page |
| `/fg lookup u:Player t:2d` | Player history from the past two days, across worlds |
| `/fg lookup u:Player w:world_nether t:6h` | Player history filtered to a world and time |
| `/fg rollback r:30 t:2d` | Preview an area rollback |
| `/fg rollback u:Player t:1h` | Preview a player-specific rollback |
| `/fg rollback confirm <token>` | Confirm a previewed rollback |
| `/fg rollback cancel` | Cancel a pending preview |
| `/fg status <job-id>` | View a rollback job's status |
| `/fg undo <job-id>` | Undo an eligible rollback |
| `/fg status` | Show database and write-queue health |
| `/fg diagnostics` | View database information |
| `/fg diagnostics counts` | Count history and rollback records |
| `/fg diagnostics check` | Run a SQLite integrity check |
| `/fg diagnostics deep` | Run a full read-only integrity/history scan |
| `/fg maintenance start` | Start automatic STRICT maintenance |
| `/fg maintenance status` | View maintenance progress |
| `/fg maintenance cancel` | Request safe cancellation when allowed |

**Lookup scopes:** Use either `r:<radius>` (current world) or `u:<name-or-UUID>` (player history), not both. Player lookup searches all worlds by default; `w:` limits the world, `t:` limits the time, and `p:` selects a page. Names from retained history are supported. A player-specific rollback **requires** `t:`.

**Rollback safety:** Every rollback starts with a preview. Confirmation tokens expire and belong to the administrator who requested them. Rollback/undo jobs are saved so interrupted work can be recovered. In the GUI, a radius preview also displays a player-only particle boundary.

## Automatic database maintenance

Open **/fg → Database Maintenance**, or run:

~~~text
/fg maintenance start
~~~

The default **STRICT** workflow is designed to preserve retained history and rollback/undo data:

1. **Preflight:** Checks for unsafe candidates and available database working space. A known shortage blocks maintenance. If hosting quota or SQLite temporary space cannot be confirmed, FragGuard asks for a **one-time acknowledgement**: `/fg maintenance start acknowledge`.
2. **Countdown:** Warns players with chat notices and a shrinking yellow Boss Bar. **Block logging remains active** during the countdown.
3. **Maintenance begins:** Regular players are disconnected/restricted, accepted database work drains, and block logging, rollback/undo operations, and expired-history cleanup are paused. Staff see a red **BLOCK LOGGING PAUSED** warning.
4. **Compaction and verification:** Creates a separate SQLite copy, then checks integrity and preserved history/rollback records. If verification fails, FragGuard will not silently activate it.
5. **Restart and resume:** Requests a graceful server stop. On the next start, FragGuard preserves the original database with matching SQLite sidecars, verifies and activates the compacted copy, then resumes normal operation. If the host does not restart automatically, use its normal **Start** control.

**Important:** World changes made **while block logging is paused are not recorded and cannot later be rolled back by FragGuard**. Only authorized staff should remain online during maintenance. No manual `compact`, `verify`, `approve`, or database-file swapping is needed for a normal successful run.

Maintenance commands and full diagnostics require an OP with `fragguard.admin`. Maintenance entry/bypass is controlled separately by `fragguard.maintenance.bypass`; this does not grant administrative commands.

**Recovery:** FragGuard keeps original database and recovery evidence instead of automatically discarding uncertain files. If recovery is restricted or fails, **do not rename, delete, or mix `.db`, `-wal`, and `-shm` files** to force startup. Preserve the entire `plugins/FragGuard/` directory and investigate the reported state.

**Advanced options:** Optional reclaimable-space monitoring and incremental auto-vacuum reclamation are **off by default**. Incremental reclamation applies only to compatible SQLite databases; enabling it does not automatically convert an existing database. Advanced Snapshot Mode is separate from default STRICT maintenance and can lose post-snapshot changes.

## Configuration & backups

Settings are in `plugins/FragGuard/config.yml`. Common options include:

| Setting | Default | Purpose |
| --- | --- | --- |
| `retention-days` | `30` | Days to keep block history |
| `rollback-job-retention-days` | `30` | Days to retain completed rollback job records |
| `cleanup-interval-minutes` | `60` | Expired-history cleanup frequency |
| `max-lookup-radius` | `150` | Largest area lookup radius |
| `max-rollback-radius` | `100` | Largest radius rollback |
| `maintenance-countdown-seconds` | `600` | Maintenance warning countdown |
| `database-reclaimable-monitor-enabled` | `false` | Optional storage alerts |
| `database-new-auto-vacuum-incremental` | `false` | Incremental vacuum format for **new** databases |
| `database-incremental-reclaim-enabled` | `false` | Optional bounded page reclamation on compatible databases |

Other retention, write-queue, GUI, diagnostics, rollback, notifications, storage-preflight, and performance settings are explained in the [default config](src/main/resources/config.yml).

**Back up before upgrading.** Fully stop the server and preserve the **entire** `plugins/FragGuard/` folder and matching world folders in a separate location. Finish active rollback/undo and maintenance jobs first. Keep the matching older Paper/plugin files and configuration. Never downgrade a world converted by a newer Minecraft version; restore a matching backup if necessary. Do not copy a running `fragguard.db` alone—recent changes may still be in SQLite's WAL sidecar. Allow database migrations to finish; large existing databases may take longer to start.

## Build from source

Requires **Java 25** and the included Gradle wrapper:

~~~bash
./gradlew build
~~~

The plugin JAR is generated at `build/libs/FragGuard-26.4.1-1.2.3.jar`. Use the versioned file appropriate to the checked-out branch/tag.

---

**FragGuard prioritizes accurate history, safe rollbacks, and straightforward in-game administration.**
