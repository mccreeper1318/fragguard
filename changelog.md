# FG Changelog

## 26.4.1-1.2.3

### Added
- Integrated compatibility checks and final release validation guide (#227).

### Fixed
- Fixed STRICT maintenance on local Windows NTFS and clarified storage failure messages (#242).
- Removed deprecated login listener to preserve Paper reconfiguration while enforcing maintenance admission (#241).
- Prevented deferred block observations from replaying across maintenance pauses (#226).
- Validate saved block and inventory states before rollback or undo and preserve compatible 26.3 history (#225).
- Improved jukebox interaction history and protected unsafe playlist/disc restoration (#224).
- Deduplicated brittle ice cracking events and added targeted natural ice destruction logging (#222).

### Changed
- Expanded dispenser block-change logging for Paper 26.4 and deduplicated dispenser-driven growth (#223).
- Updated Paper API to 26.4.1 build 88-beta and plugin version metadata (#221, #228).
- Added support for three-part Minecraft version prefixes in release packaging (#228).
- Guarded stable release builds against experimental Paper API dependencies (#221).
- Updated Mockito to 5.25.0 and Gradle wrapper to 9.9.3 (#219).
- Updated Gradle setup action to 6.5.0 (#229).
- Matched SQLite JDBC compile/test dependency to Paper 26.4's bundled 3.49.1.0 (#230, #226).
- Prevented routine SQLite JDBC upgrades from drifting away from Paper's runtime driver (PR #239).
- Updated Gradle wrapper to 9.9.4 (PR #238).

## 26.3-1.2.2


### Added
- Added isolated maintenance JVM-crash recovery, 20k-write/2k-cleanup tests and opt-in synthetic scale workflow (#216).
- Added one-command STRICT SQLite release validation and owner evidence checklist (#208).
- Added one-command automatic STRICT maintenance with preflight consent, paused-logging warnings and safe abandoned-candidate quarantine (#207).
- Added automatic verified SQLite backup and restart-time activation, with crash-safe sidecar journal and preserved completed-candidate archives (#206).
- Added end-to-end maintenance release tests, isolated large-history validation guidance and owner sign-off checklist (#172).
- Added opt-in bounded SQLite incremental page reclamation for compatible databases, with safe new-database configuration and no existing-database conversion (#171).
- Added opt-in read-only SQLite free-list monitoring with admin-only compaction advice, WAL/growth context, configurable thresholds and cooldown (#170).
- Added in-game Database Maintenance menu and administrator commands for scheduling, diagnostics, compaction, verification and policy approval (#169).
- Added original/WAL backup checks, clean-shutdown receipts and verified startup recovery, with manual activation retained for emergency use (#168).
- Added strict final-source comparison and explicit, persisted snapshot-loss consent before compacted database replacement (#167).
- Added full compacted-database integrity, history/undo fingerprint verification and fail-closed candidate manifests (#166).
- Added persistent database maintenance states with safe cancellation and restart recovery (#159).
- Blocked new rollback and undo jobs during active maintenance (#159).
- Added read-only database overview, record counts, and quick integrity checks (#162).
- Added storage/quota preflight, explicit unknown-capacity acknowledgement, and safe candidate reservations (#164).
- Added online asynchronous VACUUM INTO candidates with cancellation, snapshot evidence and a verification gate (#165).
- Added cancellable deep SQLite checks and full-history SHA-256 validation reports (#163).
- Added maintenance countdown Boss Bar, chat reminders, and staff status indicators (#160).
- Restricted logins and kicked non-bypass players during maintenance, with configurable messages and OP/staff bypass (#161).

- Improved maintenance and diagnostics chat readability with clear warnings, concise summaries and full-detail commands (#197).
### Changed
- Paused and drained retention cleanup and optional SQLite reclamation during maintenance; bounded cleanup resumes after safe cancellation or verified activation (#204).
- Paused new block-history and rollback/undo writes at maintenance activation after draining accepted SQLite work; countdown logging stays active and cancellation resumes safely (#203).
- Updated Java setup action to 6.3.0 (#174, #201).
- Updated Gradle wrapper to 9.9.2 (#175, #193, #202).

### Fixed
- Made STRICT compaction bind candidate and approval proofs to a durable, drained, operation-specific SQLite freeze; preserved full equality checks with detailed divergence diagnostics (#205).
- Fixed compaction approval timing by moving STRICT validation and Snapshot file hashes before shutdown, with clean-stop and late-write protections (#198).
- Fixed cancelled database scans blocking future diagnostics (#176).
- Fixed completed database scans briefly blocking immediate follow-up diagnostics (#176).
- Made maintenance state updates durable across host crashes (#173).
- Kept maintenance rollback protection active during server shutdown (#173).

## 26.3-1.2.1 Hotfix 1

### Fixed

- Hotfix: Delete expired history and rollback snapshots in bounded, committed batches to avoid large WAL transactions; preserve live logging health on isolated cleanup failures (#183).

## 26.3-1.2.1

### Changed

- Updated Paper API to 26.3 build 241 stable.
- Updated README build instructions for 26.3-1.2.1.
- Updated artifact GitHub Actions to upload 7.0.2 and download 8.0.2 (#122).
- Updated Gradle wrapper to 9.8.2 (#127).
- Updated Java setup to 6.1.0 and Gradle setup to 6.4.1 in GitHub Actions (#132).
- Updated SQLite JDBC compile/test dependency to 3.54.1.0 (#133).
- Used Paper's SQLite JDBC at runtime and added driver diagnostics (#149).
- Improved schema-v7 forward migration recovery without an older backup (#150).
- Added offline full-history migration checks and final release validation gates (#151).
- Configured SQLite JNI access for Java 25 tests and documented server setup (#88).
- Improved rollback boundary visibility, sampling, and configuration (#99).
- Added UUID-based historical player resolution and actor query indexes (#100).
- Added per-index SQLite migration diagnostics for storage failures (#138).
- Reduced historical actor index size and made index migration restartable (#139).
- Added storage-aware migration checks and safer SQLite failure recovery (#140).
- Added large-history SQLite migration regression tests and release checklist (#141).
- Added v7 coordinate-index storage diagnostics and recovery investigation (#147).
- Reused existing chunk indexes to avoid full-history coordinate index migration (#148).
- Added bounded causal player attribution for traceable TNT and machinery chains (#106).

### Added

- Added a player-only circular rollback boundary preview (#97).
- Added rollback preview cancellation and cleanup in commands and GUI (#98).
- Added global player lookup by UUID/name with world, time, and page filters (#101).
- Added selective player rollback planning with historical ownership protection (#102).
- Added player rollback preview, confirmation, persistent multi-world jobs, undo, and chunk overlap protection (#103).
- Added player-scoped lookup and rollback GUI screens with history-based selection, paging, filters, and safe previews (#104).

### Fixed

- Fixed Gradle 10 resource-processing warning (#86).
- Fixed Shadow JAR service merging (#87).
- Fixed unrelated TNT inheriting piston ownership without observed TNT movement (PR #146).
- Fixed GUI player history queries missing the partial-index condition (PR #146).
- Fixed offline validation output safety for hard links and required historical index checks (#151).
- Fixed piston retraction attribution when a player switches off redstone (#146).

## 26.3-1.2.0

### Added

- Added the first Minecraft-native FragGuard GUI: typing `/fg` now opens an operator menu while all existing subcommands continue to work normally.
- Added GUI lookup setup with radius and time presets, condensed activity results, clickable result paging, activity detail screens, and exact raw-event drill-downs.
- Added structured Player, Action, and Material lookup filters generated from the selected lookup window, with no free-text filter parsing and no changes to stored history.
- Added presentation-only activity grouping that condenses nearby same-actor/same-action/same-material changes without deleting or rewriting any stored history rows.
- Added bounded database-backed GUI paging and streamed activity summaries so large history windows remain browseable without retaining the complete exact result set in one GUI session.
- Added configurable activity grouping thresholds and regression tests covering scaffolding-style chains, actor/action boundaries, time/distance boundaries, and preservation of every source event.
- Added GUI rollback controls with radius/time presets, conflict-protected or force mode selection, rollback preview launch, active-preview confirmation, and a paged browser with confirmation screens for undoable rollback jobs.

### Changed

- Added #112 deep GUI regression coverage for page 3 and 10+, all 36-slot raw/condensed and 45-slot activity-raw boundaries, non-item block rendering, database timeout and renderer recovery, fixed snapshots, filters, and stale callbacks. Documented the Paper 26.3 in-game sign-off checklist in `docs/gui-regression-matrix-26.3-1.2.0.md`.
- Reviewed Paper 26.3 beta source compatibility and migrated GUI/message presentation from deprecated legacy Bukkit string/color APIs to Adventure components and serializers; event logging, block-entity snapshots, and rollback/undo APIs required no compatibility shims.
- Updated the Gradle wrapper from `9.7.1` to `9.8.0`, gradle/actions/setup-gradle from `6.3.0` to `6.4.0` SLF4J NOP from `2.0.19` to `2.0.20`, and Mockito from `5.23.0` to `5.24.0`, with regenerated dependency locks.
- Updated the development target to Paper API `26.3.build.159-beta` from `26.3.build.136-beta`, with `api-version: '26.3'`; the FragGuard feature version remains `26.3-1.2.0`.
- Updated the development Paper API from `26.3.build.159-beta` to **`26.3.build.177-stable`** for compile and test dependencies; retained Java 25, the `26.3` plugin API descriptor and the `26.3-1.2.0` FragGuard version.
- `/fg` with no arguments now opens the GUI; `/fg lookup`, `/fg rollback`, `/fg undo`, `/fg status`, and `/fg help` remain available through the existing command path.
- Bumped actions/setup-java from 6.0.0 to 6.0.1

### Fixed

- Fixed #111: Optimized dense history counts and page navigation by using targeted chunk-index seeks for both X/Z dimensions against the existing composite spatial-time index. Deferred expensive player/action/material filter catalogs until Filters is opened, added per-stage query timing and optional SQLite plans, enforced an asynchronous read deadline with statement cancellation, and warned on nonzero-count/empty-page mismatches.
- Fixed #110: Removed the redundant legacy history count/zero-row query from GUI lookup startup by waiting on a lightweight database-worker write barrier before the bounded GUI snapshot and its single overview count; accepted write ordering and complete history pagination are preserved.
- Fixed #109: GUI history pages now render before replacing the current inventory, retain the previous page and paging state after SQL/rendering failures, block repeated clicks while an asynchronous navigation is pending, and provide contextual console diagnostics plus safe retry/recovery navigation.
- Fixed #108: GUI history inventories now show a safe fallback icon for non-item Minecraft block states (including water cauldrons, moving pistons, and water), preventing large condensed/raw lookups and material filters from crashing without changing any recorded history.
- Fixed #81 by logging Paper 26.3 Shelf inventory swaps even when block data is unchanged, including connected powered shelves, and added Shelf-specific lookup/raw-detail, conflict-protection, rollback, and undo coverage while retaining the generic `TileStateInventoryHolder` snapshot format.
- Fixed #80 cross-version rollback conflicts by comparing compatible format-v1 block-entity snapshots after in-memory normalization through the current Paper item serializer; Paper 26.2 history, container contents, rollback snapshots, and undo data remain stored byte-for-byte and require no schema rewrite.
- Fixed #72 by giving rollback previews an explicit lifecycle: previews now expire on a guarded scheduled cleanup, are cleared on operator disconnect and plugin shutdown, are skipped when an async query finishes for an offline player, and expired tokens are filtered from tab completion.
- Fixed #70 by failing closed when legacy rollback history lacks a block-entity snapshot for a live supported block entity, while preserving normal comparison for ordinary blocks and force-mode override behavior.
- Fixed #69 by binding asynchronous rollback previews to the world captured when the query starts, so world changes during the query cannot mislabel preview, confirmation, overlap, or rollback-job metadata.
- Fixed same-tick coalescing merging different actors and actions by only combining consecutive, state-contiguous changes with matching attribution and action.
- Fixed timed-out queries falsely marking storage unhealthy by separating expected timeout and SQLite interrupt results from genuine database failures.
- Fixed redstone-primed TNT removal bypassing block history by logging `TNTPrimeEvent` transitions with specific cause attribution and suppressing duplicate generic history.
- Fixed dragon egg teleports being partially logged by recording the source and destination together under a dedicated teleport action.
- Fixed completed rollback jobs and snapshots accumulating indefinitely by expiring terminal jobs after the configured retention while preserving active and recoverable failed jobs.

## 26.2-1.1.2

### Fixed

- Fixed FragGuard aborting startup after an arbitrary 30-second SQLite initialization deadline. Slow database opens, migration backups, and schema maintenance now emit periodic progress warnings and continue waiting by default; server owners can opt into a hard cutoff with `database-startup-timeout-seconds`.

## 26.2-1.1.1

### Changed

- Started the 26.2-1.1.1 maintenance release line and updated the project/build documentation to produce `FragGuard-26.2-1.1.1.jar`.
- Dependabot version-update pull requests now target the long-lived `dev` branch so dependency and GitHub Actions updates can be validated before they reach `main`.
- Updated the Gradle wrapper from `9.3.0` to `9.7.1`, SLF4J NOP from `2.0.18` to `2.0.19`, and SQLite JDBC from `3.53.2.1` to `3.53.4.0`, with regenerated dependency locks and full Java 25 CI validation.
- Updated pinned GitHub Actions to `actions/checkout@7.0.1`, `actions/setup-java@6.0.0`, `gradle/actions/setup-gradle@6.3.0`, `actions/upload-artifact@7.0.1`, and `actions/download-artifact@8.0.1`.
- Updated Paper API from `26.2.build.62-beta` to the current stable `26.2.build.121-stable` release and regenerated the dependency lock. Dependabot remains disabled for `io.papermc.paper:paper-api` because Paper's repository version syntax caused it to propose older `26.2-rc-2.build.*-alpha` coordinates as upgrades, so future Paper API updates are reviewed manually.

## 26.2-1.1.0

### Added

- Added comprehensive history coverage for ignition, sponge absorption, dispenser buckets, entity changes, natural growth/fading/forming/spread, leaves decay, structure growth, fertilization, and player interactions that persistently mutate block state.
- Added accurate multi-block placement and break tracking, including paired blocks, attached blocks, waterlogging, and propagated physics changes.
- Added expiring, operator-bound rollback confirmations, durable rollback job IDs, `/fg undo <job-id>`, overlap prevention, restart recovery, and visible preview progress.
- Added configurable rollback safeguards for per-tick execution time, minimum TPS, affected chunks, affected blocks, snapshot bytes, and cancellable query timeouts.
- Added compressed, versioned block-entity snapshots for signs, containers and books, banners, player heads, lecterns, decorated pots, and supported custom names.
- Added bounded transactional SQLite write and operation queues, same-tick coalescing, fair query scheduling, read-your-writes barriers, storage-health warnings, and `/fg status`.
- Added explicit SQLite schema versioning, verified pre-migration backups, stable action identifiers, and stable world UUID handling across renames.
- Added read-only CI builds, verified release packaging and checksums, dependency locking, pinned GitHub Actions, and weekly Dependabot checks.
- Added broad regression coverage for event capture, rollback/undo ordering and recovery, database pressure and shutdown, migrations, snapshots, parsing limits, and release packaging.

### Changed

- Adopted Paper-prefixed semantic release versions beginning with `26.2-1.1.0`; release tags may use `26.2-1.1.0`, `v26.2-1.1.0`, or matching `-beta.N` and `-rc.N` suffixes.
- Event handlers now capture the before-state during the event and the actual resulting state on the next server tick while preserving the original event tick for coalescing.
- Player, projectile-shooter, entity, and environmental changes now retain the most specific available actor and cause attribution.
- Interaction logging now ignores temporary buttons, pressure plates, tripwires, and bed occupancy, and snapshots only containers whose structure can change through the interaction.
- Rollback is now a preview-first workflow that reports affected blocks and chunks, selects each coordinate's earliest state in SQLite, and applies indexed region and block limits in the query.
- Rollback and undo preserve persisted sequence order, load only existing chunks asynchronously, retain chunk tickets only while needed, and share TPS and time budgets across preparation and mutations.
- Rollback and undo audits are prepared as hidden, crash-recoverable rows in bounded slices and become visible atomically with durable job progress after the world mutation.
- Normal rollback revalidates expected live state and skips conflicts, while force mode revalidates and retries from the latest state; unresolved undo conflicts remain retryable.
- SQLite now uses one dedicated worker and long-lived connection, drains under queue pressure, and reports atomic queued, drained, remaining, and lost-write shutdown accounting before checkpointing the WAL.
- Updated Paper API to `26.2.build.62-beta`, SQLite JDBC to `3.53.2.1`, Shadow to `9.6.1`, and SLF4J NOP to `2.0.18`.

### Fixed

- Fixed #16 by covering world mutations that previously bypassed lookup and rollback, including player-fired projectile ignition attribution and inherited growth/formation listener conflicts.
- Fixed structural inventory interactions losing their before/after snapshots, lectern book removal bypassing history, and unchanged ordinary container opens creating false positives or expensive snapshots.
- Fixed temporary button, pressure-plate, tripwire, and bed states being recorded as lasting changes that later caused false rollback conflicts.
- Fixed #8 by preventing large rollback and undo jobs from synchronously loading many chunks, monopolizing the server thread, reordering interleaved chunk visits, or retaining completed chunk tickets during pauses.
- Fixed deferred or corrected rollback work appearing in history before it was applied, and ensured physics-normalized states retain compatible block-entity contents.
- Fixed #14 by making migrations transactional and resilient to world renames, legacy or unknown action names, future schema versions, unavailable backup locations, and partial upgrades.
- Fixed #15 by restoring supported block-entity contents during rollback and undo and enforcing per-snapshot, collection, and aggregate memory limits before history or job data is loaded.
- Fixed migrated or interrupted jobs losing prepared block-entity snapshots needed for restart recovery and later undo.
- Fixed #27 by coalescing on the actual Paper server tick across queue flushes, preserving distinct ticks, counting persisted coalesces, and removing net no-op rows.
- Fixed #6 by reliably committing operator-attributed rollback and undo audit records before every programmatic world change, even when the gameplay queue is full.
- Fixed #7 by bounding plans to a snapshot, revalidating immediately before mutation, retracting stale audit rows, and excluding externally completed force retries from undo.
- Fixed crash-window rollback mutations being omitted from undo and stale undo conflicts being incorrectly finalized instead of remaining retryable.
- Fixed #9 by draining accepted writes before shutdown, checkpointing SQLite, accounting for queued and in-flight losses, preserving degraded health after any known loss, and rate-limiting operator warnings.
- Fixed #10, #11, and #12 by making dependency resolution reproducible, isolating release upload permissions and tokens, verifying the executable Gradle wrapper, and correcting build documentation.
- Fixed #13 by rejecting overflowing durations, over-limit retention expressions, and malformed or overflowing lookup radii instead of accepting unsafe values or silently using defaults.
- Fixed #36 by preventing paired fertilization events from relabeling bonemealed structures while retaining non-overlapping fertilization history.
- Fixed #18, #19, and #20 by updating and locking the identified runtime and build dependencies and validating the shaded plugin through CI.
- Fixed #39 by requiring undo to match the exact block and block-entity state observed after rollback, leaving later player edits untouched as retryable conflicts, failing legacy pending-undo crash ambiguity closed instead of substituting the requested target, and refusing to treat a missing post-mutation entity snapshot as a wildcard over live inventory or text changes.
- Fixed #40 by recording both the source and destination of liquid flow ticks so level loss, decay, retraction, and removal are retained in history.
- Fixed #41 by hiding prepared rollback audits until their mutation is confirmed, durably linking them to job changes, failing ambiguous pending recovery closed instead of claiming unrelated live states, persisting unverified post-mutation entity state as an explicit fail-closed marker, finalizing prepared-but-unapplied rows as non-applied conflicts when a rollback fails, retrying exceptional, normal, and terminal failure-state durability writes under transient database operation-queue pressure, re-committing completed normal-batch results before finalizing non-queue commit failures, and preserving completed mutations across crashes, runtime failures, block-entity restoration or snapshot-capture errors, later-slice preparation or audit-insertion failures, stale-audit cleanup failures, retry failures, or force-revalidation exhaustion.
- Fixed #42 by attributing TNT and projectile explosions to the responsible player when Paper exposes that causal source.
