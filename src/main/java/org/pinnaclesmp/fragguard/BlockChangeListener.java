package org.pinnaclesmp.fragguard;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.event.block.BlockBreakBlockEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.TNT;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.util.Vector;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class BlockChangeListener implements Listener {
    private static final String AIR_DATA = "minecraft:air";
    private static final String SYSTEM_UUID = "SYSTEM";
    private static final BlockFace[] PLAYER_BREAK_NEIGHBORS = {
            BlockFace.UP,
            BlockFace.DOWN,
            BlockFace.NORTH,
            BlockFace.SOUTH,
            BlockFace.EAST,
            BlockFace.WEST
    };

    private final FragGuardPlugin plugin;
    private final Database database;
    private final Map<UUID, PendingPlayerBreak> pendingPlayerBreaks = new LinkedHashMap<>();
    private final FertilizationDeduplicator fertilizationDeduplicator = new FertilizationDeduplicator();
    private final CausalChainTracker causalChains = new CausalChainTracker();
    // Only the three new fragile ice materials participate in this bounded-by-tick
    // arbitration. Normal block history continues to use the existing paths.
    private IceEventBatch iceEvents;
    private static final int MAX_DISPENSE_TRACKED_POSITIONS = 65_536;
    private DispenseBatch dispenseEvents;

    BlockChangeListener(FragGuardPlugin plugin, Database database) {
        this.plugin = plugin;
        this.database = database;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockPlace(BlockPlaceEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        Player player = event.getPlayer();

        if (event instanceof BlockMultiPlaceEvent multiPlaceEvent) {
            for (BlockState replacedState : multiPlaceEvent.getReplacedBlockStates()) {
                logPlacement(replacedState, player);
            }
            return;
        }

        logPlacement(event.getBlockReplacedState(), player);
    }

    private void logPlacement(BlockState replacedState, Player player) {
        Block placedBlock = replacedState.getBlock();
        if (placedBlock.getWorld() != null && placedBlock.getType() != null) {
            causalChains.playerModified(causalPosition(placedBlock),
                    player.getUniqueId().toString(), player.getName(), System.currentTimeMillis(),
                    isMechanism(placedBlock.getType()));
        }
        logNow(
                placedBlock,
                ChangeAction.PLACE,
                player.getUniqueId().toString(),
                player.getName(),
                replacedState.getBlockData().getAsString(),
                placedBlock.getBlockData().getAsString(),
                BlockEntitySnapshot.capture(replacedState),
                BlockEntitySnapshot.capture(placedBlock)
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockBreak(BlockBreakEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || database.maintenanceWritesPaused()) {
            return;
        }

        long generation = database.maintenanceObservationGeneration();
        Player player = event.getPlayer();
        UUID playerUuid = player.getUniqueId();
        PendingPlayerBreak pendingBreak = pendingPlayerBreaks.get(playerUuid);
        if (pendingBreak != null && pendingBreak.generation != generation) {
            pendingPlayerBreaks.remove(playerUuid, pendingBreak);
            pendingBreak = null;
        }
        boolean shouldScheduleFlush = pendingBreak == null;

        if (pendingBreak == null) {
            pendingBreak = new PendingPlayerBreak(
                    System.currentTimeMillis(),
                    Bukkit.getCurrentTick(),
                    generation,
                    playerUuid.toString(),
                    player.getName()
            );
            pendingPlayerBreaks.put(playerUuid, pendingBreak);
        }

        Block brokenBlock = event.getBlock();
        causalChains.playerModified(causalPosition(brokenBlock), playerUuid.toString(),
                player.getName(), System.currentTimeMillis(), false);
        boolean handledByTntPrime = brokenBlock.getType() == Material.TNT
                && brokenBlock.getBlockData() instanceof TNT tntData
                && tntData.isUnstable()
                && plugin.getConfig().getBoolean("log-explosions", true);
        if (!handledByTntPrime) {
            captureBefore(pendingBreak.beforeStates, brokenBlock);
        }
        for (BlockFace face : PLAYER_BREAK_NEIGHBORS) {
            captureBefore(pendingBreak.beforeStates, brokenBlock.getRelative(face));
        }

        rememberIcePrimary(pendingBreak.beforeStates, pendingBreak.serverTick);
        rememberDispensePrimary(pendingBreak.beforeStates, pendingBreak.serverTick);

        if (shouldScheduleFlush) {
            PendingPlayerBreak scheduledBreak = pendingBreak;
            Bukkit.getScheduler().runTask(
                    plugin,
                    () -> flushPlayerBreak(playerUuid, scheduledBreak)
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockPhysics(BlockPhysicsEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || database.maintenanceWritesPaused() || pendingPlayerBreaks.isEmpty()) {
            return;
        }

        Block affectedBlock = event.getBlock();
        BlockPosition affectedPosition = positionOf(affectedBlock);
        BlockPosition sourcePosition = positionOf(event.getSourceBlock());

        for (PendingPlayerBreak pendingBreak : pendingPlayerBreaks.values()) {
            if (!observationCurrent(pendingBreak.generation)) continue;
            if (pendingBreak.beforeStates.containsKey(sourcePosition)
                    || pendingBreak.beforeStates.containsKey(affectedPosition)) {
                captureBefore(pendingBreak.beforeStates, affectedBlock);
                rememberIcePrimary(affectedPosition, pendingBreak.beforeStates.get(affectedPosition),
                        pendingBreak.serverTick);
                claimDispensePrimary(affectedPosition, pendingBreak.beforeStates.get(affectedPosition), pendingBreak.serverTick);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockBurn(BlockBurnEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-fire-spread", true)) {
            return;
        }

        Block burnedBlock = event.getBlock();
        if (burnedBlock.getType() == Material.TNT
                && plugin.getConfig().getBoolean("log-explosions", true)) {
            return;
        }
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureBefore(beforeStates, burnedBlock);
        logAfterServerAppliesChange(beforeStates, ChangeAction.FIRE_BURN, "Fire Burn");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockIgnite(BlockIgniteEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-fire-spread", true)) {
            return;
        }
        if (event.getCause() == BlockIgniteEvent.IgniteCause.SPREAD) {
            return;
        }

        Actor actor = actorForEntity(
                event.getIgnitingEntity(),
                "Fire Ignite: " + readableEnum(event.getCause().name())
        );
        logBlockAfterServerAppliesChange(
                event.getBlock(),
                ChangeAction.FIRE_IGNITE,
                actor.uuid(),
                actor.name()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlayerBucketEmpty(PlayerBucketEmptyEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-liquid-flow", true)) {
            return;
        }

        Material bucket = event.getBucket();
        if (bucket != Material.WATER_BUCKET && bucket != Material.LAVA_BUCKET) {
            return;
        }

        Player player = event.getPlayer();
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureBefore(beforeStates, event.getBlock());
        captureBefore(beforeStates, event.getBlockClicked().getRelative(event.getBlockFace()));
        logAfterServerAppliesChange(
                beforeStates,
                ChangeAction.LIQUID_PLACE,
                player.getUniqueId().toString(),
                player.getName()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlayerBucketFill(PlayerBucketFillEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-liquid-flow", true)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureLiquidBefore(beforeStates, event.getBlock());
        captureLiquidBefore(beforeStates, event.getBlockClicked());
        captureLiquidBefore(beforeStates, event.getBlockClicked().getRelative(event.getBlockFace()));
        if (beforeStates.isEmpty()) {
            return;
        }

        Player player = event.getPlayer();
        logAfterServerAppliesChange(
                beforeStates,
                ChangeAction.LIQUID_REMOVE,
                player.getUniqueId().toString(),
                player.getName()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSpongeAbsorb(SpongeAbsorbEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-liquid-flow", true)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureBefore(beforeStates, event.getBlock());
        for (BlockState changedState : event.getBlocks()) {
            captureBefore(beforeStates, changedState.getBlock());
        }
        logAfterServerAppliesChange(beforeStates, ChangeAction.SPONGE_ABSORB, "Sponge Absorb");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockDispense(BlockDispenseEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || event.isCancelled()
                || database.maintenanceWritesPaused() || event instanceof BlockDispenseArmorEvent) {
            return;
        }

        Block dispenser = event.getBlock();
        if (dispenser.getType() != Material.DISPENSER
                || !(dispenser.getBlockData() instanceof Directional directional)) {
            return;
        }

        // Paper 26.4 passes a target BlockPos in the vector for block-mutating
        // dispense behaviors, but a velocity or entity position for other ones.
        // Never treat that vector as an arbitrary world coordinate.
        BlockFace facing = directional.getFacing();
        World world = dispenser.getWorld();
        int x = dispenser.getX() + facing.getModX();
        int y = dispenser.getY() + facing.getModY();
        int z = dispenser.getZ() + facing.getModZ();
        Vector vector = event.getVelocity();
        if (vector == null || vector.getX() != x || vector.getY() != y || vector.getZ() != z
                || y < world.getMinHeight() || y >= world.getMaxHeight()
                || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }

        Block target = world.getBlockAt(x, y, z);
        // TNT priming is owned by the existing TNTPrimeEvent, including when
        // explosion logging is disabled. Never infer it from a dispense.
        if (target.getType() == Material.TNT) {
            return;
        }

        Material item = event.getItem().getType();
        if ((item == Material.BUCKET || isPlaceableBucket(item))
                && !plugin.getConfig().getBoolean("log-liquid-flow", true)) {
            return;
        }
        if ((item == Material.FLINT_AND_STEEL || item == Material.FIRE_CHARGE)
                && !plugin.getConfig().getBoolean("log-fire-spread", true)) {
            return;
        }

        DispenseBatch batch = dispenseBatch(Bukkit.getCurrentTick());
        BlockPosition position = positionOf(target);
        if (batch.overflow || batch.primaryPositions.contains(position)) {
            return;
        }
        if (!batch.observations.containsKey(position)
                && batch.observations.size() >= MAX_DISPENSE_TRACKED_POSITIONS) {
            batch.overflow = true;
            batch.observations.clear();
            return;
        }

        DispenseObservation old = batch.observations.get(position);
        if (old == null) {
            batch.observations.put(position, new DispenseObservation(world,
                    new CapturedBlockState(target.getBlockData().getAsString(),
                            BlockEntitySnapshot.capture(target)),
                    item, System.currentTimeMillis()));
        } else if (old.item() != item) {
            // Redispensing or multiple different items in the same tick: keep
            // the original state, but don't claim one particular item did it.
            batch.observations.put(position, new DispenseObservation(old.world(), old.before(),
                    null, old.happenedAt()));
        }
        if (!batch.scheduled) {
            batch.scheduled = true;
            Bukkit.getScheduler().runTask(plugin, () -> flushDispenseChanges(batch));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTntPrime(TNTPrimeEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-explosions", true)) {
            return;
        }

        Entity entity = event.getPrimingEntity();
        Actor physicalActor = physicalTntActor(event);
        CausalAttribution directlyAttributed = entity == null ? null
                : attributionFromEntity(entity, "DIRECT_TNT");
        Block primingBlock = event.getPrimingBlock();
        CausalAttribution attributed = causalChains.prime(
                causalPosition(event.getBlock()),
                primingBlock == null || primingBlock.getWorld() == null
                        ? null : causalPosition(primingBlock),
                entity == null ? null : entity.getUniqueId(),
                directlyAttributed, System.currentTimeMillis());
        logBlockAfterServerAppliesChange(event.getBlock(), ChangeAction.TNT_PRIME,
                physicalActor.uuid(), physicalActor.name(), attributed);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onEntityExplode(EntityExplodeEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-explosions", true)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        for (Block block : event.blockList()) {
            if (block.getType() != Material.TNT) {
                captureBefore(beforeStates, block);
            }
        }

        Entity explosive = event.getEntity();
        Actor physical = physicalEntityActor(explosive, "Explosion");
        CausalAttribution linked = explosive == null ? null
                : causalChains.entityCause(explosive.getUniqueId(), System.currentTimeMillis());
        CausalAttribution attributed = linked == null
                ? attributionFromEntity(explosive, "ENTITY_EXPLOSION") : linked;
        logAfterServerAppliesChange(beforeStates, ChangeAction.EXPLOSION,
                physical.uuid(), physical.name(), attributed);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-explosions", true)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        for (Block block : event.blockList()) {
            if (block.getType() != Material.TNT) {
                captureBefore(beforeStates, block);
            }
        }

        BlockState explodedState = event.getExplodedBlockState();
        if (explodedState != null && explodedState.getType() != Material.AIR) {
            beforeStates.putIfAbsent(positionOf(explodedState.getBlock()),
                    new CapturedBlockState(explodedState.getBlockData().getAsString(),
                            BlockEntitySnapshot.capture(explodedState)));
        }

        logAfterServerAppliesChange(beforeStates, ChangeAction.EXPLOSION, "Explosion: Block");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFireSpread(BlockSpreadEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        boolean fireSpread = isFire(event.getNewState().getType()) || isFire(event.getSource().getType());
        if (fireSpread && !plugin.getConfig().getBoolean("log-fire-spread", true)) {
            return;
        }

        logBlockAfterServerAppliesChange(
                event.getBlock(),
                fireSpread ? ChangeAction.FIRE_SPREAD : ChangeAction.BLOCK_SPREAD,
                SYSTEM_UUID,
                fireSpread ? "Fire Spread" : "Natural Block Spread"
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockGrow(BlockGrowEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || event instanceof BlockFormEvent) {
            return;
        }
        logBlockAfterServerAppliesChange(event.getBlock(), ChangeAction.BLOCK_GROW, "Natural Growth");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockFade(BlockFadeEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || event.isCancelled()) {
            return;
        }
        if (isFragileIce(event.getBlock().getType())) {
            observeIceChange(event.getBlock(), event.getNewState().getBlockData(),
                    ChangeAction.BLOCK_FADE, new Actor(SYSTEM_UUID, "Block Fade"), 2);
            return;
        }
        logBlockAfterServerAppliesChange(event.getBlock(), ChangeAction.BLOCK_FADE, "Block Fade");
    }

    // Paper's Level.destroyBlock emits this before removing a block. Restrict the
    // fallback to Deep Freeze blocks: other destruction paths already have
    // dedicated handlers, and some normal setBlock operations are not destruction.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFragileIceDestroy(BlockDestroyEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || event.isCancelled()
                || !isFragileIce(event.getBlock().getType())) {
            return;
        }
        observeIceChange(event.getBlock(), event.getNewState(), ChangeAction.BLOCK_FADE,
                new Actor(SYSTEM_UUID, "Natural Ice Break"), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockForm(BlockFormEvent event) {
        if (BlockLoggingSuppression.isSuppressed()
                || event instanceof BlockSpreadEvent
                || event instanceof EntityBlockFormEvent) {
            return;
        }
        logBlockAfterServerAppliesChange(event.getBlock(), ChangeAction.BLOCK_FORM, "Natural Block Form");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onEntityBlockForm(EntityBlockFormEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        Actor actor = actorForEntity(event.getEntity(), "Entity Block Form");
        logBlockAfterServerAppliesChange(
                event.getBlock(),
                ChangeAction.ENTITY_BLOCK_FORM,
                actor.uuid(),
                actor.name()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onLeavesDecay(LeavesDecayEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        logBlockAfterServerAppliesChange(event.getBlock(), ChangeAction.LEAVES_DECAY, "Leaves Decay");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onStructureGrow(StructureGrowEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        if (event.isFromBonemeal()) {
            fertilizationDeduplicator.rememberBonemealedStructure(Bukkit.getCurrentTick(), event.getBlocks());
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = captureBeforeStates(event.getBlocks());
        Player player = event.getPlayer();
        String actorName = event.isFromBonemeal() ? "Fertilized Structure Growth" : "Natural Structure Growth";
        if (player == null) {
            logAfterServerAppliesChange(beforeStates, ChangeAction.STRUCTURE_GROW, actorName);
        } else {
            logAfterServerAppliesChange(
                    beforeStates,
                    ChangeAction.STRUCTURE_GROW,
                    player.getUniqueId().toString(),
                    player.getName()
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockFertilize(BlockFertilizeEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        long tick = Bukkit.getCurrentTick();
        List<BlockState> states = fertilizationDeduplicator.excludeBonemealedStructureBlocks(
                tick, event.getBlocks());
        Player player = event.getPlayer();
        // Paper captures the result of dispenser growth and emits a null-player
        // fertilization list after individual growth/spread and structure events.
        // Keep non-overlapping blocks; earlier captures own the overlapping ones.
        if (player == null && event.getBlock() != null && observedDispenseTarget(event.getBlock())) {
            Set<BlockPosition> alreadyCaptured = dispenseEvents.primaryPositions;
            states = states.stream()
                    .filter(state -> !alreadyCaptured.contains(positionOf(state.getBlock())))
                    .toList();
        }
        Map<BlockPosition, CapturedBlockState> beforeStates = captureBeforeStates(states);
        if (player == null) {
            logAfterServerAppliesChange(beforeStates, ChangeAction.FERTILIZE, "Fertilization");
        } else {
            logAfterServerAppliesChange(
                    beforeStates,
                    ChangeAction.FERTILIZE,
                    player.getUniqueId().toString(),
                    player.getName()
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || event.isCancelled()) {
            return;
        }

        Actor actor = actorForEntity(event.getEntity(), "Entity Block Change");
        // CrackingIceBlock fires EntityChangeBlockEvent followed by BlockFadeEvent
        // for the same crack. Retain the explicit actor only when that exact
        // transition is subsequently observed; a cancelled fade remains a no-op.
        if (isFragileIce(event.getBlock().getType())) {
            observeIceChange(event.getBlock(), event.getBlockData(),
                    ChangeAction.ENTITY_CHANGE_BLOCK, actor, 3);
            return;
        }
        logBlockAfterServerAppliesChange(
                event.getBlock(),
                ChangeAction.ENTITY_CHANGE_BLOCK,
                actor.uuid(),
                actor.name()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onPlayerInteract(PlayerInteractEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK && event.getAction() != Action.PHYSICAL) {
            return;
        }
        if (event.useInteractedBlock() == Event.Result.DENY && event.useItemInHand() == Event.Result.DENY) {
            return;
        }

        Block clickedBlock = event.getClickedBlock();
        if (clickedBlock == null) {
            return;
        }

        Material material = clickedBlock.getType();
        // Buttons and pressure plates have intentionally transient block states.
        // They still initiate real mechanisms even though their temporary
        // state changes do not belong in historical block logs.
        if (isDirectActivation(material, event.getAction())
                && event.useInteractedBlock() != Event.Result.DENY && event.getPlayer() != null) {
            Player activator = event.getPlayer();
            causalChains.playerActivated(causalPosition(clickedBlock),
                    activator.getUniqueId().toString(), activator.getName(), System.currentTimeMillis());
        }
        if (material == Material.TNT && plugin.getConfig().getBoolean("log-explosions", true)) {
            return;
        }
        if (material == Material.DRAGON_EGG || isTransientInteraction(material)) {
            return;
        }

        BlockData blockData = clickedBlock.getBlockData();
        BlockState blockState = clickedBlock.getState();
        if (blockState instanceof InventoryHolder
                && !hasStructuralInventoryInteraction(material)) {
            return;
        }

        Player player = event.getPlayer();
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureInteractionBefore(beforeStates, clickedBlock, blockData, blockState);
        logAfterServerAppliesChange(
                beforeStates,
                ChangeAction.PLAYER_INTERACT,
                player.getUniqueId().toString(),
                player.getName()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlayerTakeLecternBook(PlayerTakeLecternBookEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        Lectern lectern = event.getLectern();
        Player player = event.getPlayer();
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureInteractionBefore(beforeStates, lectern.getBlock(), lectern.getBlockData(), lectern);
        logAfterServerAppliesChange(
                beforeStates,
                ChangeAction.PLAYER_INTERACT,
                player.getUniqueId().toString(),
                player.getName()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onLiquidFlow(BlockFromToEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        Material sourceType = event.getBlock().getType();
        if (sourceType == Material.DRAGON_EGG) {
            Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
            captureBefore(beforeStates, event.getBlock());
            captureBefore(beforeStates, event.getToBlock());
            logAfterServerAppliesChange(
                    beforeStates,
                    ChangeAction.DRAGON_EGG_TELEPORT,
                    "Dragon Egg Teleport"
            );
            return;
        }

        if (!plugin.getConfig().getBoolean("log-liquid-flow", true) || !isLiquid(sourceType)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureBefore(beforeStates, event.getBlock());
        captureBefore(beforeStates, event.getToBlock());
        logAfterServerAppliesChange(beforeStates, ChangeAction.LIQUID_FLOW, readableEnum(sourceType.name()) + " Flow");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onBlockBrokenByBlock(BlockBreakBlockEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }

        Block source = event.getSource();
        Material sourceType = source.getType();
        boolean liquidCause = isLiquid(sourceType);
        boolean pistonCause = isPiston(sourceType);
        if (!liquidCause && !pistonCause) {
            return;
        }
        Block broken = event.getBlock();
        // Honor the dedicated category even when its logging is disabled.
        BlockPosition brokenPosition = positionOf(broken);
        long tick = Bukkit.getCurrentTick();
        if (observedDispenseTarget(broken)) {
            claimDispensePrimary(brokenPosition, new CapturedBlockState(broken.getBlockData().getAsString(),
                    BlockEntitySnapshot.capture(broken)), tick);
        } else {
            rememberDispensePrimary(Set.of(brokenPosition), tick);
        }
        // A generic destroy event can precede this source-specific event. Claim
        // the coordinate even when its explicit logging category is disabled.
        if (isFragileIce(broken.getType())) {
            rememberIcePrimary(positionOf(broken),
                    new CapturedBlockState(broken.getBlockData().getAsString(), null),
                    Bukkit.getCurrentTick());
        }
        if ((liquidCause && !plugin.getConfig().getBoolean("log-liquid-flow", true))
                || (pistonCause && !plugin.getConfig().getBoolean("log-pistons", true))) {
            return;
        }

        ChangeAction action = pistonCause ? ChangeAction.PISTON_BREAK : ChangeAction.LIQUID_BREAK;
        String actorName = pistonCause ? "Piston Break" : readableEnum(sourceType.name()) + " Break";
        CausalAttribution attributed = pistonCause
                ? causalChains.observedAt(causalPosition(source), System.currentTimeMillis(), "PISTON_BREAK")
                : null;
        logNow(broken, action, SYSTEM_UUID, actorName, broken.getBlockData().getAsString(),
                AIR_DATA, BlockEntitySnapshot.capture(broken), null, attributed);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPistonExtend(BlockPistonExtendEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-pistons", true)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = capturePistonAffectedBlocks(
                event.getBlock(), event.getDirection(), event.getBlocks());
        CausalAttribution attributed = causalChains.piston(causalPosition(event.getBlock()),
                event.getBlocks().stream().map(this::causalPosition).toList(),
                event.getBlocks().stream().filter(block -> block.getType() == Material.TNT)
                        .map(this::causalPosition).toList(),
                event.getDirection().getModX(), event.getDirection().getModY(),
                event.getDirection().getModZ(), System.currentTimeMillis());
        logAfterServerAppliesChange(beforeStates, ChangeAction.PISTON_EXTEND,
                SYSTEM_UUID, "Piston Extend", attributed);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPistonRetract(BlockPistonRetractEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (!plugin.getConfig().getBoolean("log-pistons", true)) {
            return;
        }

        Map<BlockPosition, CapturedBlockState> beforeStates = capturePistonAffectedBlocks(
                event.getBlock(), event.getDirection(), event.getBlocks());
        CausalAttribution attributed = causalChains.piston(causalPosition(event.getBlock()),
                event.getBlocks().stream().map(this::causalPosition).toList(),
                event.getBlocks().stream().filter(block -> block.getType() == Material.TNT)
                        .map(this::causalPosition).toList(),
                event.getDirection().getModX(), event.getDirection().getModY(),
                event.getDirection().getModZ(), System.currentTimeMillis());
        logAfterServerAppliesChange(beforeStates, ChangeAction.PISTON_RETRACT,
                SYSTEM_UUID, "Piston Retract", attributed);
    }

    private Map<BlockPosition, CapturedBlockState> capturePistonAffectedBlocks(
            Block pistonBlock, org.bukkit.block.BlockFace direction, Iterable<Block> movedBlocks) {
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();

        captureBefore(beforeStates, pistonBlock);
        captureBefore(beforeStates, pistonBlock.getRelative(direction));
        captureBefore(beforeStates, pistonBlock.getRelative(direction, 2));

        for (Block movedBlock : movedBlocks) {
            captureBefore(beforeStates, movedBlock);
            captureBefore(beforeStates, movedBlock.getRelative(direction));
            captureBefore(beforeStates, movedBlock.getRelative(direction.getOppositeFace()));
        }

        return beforeStates;
    }

    private void logAfterServerAppliesChange(Map<BlockPosition, CapturedBlockState> beforeStates,
                                             ChangeAction action, String actorName) {
        logAfterServerAppliesChange(beforeStates, action, SYSTEM_UUID, actorName);
    }

    private void logBlockAfterServerAppliesChange(Block block, ChangeAction action, String actorName) {
        logBlockAfterServerAppliesChange(block, action, SYSTEM_UUID, actorName);
    }

    private void logBlockAfterServerAppliesChange(
            Block block, ChangeAction action, String actorUuid, String actorName
    ) {
        logBlockAfterServerAppliesChange(block, action, actorUuid, actorName, null);
    }

    private void logBlockAfterServerAppliesChange(
            Block block, ChangeAction action, String actorUuid, String actorName,
            CausalAttribution attribution
    ) {
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        captureBefore(beforeStates, block);
        logAfterServerAppliesChange(beforeStates, action, actorUuid, actorName, attribution);
    }

    private void logAfterServerAppliesChange(Map<BlockPosition, CapturedBlockState> beforeStates,
                                             ChangeAction action, String actorUuid, String actorName) {
        logAfterServerAppliesChange(beforeStates, action, actorUuid, actorName, null);
    }

    private void logAfterServerAppliesChange(Map<BlockPosition, CapturedBlockState> beforeStates,
                                             ChangeAction action, String actorUuid, String actorName,
                                             CausalAttribution attribution) {
        long generation = database.maintenanceObservationGeneration();
        if (BlockLoggingSuppression.isSuppressed() || database.maintenanceWritesPaused() || beforeStates.isEmpty()) {
            return;
        }

        long happenedAt = System.currentTimeMillis();
        long serverTick = Bukkit.getCurrentTick();
        rememberIcePrimary(beforeStates, serverTick);
        rememberDispensePrimary(beforeStates, serverTick);
        Bukkit.getScheduler().runTask(
                plugin,
                () -> {
                    if (!observationCurrent(generation)) return;
                    writeCapturedChanges(
                        beforeStates,
                        happenedAt,
                        serverTick,
                        action,
                        actorUuid,
                        actorName,
                        attribution
                    );
                }
        );
    }

    private boolean observationCurrent(long generation) {
        return !database.maintenanceWritesPaused()
                && generation == database.maintenanceObservationGeneration();
    }

    private void flushPlayerBreak(UUID playerUuid, PendingPlayerBreak pendingBreak) {
        if (!pendingPlayerBreaks.remove(playerUuid, pendingBreak) || !observationCurrent(pendingBreak.generation)) {
            return;
        }

        writeCapturedChanges(
                pendingBreak.beforeStates,
                pendingBreak.happenedAt,
                pendingBreak.serverTick,
                ChangeAction.BREAK,
                pendingBreak.actorUuid,
                pendingBreak.actorName
        );
    }

    private void writeCapturedChanges(
            Map<BlockPosition, CapturedBlockState> beforeStates,
            long happenedAt, long serverTick, ChangeAction action,
            String actorUuid, String actorName
    ) {
        writeCapturedChanges(beforeStates, happenedAt, serverTick, action, actorUuid, actorName, null);
    }

    private void writeCapturedChanges(
            Map<BlockPosition, CapturedBlockState> beforeStates,
            long happenedAt, long serverTick, ChangeAction action,
            String actorUuid, String actorName, CausalAttribution attribution
    ) {
        for (Map.Entry<BlockPosition, CapturedBlockState> entry : beforeStates.entrySet()) {
            BlockPosition position = entry.getKey();
            World world = Bukkit.getWorld(position.worldName());
            if (world == null) {
                continue;
            }

            CapturedBlockState before = entry.getValue();
            Block afterBlock = world.getBlockAt(
                    position.x(),
                    position.y(),
                    position.z()
            );
            String afterData = afterBlock.getBlockData().getAsString();
            boolean structuralChange = !before.blockData().equals(afterData);
            if (before.requireStructuralChange() && !structuralChange) {
                continue;
            }

            byte[] afterEntityData = BlockEntitySnapshot.capture(afterBlock);
            // Playlist mode is derived from the chest above; playback-only
            // changes must not turn into player-owned history.
            if (action == ChangeAction.PLAYER_INTERACT
                    && JukeboxRollbackSafety.isJukebox(before.blockData())
                    && JukeboxRollbackSafety.isJukebox(afterData)
                    && JukeboxRollbackSafety.withoutPlaylistMode(before.blockData())
                            .equals(JukeboxRollbackSafety.withoutPlaylistMode(afterData))
                    && BlockEntitySnapshot.equivalent(before.entityData(), afterEntityData)) {
                continue;
            }
            if (!structuralChange && (Arrays.equals(before.entityData(), afterEntityData)
                    || BlockEntitySnapshot.equivalentIgnoringPlaylistChestLink(before.entityData(), afterEntityData))) {
                continue;
            }

            boolean playlistInteraction = action == ChangeAction.PLAYER_INTERACT
                    && (JukeboxRollbackSafety.isPlaylist(before.blockData())
                        || JukeboxRollbackSafety.isPlaylist(afterData));
            database.insertAsync(new BlockChange(
                    happenedAt,
                    serverTick,
                    playlistInteraction ? SYSTEM_UUID : actorUuid,
                    playlistInteraction ? "Jukebox Playlist" : actorName,
                    position.worldName(),
                    position.x(),
                    position.y(),
                    position.z(),
                    action,
                    before.blockData(),
                    afterData,
                    before.entityData(),
                    afterEntityData
            ).withCausalAttribution(attribution));
        }
    }

    private void logNow(Block block, ChangeAction action, String actorUuid, String actorName,
                        String beforeData, String afterData, byte[] beforeEntityData, byte[] afterEntityData) {
        logNow(block, action, actorUuid, actorName, beforeData, afterData,
                beforeEntityData, afterEntityData, null);
    }

    private void logNow(Block block, ChangeAction action, String actorUuid, String actorName,
                        String beforeData, String afterData, byte[] beforeEntityData, byte[] afterEntityData,
                        CausalAttribution attribution) {
        if (BlockLoggingSuppression.isSuppressed()
                || (beforeData.equals(afterData) && Arrays.equals(beforeEntityData, afterEntityData))) {
            return;
        }

        // Ordinary immediate edits need no dispenser bookkeeping when there
        // are no observations to arbitrate (including server-free unit tests).
        if (dispenseEvents != null && !dispenseEvents.observations.isEmpty()) {
            claimPendingDispense(positionOf(block), new CapturedBlockState(beforeData, beforeEntityData),
                    Bukkit.getCurrentTick());
        }
        if (isFragileIceData(beforeData)) {
            rememberIcePrimary(positionOf(block), new CapturedBlockState(beforeData, beforeEntityData),
                    Bukkit.getCurrentTick());
        }
        database.insertAsync(new BlockChange(
                System.currentTimeMillis(),
                actorUuid,
                actorName,
                block.getWorld().getName(),
                block.getX(),
                block.getY(),
                block.getZ(),
                action,
                beforeData,
                afterData,
                beforeEntityData,
                afterEntityData
        ).withCausalAttribution(attribution));
    }

    private DispenseBatch dispenseBatch(long tick) {
        long generation = database.maintenanceObservationGeneration();
        if (dispenseEvents == null || dispenseEvents.tick != tick || dispenseEvents.generation != generation) {
            dispenseEvents = new DispenseBatch(tick, generation);
        }
        return dispenseEvents;
    }

    private void rememberDispensePrimary(Iterable<BlockPosition> positions, long tick) {
        DispenseBatch batch = dispenseBatch(tick);
        if (batch.overflow) {
            return;
        }
        for (BlockPosition position : positions) {
            if (batch.primaryPositions.size() >= MAX_DISPENSE_TRACKED_POSITIONS
                    && !batch.primaryPositions.contains(position)) {
                // Fail closed on unusually large event bursts, rather than
                // losing overlap evidence and inventing dispenser ownership.
                batch.overflow = true;
                batch.primaryPositions.clear();
                batch.observations.clear();
                return;
            }
            batch.primaryPositions.add(position);
        }
    }

    private void rememberDispensePrimary(Map<BlockPosition, CapturedBlockState> states, long tick) {
        for (Map.Entry<BlockPosition, CapturedBlockState> entry : states.entrySet()) {
            claimDispensePrimary(entry.getKey(), entry.getValue(), tick);
        }
    }

    private void claimDispensePrimary(BlockPosition position, CapturedBlockState actualBefore, long tick) {
        DispenseBatch batch = dispenseBatch(tick);
        if (!batch.overflow && !batch.primaryPositions.contains(position)) {
            DispenseObservation observation = batch.observations.get(position);
            if (observation != null && actualBefore != null
                    && Bukkit.getWorld(position.worldName()) == observation.world()) {
                // A subsequent specific event can see a distinct intermediate
                // state (e.g. air -> dispensed lava -> obsidian). Save the
                // observed first transition before claiming the coordinate.
                // If the pre-states match, there is nothing extra to record.
                recordDispenseChange(batch, position, observation, actualBefore);
            }
        }
        rememberDispensePrimary(Set.of(position), tick);
    }

    private void claimPendingDispense(BlockPosition position, CapturedBlockState actualBefore, long tick) {
        // Immediate edits before a dispense are distinct; edits after an
        // observation retain any already observed intermediate transition.
        if (dispenseEvents != null && dispenseEvents.tick == tick
                && dispenseEvents.observations.containsKey(position)) {
            claimDispensePrimary(position, actualBefore, tick);
        }
    }

    private boolean observedDispenseTarget(Block block) {
        return dispenseEvents != null && dispenseEvents.tick == Bukkit.getCurrentTick()
                && observationCurrent(dispenseEvents.generation) && !dispenseEvents.overflow && dispenseEvents.observations.containsKey(positionOf(block));
    }

    private void flushDispenseChanges(DispenseBatch batch) {
        try {
            if (batch.overflow || !observationCurrent(batch.generation)) {
                return;
            }
            for (Map.Entry<BlockPosition, DispenseObservation> entry : batch.observations.entrySet()) {
                BlockPosition position = entry.getKey();
                DispenseObservation observation = entry.getValue();
                if (batch.primaryPositions.contains(position)) {
                    continue;
                }
                World world = Bukkit.getWorld(position.worldName());
                if (world == null || world != observation.world()
                        || !world.isChunkLoaded(position.x() >> 4, position.z() >> 4)) {
                    continue;
                }
                Block block = world.getBlockAt(position.x(), position.y(), position.z());
                String after = block.getBlockData().getAsString();
                if (!observation.before().blockData().equals(after)) {
                    recordDispenseChange(batch, position, observation,
                            new CapturedBlockState(after, BlockEntitySnapshot.capture(block)));
                }
            }
        } finally {
            batch.observations.clear();
            batch.primaryPositions.clear();
            if (dispenseEvents == batch) {
                dispenseEvents = null;
            }
        }
    }

    private void recordDispenseChange(DispenseBatch batch, BlockPosition position,
                                      DispenseObservation observation, CapturedBlockState result) {
        CapturedBlockState before = observation.before();
        String after = result.blockData();
        // Inventory-only transfers, unsuccessful attempts, and visual effects
        // are not world block changes. The admission gate also checks writes.
        if (!observationCurrent(batch.generation) || before.blockData().equals(after)) {
            return;
        }
        boolean bucket = observation.item() != null && (observation.item() == Material.BUCKET
                || isPlaceableBucket(observation.item()));
        boolean fluid = fluidStateChanged(before.blockData(), after);
        if ((bucket || fluid) && !plugin.getConfig().getBoolean("log-liquid-flow", true)) {
            return;
        }
        if ((fireStateChanged(before.blockData(), after)
                || observation.item() == Material.FLINT_AND_STEEL
                || observation.item() == Material.FIRE_CHARGE)
                && !plugin.getConfig().getBoolean("log-fire-spread", true)) {
            return;
        }
        ChangeAction action = ChangeAction.DISPENSER_BLOCK_CHANGE;
        String actorName = "Dispenser";
        if (bucket && fluid) {
            boolean removing = observation.item() == Material.BUCKET;
            action = removing ? ChangeAction.DISPENSER_LIQUID_REMOVE : ChangeAction.DISPENSER_LIQUID_PLACE;
            actorName = removing ? "Dispenser Bucket Removal"
                    : "Dispenser: " + readableEnum(observation.item().name());
        }
        // BlockDispenseEvent identifies a machine, not its owner.
        database.insertAsync(new BlockChange(observation.happenedAt(), batch.tick,
                SYSTEM_UUID, actorName, position.worldName(), position.x(), position.y(),
                position.z(), action, before.blockData(), after, before.entityData(), result.entityData()));
    }

    private static String dataMaterial(String data) {
        int bracket = data.indexOf('[');
        return bracket < 0 ? data : data.substring(0, bracket);
    }

    private static boolean fluidStateChanged(String before, String after) {
        return fluidData(before) || fluidData(after)
                || before.contains("waterlogged=true") != after.contains("waterlogged=true");
    }

    private static boolean fluidData(String data) {
        return switch (dataMaterial(data)) {
            case "minecraft:water", "minecraft:lava", "minecraft:powder_snow" -> true;
            default -> false;
        };
    }

    private static boolean fireStateChanged(String before, String after) {
        String beforeMaterial = dataMaterial(before);
        String afterMaterial = dataMaterial(after);
        return beforeMaterial.equals("minecraft:fire") || beforeMaterial.equals("minecraft:soul_fire")
                || afterMaterial.equals("minecraft:fire") || afterMaterial.equals("minecraft:soul_fire")
                || ((beforeMaterial.endsWith("campfire") || beforeMaterial.endsWith("candle")
                || beforeMaterial.endsWith("candle_cake"))
                && before.contains("lit=true") != after.contains("lit=true"));
    }

    private static final class DispenseBatch {
        private final long tick;
        private final long generation;
        private final Set<BlockPosition> primaryPositions = new HashSet<>();
        private final Map<BlockPosition, DispenseObservation> observations = new LinkedHashMap<>();
        private boolean scheduled;
        private boolean overflow;

        private DispenseBatch(long tick, long generation) {
            this.tick = tick;
            this.generation = generation;
        }
    }

    private record DispenseObservation(World world, CapturedBlockState before, Material item, long happenedAt) {
    }

    private static boolean isFragileIce(Material material) {
        return material == Material.BRITTLE_ICE || material == Material.ICICLE
                || material == Material.ICE_CRYSTAL;
    }

    private static boolean isFragileIceData(String data) {
        int properties = data.indexOf('[');
        String material = properties < 0 ? data : data.substring(0, properties);
        return material.equals("minecraft:brittle_ice") || material.equals("minecraft:icicle")
                || material.equals("minecraft:ice_crystal");
    }

    private IceEventBatch iceBatch(long tick) {
        long generation = database.maintenanceObservationGeneration();
        if (iceEvents == null || iceEvents.tick != tick || iceEvents.generation != generation) {
            iceEvents = new IceEventBatch(tick, generation);
        }
        return iceEvents;
    }

    private void rememberIcePrimary(Map<BlockPosition, CapturedBlockState> states, long tick) {
        for (Map.Entry<BlockPosition, CapturedBlockState> entry : states.entrySet()) {
            rememberIcePrimary(entry.getKey(), entry.getValue(), tick);
        }
    }

    private void rememberIcePrimary(BlockPosition position, CapturedBlockState state, long tick) {
        if (state != null && isFragileIceData(state.blockData())) {
            iceBatch(tick).primaryPositions.add(position);
        }
    }

    private void observeIceChange(Block block, BlockData expected, ChangeAction action, Actor actor, int priority) {
        // A paused event must not be replayed after maintenance is cancelled.
        // insertAsync also enforces the database admission barrier at flush time.
        if (database.maintenanceWritesPaused() || expected == null) {
            return;
        }
        String before = block.getBlockData().getAsString();
        String after = expected.getAsString();
        if (before.equals(after)) {
            return;
        }
        IceEventBatch batch = iceBatch(Bukkit.getCurrentTick());
        BlockPosition position = positionOf(block);
        claimDispensePrimary(position, new CapturedBlockState(before, null), batch.tick);
        IceTransition transition = new IceTransition(position, before, after);
        IceObservation candidate = new IceObservation(block.getWorld(), System.currentTimeMillis(),
                action, actor, priority);
        IceObservation previous = batch.observations.get(transition);
        if (previous == null || priority > previous.priority()) {
            batch.observations.put(transition, candidate);
        } else if (priority == previous.priority() && !actor.equals(previous.actor())) {
            // Two conflicting equally specific causes are not reliable ownership.
            batch.observations.put(transition, new IceObservation(previous.world(),
                    previous.happenedAt(), ChangeAction.BLOCK_FADE,
                    new Actor(SYSTEM_UUID, "Ambiguous Ice Change"), priority));
        }
        if (!batch.scheduled) {
            batch.scheduled = true;
            Bukkit.getScheduler().runTask(plugin, () -> flushIceChanges(batch));
        }
    }

    private void flushIceChanges(IceEventBatch batch) {
        try {
            if (!observationCurrent(batch.generation)) return;
            // For each coordinate, only accept an exact observed result. In the rare
            // case of multiple distinct intended transitions at one coordinate in a
            // tick, prefer the last matching observation, not speculative history.
            Map<BlockPosition, Map.Entry<IceTransition, IceObservation>> confirmed = new LinkedHashMap<>();
            for (Map.Entry<IceTransition, IceObservation> entry : batch.observations.entrySet()) {
                IceTransition transition = entry.getKey();
                BlockPosition position = transition.position();
                if (batch.primaryPositions.contains(position)) {
                    continue;
                }
                World world = Bukkit.getWorld(position.worldName());
                if (world == null || world != entry.getValue().world()
                        || !world.isChunkLoaded(position.x() >> 4, position.z() >> 4)) {
                    continue;
                }
                Block after = world.getBlockAt(position.x(), position.y(), position.z());
                if (transition.after().equals(after.getBlockData().getAsString())) {
                    confirmed.put(position, entry);
                }
            }
            for (Map.Entry<IceTransition, IceObservation> entry : confirmed.values()) {
                IceTransition transition = entry.getKey();
                IceObservation observation = entry.getValue();
                BlockPosition position = transition.position();
                // All supported pre-states here are non-block-entity ice blocks.
                database.insertAsync(new BlockChange(observation.happenedAt(), batch.tick,
                        observation.actor().uuid(), observation.actor().name(), position.worldName(),
                        position.x(), position.y(), position.z(), observation.action(),
                        transition.before(), transition.after(), null,
                        BlockEntitySnapshot.capture(observation.world().getBlockAt(position.x(), position.y(), position.z()))));
            }
        } finally {
            // Do not keep unloaded World references after a batch completes.
            // A newer tick may already own iceEvents; leave it intact.
            batch.observations.clear();
            batch.primaryPositions.clear();
            if (iceEvents == batch) {
                iceEvents = null;
            }
        }
    }

    private static final class IceEventBatch {
        private final long tick;
        private final long generation;
        private final Set<BlockPosition> primaryPositions = new HashSet<>();
        private final Map<IceTransition, IceObservation> observations = new LinkedHashMap<>();
        private boolean scheduled;

        private IceEventBatch(long tick, long generation) {
            this.tick = tick;
            this.generation = generation;
        }
    }

    private record IceTransition(BlockPosition position, String before, String after) {
    }

    private record IceObservation(World world, long happenedAt, ChangeAction action, Actor actor, int priority) {
    }

    private void captureLiquidBefore(Map<BlockPosition, CapturedBlockState> beforeStates, Block block) {
        if (isLiquid(block.getType())) {
            captureBefore(beforeStates, block);
        }
    }

    private void captureBefore(Map<BlockPosition, CapturedBlockState> beforeStates, Block block) {
        beforeStates.putIfAbsent(
                positionOf(block),
                new CapturedBlockState(block.getBlockData().getAsString(), BlockEntitySnapshot.capture(block))
        );
    }

    private Map<BlockPosition, CapturedBlockState> captureBeforeStates(Iterable<BlockState> states) {
        Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();
        for (BlockState state : states) {
            captureBefore(beforeStates, state.getBlock());
        }
        return beforeStates;
    }

    private void captureInteractionBefore(
            Map<BlockPosition, CapturedBlockState> beforeStates,
            Block block,
            BlockData blockData,
            BlockState state
    ) {
        beforeStates.putIfAbsent(
                positionOf(block),
                new CapturedBlockState(
                        blockData.getAsString(),
                        BlockEntitySnapshot.capture(state),
                        state instanceof InventoryHolder && !(state instanceof org.bukkit.block.Jukebox)
                )
        );

        Block pairedBlock = null;
        if (blockData instanceof Door door) {
            pairedBlock = block.getRelative(
                    door.getHalf() == Bisected.Half.TOP ? BlockFace.DOWN : BlockFace.UP
            );
        } else if (blockData instanceof Bed bed) {
            pairedBlock = block.getRelative(
                    bed.getPart() == Bed.Part.FOOT
                            ? bed.getFacing()
                            : bed.getFacing().getOppositeFace()
            );
        }

        if (pairedBlock != null) {
            BlockData pairedData = pairedBlock.getBlockData();
            BlockState pairedState = pairedBlock.getState();
            beforeStates.putIfAbsent(
                    positionOf(pairedBlock),
                    new CapturedBlockState(
                            pairedData.getAsString(),
                            BlockEntitySnapshot.capture(pairedState),
                            pairedState instanceof InventoryHolder
                    )
            );
        }
    }

    private boolean isTransientInteraction(Material material) {
        if (material == null) {
            return false;
        }

        String name = material.name();
        return material == Material.TRIPWIRE
                || name.endsWith("_BUTTON")
                || name.endsWith("_PRESSURE_PLATE")
                || name.endsWith("_BED");
    }

    private boolean hasStructuralInventoryInteraction(Material material) {
        return material == Material.LECTERN
                || material == Material.CHISELED_BOOKSHELF
                || material == Material.JUKEBOX;
    }

    private BlockPosition positionOf(Block block) {
        return new BlockPosition(
                block.getWorld().getName(),
                block.getX(),
                block.getY(),
                block.getZ()
        );
    }

    private boolean isFire(Material material) {
        return material == Material.FIRE || material == Material.SOUL_FIRE;
    }

    private boolean isLiquid(Material material) {
        return material == Material.WATER || material == Material.LAVA;
    }

    private boolean isPiston(Material material) {
        return material == Material.PISTON || material == Material.STICKY_PISTON || material == Material.PISTON_HEAD || material == Material.MOVING_PISTON;
    }

    private boolean isPlaceableBucket(Material material) {
        return material.name().endsWith("_BUCKET") && material != Material.MILK_BUCKET;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onRedstonePower(BlockRedstoneEvent event) {
        if (BlockLoggingSuppression.isSuppressed()) {
            return;
        }
        if (isMechanism(event.getBlock().getType())) {
            causalChains.redstone(causalPosition(event.getBlock()),
                    System.currentTimeMillis(), event.getNewCurrent() > 0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTntSpawn(EntitySpawnEvent event) {
        if (BlockLoggingSuppression.isSuppressed() || !(event.getEntity() instanceof TNTPrimed tnt)) {
            return;
        }
        long now = System.currentTimeMillis();
        CausalChainTracker.Position position = causalPosition(tnt.getLocation().getBlock());
        CausalAttribution linked = null;
        Entity source = tnt.getSource();
        if (source != null && source.getUniqueId() != null) {
            linked = causalChains.chainedEntity(source.getUniqueId(), tnt.getUniqueId(), position, now);
        }
        if (linked == null) {
            linked = causalChains.spawnedTnt(position, tnt.getUniqueId(), now);
        }
        if (linked == null && source != null) {
            CausalAttribution direct = attributionFromEntity(source, "TNT_SOURCE");
            if (direct != null) {
                causalChains.prime(position, null, source.getUniqueId(), direct, now);
                causalChains.spawnedTnt(position, tnt.getUniqueId(), now);
            }
        }
    }

    @EventHandler
    void onWorldUnload(WorldUnloadEvent event) {
        causalChains.unloadWorld(event.getWorld().getName());
    }

    void clearCausalAttribution() {
        causalChains.clear();
    }

    private CausalChainTracker.Position causalPosition(Block block) {
        return new CausalChainTracker.Position(block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ());
    }

    private boolean isDirectActivation(Material material, Action action) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        if (action == Action.RIGHT_CLICK_BLOCK) {
            return material == Material.LEVER || name.endsWith("_BUTTON");
        }
        if (action == Action.PHYSICAL) {
            return name.endsWith("_PRESSURE_PLATE");
        }
        return false;
    }

    private boolean isMechanism(Material material) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        return material == Material.LEVER || name.endsWith("_BUTTON")
                || name.endsWith("_PRESSURE_PLATE") || material == Material.REDSTONE_WIRE
                || material == Material.REDSTONE_TORCH || material == Material.REDSTONE_WALL_TORCH
                || material == Material.REPEATER || material == Material.COMPARATOR
                || material == Material.OBSERVER || material == Material.PISTON
                || material == Material.STICKY_PISTON || material == Material.TNT
                || material == Material.TRIPWIRE_HOOK || material == Material.TARGET;
    }

    private CausalAttribution attributionFromEntity(Entity source, String cause) {
        Actor player = playerActorForCause(source, new HashSet<>());
        if (player == null) {
            return null;
        }
        return new CausalAttribution(player.uuid(), player.name(),
                UUID.randomUUID().toString(), cause);
    }

    private Actor physicalEntityActor(Entity entity, String label) {
        if (entity == null) {
            return new Actor(SYSTEM_UUID, label);
        }
        if (entity instanceof Player player) {
            return new Actor(player.getUniqueId().toString(), player.getName());
        }
        return new Actor(entity.getUniqueId() == null ? SYSTEM_UUID : entity.getUniqueId().toString(),
                label + ": " + (entity.getType() == null ? "Entity" : readableEnum(entity.getType().name())));
    }

    private Actor physicalTntActor(TNTPrimeEvent event) {
        String label = "TNT Prime: " + readableEnum(event.getCause().name());
        if (event.getPrimingEntity() != null) {
            return physicalEntityActor(event.getPrimingEntity(), label);
        }
        if (event.getPrimingBlock() != null) {
            return new Actor(SYSTEM_UUID, label + ": "
                    + readableEnum(event.getPrimingBlock().getType().name()));
        }
        return new Actor(SYSTEM_UUID, label);
    }

    private Actor actorForTntPrime(TNTPrimeEvent event) {
        String causeLabel = "TNT Prime: " + readableEnum(event.getCause().name());
        Entity primingEntity = event.getPrimingEntity();
        if (primingEntity != null) {
            return actorForEntity(primingEntity, causeLabel);
        }

        Block primingBlock = event.getPrimingBlock();
        if (primingBlock != null) {
            return new Actor(
                    SYSTEM_UUID,
                    causeLabel + ": " + readableEnum(primingBlock.getType().name())
            );
        }
        return new Actor(SYSTEM_UUID, causeLabel);
    }

    private Actor actorForEntity(Entity entity, String causeLabel) {
        if (entity == null) {
            return new Actor(SYSTEM_UUID, causeLabel);
        }
        Actor playerCause = playerActorForCause(entity, new HashSet<>());
        if (playerCause != null) {
            return playerCause;
        }
        return new Actor(
                entity.getUniqueId().toString(),
                causeLabel + ": " + readableEnum(entity.getType().name())
        );
    }

    private Actor playerActorForCause(Entity entity, Set<UUID> visited) {
        if (entity == null) {
            return null;
        }
        if (entity instanceof Player player) {
            return new Actor(player.getUniqueId().toString(), player.getName());
        }
        Entity causalEntity = null;
        if (entity instanceof Projectile projectile) {
            Object shooter = projectile.getShooter();
            if (shooter instanceof Player player) {
                return new Actor(player.getUniqueId().toString(), player.getName());
            }
            if (shooter instanceof Entity shooterEntity) {
                causalEntity = shooterEntity;
            }
        } else if (entity instanceof TNTPrimed tnt) {
            Entity source = tnt.getSource();
            if (source instanceof Player player) {
                return new Actor(player.getUniqueId().toString(), player.getName());
            }
            causalEntity = source;
        }

        if (causalEntity == null || !visited.add(entity.getUniqueId())) {
            return null;
        }
        return playerActorForCause(causalEntity, visited);
    }

    private String readableEnum(String enumName) {
        String lower = enumName.toLowerCase(Locale.ROOT).replace('_', ' ');
        StringBuilder builder = new StringBuilder(lower.length());
        boolean capitalizeNext = true;
        for (char character : lower.toCharArray()) {
            if (Character.isWhitespace(character)) {
                builder.append(character);
                capitalizeNext = true;
            } else if (capitalizeNext) {
                builder.append(Character.toUpperCase(character));
                capitalizeNext = false;
            } else {
                builder.append(character);
            }
        }
        return builder.toString();
    }

    private static final class PendingPlayerBreak {
        private final long happenedAt;
        private final long serverTick;
        private final long generation;
        private final String actorUuid;
        private final String actorName;
        private final Map<BlockPosition, CapturedBlockState> beforeStates = new LinkedHashMap<>();

        private PendingPlayerBreak(
                long happenedAt,
                long serverTick,
                long generation,
                String actorUuid,
                String actorName
        ) {
            this.happenedAt = happenedAt;
            this.serverTick = serverTick;
            this.generation = generation;
            this.actorUuid = actorUuid;
            this.actorName = actorName;
        }
    }

    private record BlockPosition(String worldName, int x, int y, int z) {
    }

    private record CapturedBlockState(String blockData, byte[] entityData, boolean requireStructuralChange) {
        private CapturedBlockState(String blockData, byte[] entityData) {
            this(blockData, entityData, false);
        }
    }

    private record Actor(String uuid, String name) {
    }
}
