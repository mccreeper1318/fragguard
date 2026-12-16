package org.pinnaclesmp.fragguard;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.block.TileStateInventoryHolder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Lectern;
import org.bukkit.block.Jukebox;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.JukeboxInventory;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BlockChangeListenerTest {
    private static final UUID PLAYER_UUID = UUID.fromString("f7afdf9f-a9f7-4e30-88bc-614cf037d006");

    @Test
    void brittleIceEntityAndFadePairRecordsOneActualTransitionWithPlayer() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            String before = "minecraft:brittle_ice[age=0]";
            String after = "minecraft:brittle_ice[age=1]";
            Block ice = harness.fragileIce(Material.BRITTLE_ICE, before);
            BlockData target = iceData(after);
            EntityChangeBlockEvent entity = mock(EntityChangeBlockEvent.class);
            when(entity.getBlock()).thenReturn(ice);
            when(entity.getBlockData()).thenReturn(target);
            when(entity.getEntity()).thenReturn(harness.player);
            BlockFadeEvent fade = iceFade(ice, target);

            harness.listener.onEntityChangeBlock(entity);
            harness.listener.onBlockFade(fade);
            when(ice.getBlockData()).thenReturn(target);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.ENTITY_CHANGE_BLOCK, change.action());
            assertEquals(PLAYER_UUID.toString(), change.actorUuid());
            assertEquals(before, change.beforeData());
            assertEquals(after, change.afterData());
            assertEquals(500, change.serverTick());
        }
    }

    @Test
    void brittleIceCancelledFadeDoesNotRecordUnappliedEntityIntent() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.BRITTLE_ICE, "minecraft:brittle_ice[age=0]");
            BlockData target = iceData("minecraft:brittle_ice[age=1]");
            EntityChangeBlockEvent entity = mock(EntityChangeBlockEvent.class);
            when(entity.getBlock()).thenReturn(ice);
            when(entity.getBlockData()).thenReturn(target);
            when(entity.getEntity()).thenReturn(harness.player);
            BlockFadeEvent fade = iceFade(ice, target);
            when(fade.isCancelled()).thenReturn(true);

            harness.listener.onEntityChangeBlock(entity);
            harness.listener.onBlockFade(fade);
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @ParameterizedTest
    @MethodSource("fragileIceMaterials")
    void naturalIceDestructionLogsActualRemovalOnce(Material material, String before) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(material, before);
            BlockData target = iceData("minecraft:air");
            BlockDestroyEvent destroy = iceDestroy(ice, target);

            harness.listener.onFragileIceDestroy(destroy);
            harness.listener.onFragileIceDestroy(destroy);
            when(ice.getBlockData()).thenReturn(target);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.BLOCK_FADE, change.action());
            assertEquals("SYSTEM", change.actorUuid());
            assertEquals(before, change.beforeData());
            assertEquals("minecraft:air", change.afterData());
        }
    }

    private static Stream<Arguments> fragileIceMaterials() {
        return Stream.of(
                Arguments.of(Material.BRITTLE_ICE, "minecraft:brittle_ice[age=3]"),
                Arguments.of(Material.ICICLE, "minecraft:icicle[waterlogged=false]"),
                Arguments.of(Material.ICE_CRYSTAL, "minecraft:ice_crystal[facing=up]"));
    }

    @Test
    void explicitFadeWinsOverGenericIceDestroy() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.BRITTLE_ICE, "minecraft:brittle_ice[age=3]");
            BlockData target = iceData("minecraft:air");
            harness.listener.onBlockFade(iceFade(ice, target));
            harness.listener.onFragileIceDestroy(iceDestroy(ice, target));
            when(ice.getBlockData()).thenReturn(target);
            harness.runNextTick();
            assertEquals("Block Fade", harness.captureSingleChange().actorName());
        }
    }

    @Test
    void iceDestroyDoesNotDuplicateAnEntityRemoval() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.ICICLE, "minecraft:icicle");
            BlockData target = iceData("minecraft:air");
            EntityChangeBlockEvent entity = mock(EntityChangeBlockEvent.class);
            when(entity.getBlock()).thenReturn(ice);
            when(entity.getBlockData()).thenReturn(target);
            when(entity.getEntity()).thenReturn(harness.player);
            harness.listener.onFragileIceDestroy(iceDestroy(ice, target));
            harness.listener.onEntityChangeBlock(entity);
            when(ice.getBlockData()).thenReturn(target);
            harness.runNextTick();
            assertEquals(PLAYER_UUID.toString(), harness.captureSingleChange().actorUuid());
        }
    }

    @Test
    void cancelledSuppressedAndMaintenancePausedIceDestroyDoNotQueue() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.ICE_CRYSTAL, "minecraft:ice_crystal");
            BlockDestroyEvent event = iceDestroy(ice, iceData("minecraft:air"));
            when(event.isCancelled()).thenReturn(true);
            harness.listener.onFragileIceDestroy(event);
            when(event.isCancelled()).thenReturn(false);
            BlockLoggingSuppression.runSuppressed(() -> harness.listener.onFragileIceDestroy(event));
            when(harness.database.maintenanceWritesPaused()).thenReturn(true);
            harness.listener.onFragileIceDestroy(event);
            when(harness.database.maintenanceWritesPaused()).thenReturn(false);
            harness.runAllTasks();
            verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @Test
    void completedIceBatchDoesNotRetainAnUnloadedWorld() throws ReflectiveOperationException {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.ICICLE, "minecraft:icicle");
            harness.listener.onFragileIceDestroy(iceDestroy(ice, iceData("minecraft:air")));
            harness.bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(null);
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
            java.lang.reflect.Field batch = BlockChangeListener.class.getDeclaredField("iceEvents");
            batch.setAccessible(true);
            assertEquals(null, batch.get(harness.listener));
        }
    }

    @Test
    void olderIceBatchFlushDoesNotDiscardNewerTickObservation() throws ReflectiveOperationException {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block first = harness.fragileIce(Material.BRITTLE_ICE, "minecraft:brittle_ice[age=3]");
            BlockData air = iceData("minecraft:air");
            harness.listener.onFragileIceDestroy(iceDestroy(first, air));
            when(first.getBlockData()).thenReturn(air);

            harness.bukkit.when(Bukkit::getCurrentTick).thenReturn(501);
            Block second = harness.block(61, 64, 60, "minecraft:ice_crystal", "minecraft:ice_crystal");
            when(second.getType()).thenReturn(Material.ICE_CRYSTAL);
            BlockData beforeSecond = iceData("minecraft:ice_crystal");
            when(second.getBlockData()).thenReturn(beforeSecond);
            harness.listener.onFragileIceDestroy(iceDestroy(second, air));
            when(second.getBlockData()).thenReturn(air);

            java.lang.reflect.Field batch = BlockChangeListener.class.getDeclaredField("iceEvents");
            batch.setAccessible(true);
            Object newer = batch.get(harness.listener);
            assertNotNull(newer);
            harness.scheduledTasks.removeFirst().run();
            assertEquals(newer, batch.get(harness.listener));
            harness.runNextTick();
            assertEquals(null, batch.get(harness.listener));
            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2)).insertAsync(changes.capture());
            assertEquals(List.of(500L, 501L), changes.getAllValues().stream().map(BlockChange::serverTick).toList());
        }
    }

    @Test
    void unrelatedIceDestroyResultIsNotAttributedToTheIntent() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.ICICLE, "minecraft:icicle");
            harness.listener.onFragileIceDestroy(iceDestroy(ice, iceData("minecraft:air")));
            BlockData replacement = iceData("minecraft:stone");
            when(ice.getBlockData()).thenReturn(replacement);
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @Test
    void iceFallbackDoesNotOverrideExistingLiquidLoggingOrItsConfig() {
        for (boolean enabled : List.of(true, false)) {
            try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
                Block ice = harness.fragileIce(Material.ICE_CRYSTAL, "minecraft:ice_crystal");
                Block source = mock(Block.class);
                when(source.getType()).thenReturn(Material.WATER);
                when(harness.config.getBoolean("log-liquid-flow", true)).thenReturn(enabled);
                BlockData target = iceData("minecraft:air");
                io.papermc.paper.event.block.BlockBreakBlockEvent liquid =
                        mock(io.papermc.paper.event.block.BlockBreakBlockEvent.class);
                when(liquid.getSource()).thenReturn(source);
                when(liquid.getBlock()).thenReturn(ice);
                harness.listener.onFragileIceDestroy(iceDestroy(ice, target));
                harness.listener.onBlockBrokenByBlock(liquid);
                when(ice.getBlockData()).thenReturn(target);
                harness.runNextTick();
                if (enabled) {
                    assertEquals(ChangeAction.LIQUID_BREAK, harness.captureSingleChange().action());
                } else {
                    verify(harness.database, never()).insertAsync(any());
                }
            }
        }
    }

    @Test
    void newIceFormationAndGrowthUseExistingSpecializedEvents() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block formed = harness.block(50, 64, 50, "minecraft:water[level=0]", "minecraft:brittle_ice[age=0]");
            BlockFormEvent form = mock(BlockFormEvent.class);
            when(form.getBlock()).thenReturn(formed);
            harness.listener.onBlockGrow(form);
            harness.listener.onBlockForm(form);

            Block frost = harness.block(51, 64, 50, "minecraft:water[level=0]", "minecraft:frosted_ice[age=0]");
            EntityBlockFormEvent entity = mock(EntityBlockFormEvent.class);
            when(entity.getBlock()).thenReturn(frost);
            when(entity.getEntity()).thenReturn(harness.player);
            harness.listener.onBlockForm(entity);
            harness.listener.onEntityBlockForm(entity);

            Block icicle = harness.block(52, 64, 50, "minecraft:air", "minecraft:icicle");
            BlockSpreadEvent spread = mock(BlockSpreadEvent.class);
            Block source = mock(Block.class);
            BlockState state = mock(BlockState.class);
            when(source.getType()).thenReturn(Material.ICICLE);
            when(state.getType()).thenReturn(Material.ICICLE);
            when(spread.getSource()).thenReturn(source);
            when(spread.getNewState()).thenReturn(state);
            when(spread.getBlock()).thenReturn(icicle);
            harness.listener.onBlockGrow(spread);
            harness.listener.onBlockForm(spread);
            harness.listener.onFireSpread(spread);
            harness.runAllTasks();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(3)).insertAsync(changes.capture());
            assertEquals(List.of(ChangeAction.BLOCK_FORM, ChangeAction.ENTITY_BLOCK_FORM,
                    ChangeAction.BLOCK_SPREAD), changes.getAllValues().stream().map(BlockChange::action).toList());
        }
    }

    private static BlockData iceData(String data) {
        BlockData result = mock(BlockData.class);
        when(result.getAsString()).thenReturn(data);
        return result;
    }

    private static BlockFadeEvent iceFade(Block block, BlockData target) {
        BlockFadeEvent event = mock(BlockFadeEvent.class);
        BlockState state = mock(BlockState.class);
        when(state.getBlockData()).thenReturn(target);
        when(event.getBlock()).thenReturn(block);
        when(event.getNewState()).thenReturn(state);
        return event;
    }

    private static BlockDestroyEvent iceDestroy(Block block, BlockData target) {
        BlockDestroyEvent event = mock(BlockDestroyEvent.class);
        when(event.getBlock()).thenReturn(block);
        when(event.getNewState()).thenReturn(target);
        return event;
    }

    @Test
    void recordsBothEndsOfAFluidFlowTick() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block source = harness.block(4, 64, 4,
                    "minecraft:water[level=1]", "minecraft:water[level=2]");
            Block destination = harness.block(5, 64, 4,
                    "minecraft:air", "minecraft:water[level=2]");
            when(source.getType()).thenReturn(Material.WATER);
            BlockFromToEvent event = mock(BlockFromToEvent.class);
            when(event.getBlock()).thenReturn(source);
            when(event.getToBlock()).thenReturn(destination);

            harness.listener.onLiquidFlow(event);
            harness.runNextTick();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2)).insertAsync(changes.capture());
            assertEquals(List.of(4, 5), changes.getAllValues().stream().map(BlockChange::x).toList());
            assertEquals(List.of("minecraft:water[level=1]", "minecraft:air"),
                    changes.getAllValues().stream().map(BlockChange::beforeData).toList());
            assertEquals(List.of("minecraft:water[level=2]", "minecraft:water[level=2]"),
                    changes.getAllValues().stream().map(BlockChange::afterData).toList());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("playerCausedExplosives")
    void attributesPlayerCausedExplosionsToThePlayer(String caseName, Entity explosive) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block destroyed = harness.block(7, 64, 7, "minecraft:stone", "minecraft:air");
            EntityExplodeEvent event = mock(EntityExplodeEvent.class);
            when(event.getEntity()).thenReturn(explosive);
            when(event.blockList()).thenReturn(new ArrayList<>(List.of(destroyed)));

            harness.listener.onEntityExplode(event);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(explosive.getUniqueId().toString(), change.actorUuid(),
                    "physical explosive entity must remain the immediate actor");
            assertEquals(PLAYER_UUID.toString(), change.causalPlayerUuid());
            assertEquals("Builder", change.causalPlayerName());
            assertEquals(ChangeAction.EXPLOSION, change.action());
        }
    }

    private static Stream<Arguments> playerCausedExplosives() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER_UUID);
        when(player.getName()).thenReturn("Builder");

        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getUniqueId()).thenReturn(UUID.fromString("e76de695-e493-408a-813c-5d32cee3ce04"));
        when(tnt.getSource()).thenReturn(player);

        Projectile projectile = mock(Projectile.class);
        when(projectile.getUniqueId()).thenReturn(UUID.fromString("f34f6b17-e6dc-4345-b44d-1120548e4769"));
        when(projectile.getShooter()).thenReturn(player);

        return Stream.of(
                Arguments.of("player-primed TNT", tnt),
                Arguments.of("player-launched projectile", projectile)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tntPrimeCases")
    void recordsTntPrimeRemovalWithSpecificAttribution(
            String caseName,
            TNTPrimeEvent.PrimeCause cause,
            Entity primingEntity,
            Material primingBlockType,
            String expectedActorUuid,
            String expectedActorName
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block tnt = harness.block(8, 64, 8, "minecraft:tnt[unstable=false]", "minecraft:air");
            when(tnt.getType()).thenReturn(Material.TNT);
            Block primingBlock = null;
            if (primingBlockType != null) {
                primingBlock = mock(Block.class);
                when(primingBlock.getType()).thenReturn(primingBlockType);
            }

            TNTPrimeEvent event = mock(TNTPrimeEvent.class);
            when(event.getBlock()).thenReturn(tnt);
            when(event.getCause()).thenReturn(cause);
            when(event.getPrimingEntity()).thenReturn(primingEntity);
            when(event.getPrimingBlock()).thenReturn(primingBlock);

            harness.listener.onTntPrime(event);
            verify(harness.database, never()).insertAsync(any());
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.TNT_PRIME, change.action());
            assertEquals(expectedActorUuid, change.actorUuid());
            assertEquals(expectedActorName, change.actorName());
            if (primingEntity instanceof Player || primingEntity instanceof Projectile) {
                assertEquals(PLAYER_UUID.toString(), change.causalPlayerUuid());
            } else {
                assertEquals(null, change.causalPlayerUuid());
            }
            assertEquals("minecraft:tnt[unstable=false]", change.beforeData());
            assertEquals("minecraft:air", change.afterData());
        }
    }

    @Test
    void playerInteractionDefersTntRemovalToTntPrimeEvent() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block tnt = harness.block(9, 64, 9, "minecraft:tnt[unstable=false]", "minecraft:air");
            when(tnt.getType()).thenReturn(Material.TNT);

            harness.listener.onPlayerInteract(harness.interactEvent(tnt));
            verify(harness.database, never()).insertAsync(any());
            verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));

            TNTPrimeEvent prime = mock(TNTPrimeEvent.class);
            when(prime.getBlock()).thenReturn(tnt);
            when(prime.getCause()).thenReturn(TNTPrimeEvent.PrimeCause.PLAYER);
            when(prime.getPrimingEntity()).thenReturn(harness.player);
            harness.listener.onTntPrime(prime);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.TNT_PRIME, change.action());
            assertEquals(PLAYER_UUID.toString(), change.actorUuid());
            assertEquals("Builder", change.actorName());
        }
    }

    @Test
    void explosionDefersTntCoordinateToTntPrimeEvent() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            UUID creeperUuid = UUID.fromString("55fdc0a2-f639-4f37-87fb-802ca6f386d2");
            Entity creeper = mock(Entity.class);
            when(creeper.getUniqueId()).thenReturn(creeperUuid);
            when(creeper.getType()).thenReturn(EntityType.CREEPER);

            Block tnt = harness.block(10, 64, 10, "minecraft:tnt[unstable=false]", "minecraft:air");
            Block stone = harness.block(11, 64, 10, "minecraft:stone", "minecraft:air");
            when(tnt.getType()).thenReturn(Material.TNT);
            when(stone.getType()).thenReturn(Material.STONE);

            EntityExplodeEvent explosion = mock(EntityExplodeEvent.class);
            when(explosion.getEntity()).thenReturn(creeper);
            when(explosion.blockList()).thenReturn(new ArrayList<>(List.of(tnt, stone)));
            harness.listener.onEntityExplode(explosion);

            TNTPrimeEvent prime = mock(TNTPrimeEvent.class);
            when(prime.getBlock()).thenReturn(tnt);
            when(prime.getCause()).thenReturn(TNTPrimeEvent.PrimeCause.EXPLOSION);
            when(prime.getPrimingEntity()).thenReturn(creeper);
            harness.listener.onTntPrime(prime);
            harness.runAllTasks();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2)).insertAsync(changes.capture());
            assertEquals(List.of(ChangeAction.EXPLOSION, ChangeAction.TNT_PRIME),
                    changes.getAllValues().stream().map(BlockChange::action).toList());
            assertEquals(List.of(11, 10), changes.getAllValues().stream().map(BlockChange::x).toList());
        }
    }

    private static Stream<Arguments> tntPrimeCases() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER_UUID);
        when(player.getName()).thenReturn("Builder");

        Projectile projectile = mock(Projectile.class);
        when(projectile.getShooter()).thenReturn(player);
        when(projectile.getUniqueId()).thenReturn(UUID.fromString("9a50eb16-57e2-416d-a345-3dc126b5bf0e"));

        UUID creeperUuid = UUID.fromString("d5817df9-f062-4f5e-a0dd-ac328f570fa7");
        Entity creeper = mock(Entity.class);
        when(creeper.getUniqueId()).thenReturn(creeperUuid);
        when(creeper.getType()).thenReturn(EntityType.CREEPER);

        return Stream.of(
                Arguments.of("redstone priming", TNTPrimeEvent.PrimeCause.REDSTONE, null,
                        Material.REDSTONE_WIRE, "SYSTEM", "TNT Prime: Redstone: Redstone Wire"),
                Arguments.of("fire priming", TNTPrimeEvent.PrimeCause.FIRE, null,
                        Material.FIRE, "SYSTEM", "TNT Prime: Fire: Fire"),
                Arguments.of("player-fired projectile priming", TNTPrimeEvent.PrimeCause.PROJECTILE, projectile,
                        null, "9a50eb16-57e2-416d-a345-3dc126b5bf0e", "TNT Prime: Projectile: Entity"),
                Arguments.of("entity explosion priming", TNTPrimeEvent.PrimeCause.EXPLOSION, creeper,
                        null, creeperUuid.toString(), "TNT Prime: Explosion: Creeper"),
                Arguments.of("direct player priming", TNTPrimeEvent.PrimeCause.PLAYER, player,
                        null, PLAYER_UUID.toString(), "Builder")
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("multiBlockPlacements")
    void logsEveryAffectedCoordinate(
            String placementName,
            List<PlacedPart> parts
    ) {
        Database database = mock(Database.class);
        BlockChangeListener listener = new BlockChangeListener(null, database);
        Player player = mock(Player.class);
        BlockMultiPlaceEvent event = mock(BlockMultiPlaceEvent.class);

        when(player.getUniqueId()).thenReturn(PLAYER_UUID);
        when(player.getName()).thenReturn("Builder");
        when(event.getPlayer()).thenReturn(player);

        List<BlockState> replacedStates = new ArrayList<>();
        for (PlacedPart part : parts) {
            replacedStates.add(mockReplacedState(part));
        }
        when(event.getReplacedBlockStates()).thenReturn(replacedStates);

        listener.onBlockPlace(event);

        ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
        verify(database, times(parts.size())).insertAsync(changes.capture());
        verify(event, never()).getBlockPlaced();
        verify(event, never()).getBlockReplacedState();

        for (int index = 0; index < parts.size(); index++) {
            PlacedPart expected = parts.get(index);
            BlockChange actual = changes.getAllValues().get(index);

            assertEquals(PLAYER_UUID.toString(), actual.actorUuid());
            assertEquals("Builder", actual.actorName());
            assertEquals("world", actual.worldName());
            assertEquals(expected.x(), actual.x());
            assertEquals(expected.y(), actual.y());
            assertEquals(expected.z(), actual.z());
            assertEquals(ChangeAction.PLACE, actual.action());
            assertEquals(expected.beforeData(), actual.beforeData());
            assertEquals(expected.afterData(), actual.afterData());
        }
    }

    @Test
    void keepsSingleBlockPlacementOnTheOrdinaryBranch() {
        Database database = mock(Database.class);
        BlockChangeListener listener = new BlockChangeListener(null, database);
        Player player = mock(Player.class);
        org.bukkit.event.block.BlockPlaceEvent event =
                mock(org.bukkit.event.block.BlockPlaceEvent.class);
        PlacedPart part = new PlacedPart(
                4, 72, -3,
                "minecraft:air",
                "minecraft:stone"
        );
        BlockState replacedState = mockReplacedState(part);

        when(player.getUniqueId()).thenReturn(PLAYER_UUID);
        when(player.getName()).thenReturn("Builder");
        when(event.getPlayer()).thenReturn(player);
        when(event.getBlockReplacedState()).thenReturn(replacedState);

        listener.onBlockPlace(event);

        ArgumentCaptor<BlockChange> change = ArgumentCaptor.forClass(BlockChange.class);
        verify(database).insertAsync(change.capture());
        assertEquals(part.afterData(), change.getValue().afterData());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("postBreakTransitions")
    void recordsTheActualStateAfterTheServerBreaksTheBlock(
            String caseName,
            String beforeData,
            String afterData
    ) {
        try (BreakHarness harness = new BreakHarness()) {
            Neighborhood neighborhood = harness.neighborhood(
                    5,
                    64,
                    5,
                    beforeData,
                    afterData,
                    Map.of()
            );

            harness.listener.onBlockBreak(
                    harness.breakEvent(neighborhood.center())
            );

            verify(harness.database, never()).insertAsync(any());
            harness.runNextTick();

            ArgumentCaptor<BlockChange> change =
                    ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database).insertAsync(change.capture());
            assertEquals(beforeData, change.getValue().beforeData());
            assertEquals(afterData, change.getValue().afterData());
            assertEquals(ChangeAction.BREAK, change.getValue().action());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pairedStructures")
    void recordsSecondaryBlocksRemovedWithPairedStructures(
            String structureName,
            BlockFace secondaryFace,
            String primaryData,
            String secondaryData
    ) {
        try (BreakHarness harness = new BreakHarness()) {
            Neighborhood neighborhood = harness.neighborhood(
                    10,
                    70,
                    10,
                    primaryData,
                    "minecraft:air",
                    Map.of(
                            secondaryFace,
                            new StateChange(
                                    secondaryData,
                                    "minecraft:air"
                            )
                    )
            );

            harness.listener.onBlockBreak(
                    harness.breakEvent(neighborhood.center())
            );
            harness.runNextTick();

            ArgumentCaptor<BlockChange> changes =
                    ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2))
                    .insertAsync(changes.capture());

            List<BlockChange> logged = changes.getAllValues();
            assertEquals(
                    List.of(primaryData, secondaryData),
                    logged.stream().map(BlockChange::beforeData).toList()
            );
            assertEquals(
                    List.of("minecraft:air", "minecraft:air"),
                    logged.stream().map(BlockChange::afterData).toList()
            );
        }
    }

    @Test
    void coalescesPhysicsChangesIntoThePendingPlayerBreak() {
        try (BreakHarness harness = new BreakHarness()) {
            Neighborhood neighborhood = harness.neighborhood(
                    20,
                    80,
                    20,
                    "minecraft:stone",
                    "minecraft:air",
                    Map.of(
                            BlockFace.EAST,
                            new StateChange(
                                    "minecraft:stone",
                                    "minecraft:stone"
                            )
                    )
            );
            Block physicsBlock = harness.block(
                    22,
                    80,
                    20,
                    "minecraft:wall_torch[facing=east]",
                    "minecraft:air"
            );

            harness.listener.onBlockBreak(
                    harness.breakEvent(neighborhood.center())
            );

            BlockPhysicsEvent physicsEvent = harness.physicsEvent(
                    physicsBlock,
                    neighborhood.neighbors().get(BlockFace.EAST)
            );
            harness.listener.onBlockPhysics(physicsEvent);
            harness.listener.onBlockPhysics(physicsEvent);

            assertEquals(1, harness.scheduledTasks.size());
            harness.runNextTick();

            ArgumentCaptor<BlockChange> changes =
                    ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2))
                    .insertAsync(changes.capture());
            assertEquals(
                    List.of("minecraft:stone", "minecraft:wall_torch[facing=east]"),
                    changes.getAllValues().stream()
                            .map(BlockChange::beforeData)
                            .toList()
            );
        }
    }

    @Test
    void coalescesMultipleBreakEventsFromTheSamePlayerInOneTick() {
        try (BreakHarness harness = new BreakHarness()) {
            Neighborhood first = harness.neighborhood(
                    30,
                    64,
                    30,
                    "minecraft:stone",
                    "minecraft:air",
                    Map.of()
            );
            Neighborhood second = harness.neighborhood(
                    40,
                    64,
                    40,
                    "minecraft:dirt",
                    "minecraft:air",
                    Map.of()
            );

            harness.listener.onBlockBreak(
                    harness.breakEvent(first.center())
            );
            harness.listener.onBlockBreak(
                    harness.breakEvent(second.center())
            );

            assertEquals(1, harness.scheduledTasks.size());
            harness.runNextTick();
            verify(harness.database, times(2)).insertAsync(any());
        }
    }

    @Test
    void recordsInitialIgnitionAfterApplicationWithPlayerAttribution() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.block(
                    5, 65, 5,
                    "minecraft:air",
                    "minecraft:fire[age=0,east=false,north=false,south=false,up=false,west=false]"
            );
            BlockIgniteEvent event = mock(BlockIgniteEvent.class);
            when(event.getBlock()).thenReturn(target);
            when(event.getCause()).thenReturn(BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL);
            when(event.getIgnitingEntity()).thenReturn(harness.player);

            harness.listener.onBlockIgnite(event);

            verify(harness.database, never()).insertAsync(any());
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.FIRE_IGNITE, change.action());
            assertEquals(PLAYER_UUID.toString(), change.actorUuid());
            assertEquals("Builder", change.actorName());
            assertEquals("minecraft:air", change.beforeData());
            assertEquals("minecraft:fire[age=0,east=false,north=false,south=false,up=false,west=false]",
                    change.afterData());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("playerIgnitionProjectiles")
    void attributesProjectileIgnitionToThePlayerWhoLaunchedIt(
            String projectileName,
            BlockIgniteEvent.IgniteCause ignitionCause,
            EntityType projectileType
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.block(6, 65, 5, "minecraft:air", "minecraft:fire[age=0]");
            Projectile projectile = mock(Projectile.class);
            BlockIgniteEvent event = mock(BlockIgniteEvent.class);

            when(projectile.getShooter()).thenReturn(harness.player);
            when(projectile.getType()).thenReturn(projectileType);
            when(event.getBlock()).thenReturn(target);
            when(event.getCause()).thenReturn(ignitionCause);
            when(event.getIgnitingEntity()).thenReturn(projectile);

            harness.listener.onBlockIgnite(event);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.FIRE_IGNITE, change.action());
            assertEquals(PLAYER_UUID.toString(), change.actorUuid());
            assertEquals("Builder", change.actorName());
            assertEquals("minecraft:air", change.beforeData());
            assertEquals("minecraft:fire[age=0]", change.afterData());
            verify(projectile, never()).getUniqueId();
            verify(projectile, never()).getType();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nonPlayerProjectileShooters")
    void preservesProjectileAttributionWhenItsShooterIsNotAPlayer(
            String shooterDescription,
            boolean hasShooter
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            UUID projectileUuid = UUID.fromString("a5c84b18-b6f9-4667-bb22-e994f8f5eb10");
            Block target = harness.block(7, 65, 5, "minecraft:air", "minecraft:fire[age=0]");
            Projectile projectile = mock(Projectile.class);
            BlockIgniteEvent event = mock(BlockIgniteEvent.class);

            when(projectile.getShooter()).thenReturn(hasShooter ? mock(ProjectileSource.class) : null);
            when(projectile.getUniqueId()).thenReturn(projectileUuid);
            when(projectile.getType()).thenReturn(EntityType.ARROW);
            when(event.getBlock()).thenReturn(target);
            when(event.getCause()).thenReturn(BlockIgniteEvent.IgniteCause.ARROW);
            when(event.getIgnitingEntity()).thenReturn(projectile);

            harness.listener.onBlockIgnite(event);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.FIRE_IGNITE, change.action());
            assertEquals(projectileUuid.toString(), change.actorUuid());
            assertEquals("Fire Ignite: Arrow: Arrow", change.actorName());
            assertEquals("minecraft:fire[age=0]", change.afterData());
        }
    }

    @Test
    void recordsEverySpongeAffectedBlockIncludingTheSponge() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block sponge = harness.block(10, 64, 10, "minecraft:sponge", "minecraft:wet_sponge");
            Block firstWater = harness.block(11, 64, 10, "minecraft:water[level=0]", "minecraft:air");
            Block waterlogged = harness.block(
                    10, 64, 11,
                    "minecraft:oak_slab[type=bottom,waterlogged=true]",
                    "minecraft:oak_slab[type=bottom,waterlogged=false]"
            );
            SpongeAbsorbEvent event = mock(SpongeAbsorbEvent.class);
            BlockState firstWaterState = harness.state(firstWater);
            BlockState waterloggedState = harness.state(waterlogged);
            when(event.getBlock()).thenReturn(sponge);
            when(event.getBlocks()).thenReturn(List.of(
                    firstWaterState,
                    waterloggedState
            ));

            harness.listener.onSpongeAbsorb(event);
            harness.runNextTick();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(3)).insertAsync(changes.capture());
            assertEquals(
                    List.of(ChangeAction.SPONGE_ABSORB, ChangeAction.SPONGE_ABSORB,
                            ChangeAction.SPONGE_ABSORB),
                    changes.getAllValues().stream().map(BlockChange::action).toList()
            );
            assertEquals(
                    List.of("minecraft:wet_sponge", "minecraft:air",
                            "minecraft:oak_slab[type=bottom,waterlogged=false]"),
                    changes.getAllValues().stream().map(BlockChange::afterData).toList()
            );
        }
    }

    @Test
    void recordsDispenserBucketChangesAtTheFacingBlock() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(target, Material.WATER_BUCKET));
            setData(target, "minecraft:water[level=0]");
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.DISPENSER_LIQUID_PLACE, change.action());
            assertEquals("SYSTEM", change.actorUuid());
            assertEquals("Dispenser: Water Bucket", change.actorName());
            assertEquals(21, change.x());
            assertEquals("minecraft:water[level=0]", change.afterData());
        }
    }

    @ParameterizedTest
    @MethodSource("dispenserTransitions")
    void recordsActualTargetTransitionsWithoutGuessingPlayer(Material item, String before, String after,
                                                              ChangeAction action) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget(before);
            harness.listener.onBlockDispense(harness.dispense(target, item));
            setData(target, after);
            harness.runNextTick();
            BlockChange change = harness.captureSingleChange();
            assertEquals(before, change.beforeData());
            assertEquals(after, change.afterData());
            assertEquals(action, change.action());
            assertEquals("SYSTEM", change.actorUuid());
            assertEquals(null, change.causalPlayerUuid());
            assertEquals(action, ChangeAction.fromStorageId(action.storageId()));
        }
    }

    private static Stream<Arguments> dispenserTransitions() {
        return Stream.of(
                Arguments.of(Material.STONE, "minecraft:air", "minecraft:stone", ChangeAction.DISPENSER_BLOCK_CHANGE),
                Arguments.of(Material.IRON_AXE, "minecraft:oak_log[axis=y]", "minecraft:stripped_oak_log[axis=y]", ChangeAction.DISPENSER_BLOCK_CHANGE),
                Arguments.of(Material.POTION, "minecraft:dirt", "minecraft:mud", ChangeAction.DISPENSER_BLOCK_CHANGE),
                Arguments.of(Material.GLOWSTONE, "minecraft:respawn_anchor[charges=1]", "minecraft:respawn_anchor[charges=2]", ChangeAction.DISPENSER_BLOCK_CHANGE),
                Arguments.of(Material.FLINT_AND_STEEL, "minecraft:campfire[lit=false]", "minecraft:campfire[lit=true]", ChangeAction.DISPENSER_BLOCK_CHANGE),
                Arguments.of(Material.GLASS_BOTTLE, "minecraft:bee_nest[honey_level=5]", "minecraft:bee_nest[honey_level=0]", ChangeAction.DISPENSER_BLOCK_CHANGE),
                Arguments.of(Material.BUCKET, "minecraft:water[level=0]", "minecraft:air", ChangeAction.DISPENSER_LIQUID_REMOVE),
                Arguments.of(Material.WATER_BUCKET, "minecraft:oak_slab[waterlogged=false]", "minecraft:oak_slab[waterlogged=true]", ChangeAction.DISPENSER_LIQUID_PLACE),
                Arguments.of(Material.POWDER_SNOW_BUCKET, "minecraft:air", "minecraft:powder_snow", ChangeAction.DISPENSER_LIQUID_PLACE),
                Arguments.of(Material.STICK, "minecraft:stone", "minecraft:gold_block", ChangeAction.DISPENSER_BLOCK_CHANGE));
    }

    @Test
    void dispenserNoOpCancelledVelocityOnlyAndPausedEventsAreIgnored() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:stone");
            BlockDispenseEvent cancelled = harness.dispense(target, Material.STICK);
            when(cancelled.isCancelled()).thenReturn(true);
            harness.listener.onBlockDispense(cancelled);
            BlockDispenseEvent velocity = harness.dispense(target, Material.STICK);
            when(velocity.getVelocity()).thenReturn(new Vector(0.1, 0.2, 0.3));
            harness.listener.onBlockDispense(velocity);
            BlockLoggingSuppression.runSuppressed(() -> harness.listener.onBlockDispense(harness.dispense(target, Material.STICK)));
            when(harness.database.maintenanceWritesPaused()).thenReturn(true);
            harness.listener.onBlockDispense(harness.dispense(target, Material.STICK));
            when(harness.database.maintenanceWritesPaused()).thenReturn(false);
            verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));
            harness.listener.onBlockDispense(harness.dispense(target, Material.STICK));
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @Test
    void dispenserDoesNotBypassLiquidOrFireConfig() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:air");
            when(harness.config.getBoolean("log-liquid-flow", true)).thenReturn(false);
            harness.listener.onBlockDispense(harness.dispense(target, Material.WATER_BUCKET));
            // A custom data-pack item can also place water.
            harness.listener.onBlockDispense(harness.dispense(target, Material.STICK));
            setData(target, "minecraft:water[level=0]");
            harness.runNextTick();

            harness.bukkit.when(Bukkit::getCurrentTick).thenReturn(501);
            setData(target, "minecraft:air");
            when(harness.config.getBoolean("log-fire-spread", true)).thenReturn(false);
            harness.listener.onBlockDispense(harness.dispense(target, Material.FLINT_AND_STEEL));
            harness.listener.onBlockDispense(harness.dispense(target, Material.STICK));
            setData(target, "minecraft:fire");
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void specializedFormWinsOverDispenserFallback(boolean specializedFirst) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:water[level=0]");
            BlockFormEvent form = mock(BlockFormEvent.class);
            when(form.getBlock()).thenReturn(target);
            if (specializedFirst) {
                harness.listener.onBlockForm(form);
            }
            harness.listener.onBlockDispense(harness.dispense(target, Material.STICK));
            if (!specializedFirst) {
                harness.listener.onBlockForm(form);
            }
            setData(target, "minecraft:ice");
            harness.runAllTasks();
            assertEquals(ChangeAction.BLOCK_FORM, harness.captureSingleChange().action());
        }
    }

    @Test
    void dispenserLavaMixingPreservesOriginalAirAndDistinctFormTransition() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(target, Material.LAVA_BUCKET));

            // Paper places the liquid before firing the adjacent-water
            // BlockFormEvent. Both real transitions are needed for rollback.
            setData(target, "minecraft:lava[level=0]");
            BlockFormEvent form = mock(BlockFormEvent.class);
            when(form.getBlock()).thenReturn(target);
            harness.listener.onBlockForm(form);
            setData(target, "minecraft:obsidian");
            harness.runAllTasks();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2)).insertAsync(changes.capture());
            assertEquals(List.of("minecraft:air", "minecraft:lava[level=0]"),
                    changes.getAllValues().stream().map(BlockChange::beforeData).toList());
            assertEquals(List.of("minecraft:lava[level=0]", "minecraft:obsidian"),
                    changes.getAllValues().stream().map(BlockChange::afterData).toList());
            assertEquals(List.of(ChangeAction.DISPENSER_LIQUID_PLACE, ChangeAction.BLOCK_FORM),
                    changes.getAllValues().stream().map(BlockChange::action).toList());
        }
    }

    @Test
    void dispenserGrowthPairDoesNotDuplicateRootOrOtherStructureBlocks() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block root = harness.dispenseTarget("minecraft:oak_sapling[stage=1]");
            Block leaves = harness.block(21, 71, 20, "minecraft:air", "minecraft:air");
            setData(leaves, "minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(root, Material.BONE_MEAL));
            Location location = mock(Location.class);
            when(location.getBlock()).thenReturn(root);
            List<BlockState> states = List.of(harness.state(root), harness.state(leaves));
            StructureGrowEvent structure = mock(StructureGrowEvent.class);
            when(structure.getLocation()).thenReturn(location);
            when(structure.getBlocks()).thenReturn(states);
            BlockFertilizeEvent fertilize = mock(BlockFertilizeEvent.class);
            when(fertilize.getBlock()).thenReturn(root);
            when(fertilize.getBlocks()).thenReturn(states);
            harness.listener.onStructureGrow(structure);
            harness.listener.onBlockFertilize(fertilize);
            setData(root, "minecraft:oak_log[axis=y]");
            setData(leaves, "minecraft:oak_leaves[persistent=false]");
            harness.runAllTasks();
            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2)).insertAsync(changes.capture());
            assertEquals(List.of(ChangeAction.STRUCTURE_GROW, ChangeAction.STRUCTURE_GROW),
                    changes.getAllValues().stream().map(BlockChange::action).toList());
        }
    }

    @Test
    void dispenserFertilizeKeepsOnlyUncapturedGrowthBlocks() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block crop = harness.dispenseTarget("minecraft:wheat[age=1]");
            Block extra = harness.block(21, 71, 20, "minecraft:air", "minecraft:air");
            setData(extra, "minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(crop, Material.BONE_MEAL));

            BlockGrowEvent grow = mock(BlockGrowEvent.class);
            when(grow.getBlock()).thenReturn(crop);
            harness.listener.onBlockGrow(grow);

            BlockFertilizeEvent fertilize = mock(BlockFertilizeEvent.class);
            when(fertilize.getBlock()).thenReturn(crop);
            List<BlockState> states = List.of(harness.state(crop), harness.state(extra));
            when(fertilize.getBlocks()).thenReturn(states);
            harness.listener.onBlockFertilize(fertilize);
            setData(crop, "minecraft:wheat[age=3]");
            setData(extra, "minecraft:short_grass");
            harness.runAllTasks();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(2)).insertAsync(changes.capture());
            assertEquals(List.of(ChangeAction.BLOCK_GROW, ChangeAction.FERTILIZE),
                    changes.getAllValues().stream().map(BlockChange::action).toList());
        }
    }

    @Test
    void iceAndDispenserObservationsDoNotReplayAcrossMaintenanceCancellation() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block ice = harness.fragileIce(Material.ICICLE, "minecraft:icicle");
            BlockData air = iceData("minecraft:air");
            harness.listener.onFragileIceDestroy(iceDestroy(ice, air));
            when(ice.getBlockData()).thenReturn(air);
            Block target = harness.dispenseTarget("minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(target, Material.STONE));
            setData(target, "minecraft:stone");

            // A complete pause/resume can occur before a scheduled comparison.
            // The gate is open again, but neither pre-freeze observation is valid.
            when(harness.database.maintenanceObservationGeneration()).thenReturn(2L);
            harness.runAllTasks();
            verify(harness.database, never()).insertAsync(any());

            harness.bukkit.when(Bukkit::getCurrentTick).thenReturn(501);
            setData(target, "minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(target, Material.STONE));
            setData(target, "minecraft:stone");
            harness.runNextTick();
            assertEquals(ChangeAction.DISPENSER_BLOCK_CHANGE, harness.captureSingleChange().action());
        }
    }

    @Test
    void deferredJukeboxInteractionDoesNotReplayAfterFreezeAndResume() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.block(75, 64, 75, "minecraft:jukebox[has_record=false]",
                    "minecraft:jukebox[has_record=true]");
            when(target.getType()).thenReturn(Material.JUKEBOX);
            harness.listener.onPlayerInteract(harness.interactEvent(target));
            when(harness.database.maintenanceObservationGeneration()).thenReturn(2L);
            harness.runAllTasks();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @Test
    void genericDeferredChangeDuringMaintenanceNeverQueuesForLaterReplay() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.block(75, 64, 75, "minecraft:water[level=0]", "minecraft:ice");
            BlockFormEvent form = mock(BlockFormEvent.class);
            when(form.getBlock()).thenReturn(target);
            when(harness.database.maintenanceWritesPaused()).thenReturn(true);
            harness.listener.onBlockForm(form);
            when(harness.database.maintenanceWritesPaused()).thenReturn(false);
            harness.runAllTasks();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @Test
    void dispenserFallbackDoesNotWriteAfterMaintenanceFreezes() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(target, Material.STONE));
            setData(target, "minecraft:stone");
            when(harness.database.maintenanceWritesPaused()).thenReturn(true);
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    @Test
    void multipleDispenseAttemptsInOneTickRecordOneNetChange() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:stone");
            harness.listener.onBlockDispense(harness.dispense(target, Material.STICK));
            harness.listener.onBlockDispense(harness.dispense(target, Material.IRON_AXE));
            setData(target, "minecraft:gold_block");
            harness.runNextTick();
            BlockChange change = harness.captureSingleChange();
            assertEquals("minecraft:stone", change.beforeData());
            assertEquals("minecraft:gold_block", change.afterData());
            assertEquals("Dispenser", change.actorName());
        }
    }

    @Test
    void dispenserTntPrimingRemainsOwnedByDedicatedEvent() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:tnt[unstable=false]");
            when(target.getType()).thenReturn(Material.TNT);
            harness.listener.onBlockDispense(harness.dispense(target, Material.FLINT_AND_STEEL));
            TNTPrimeEvent prime = mock(TNTPrimeEvent.class);
            when(prime.getBlock()).thenReturn(target);
            when(prime.getCause()).thenReturn(TNTPrimeEvent.PrimeCause.DISPENSER);
            harness.listener.onTntPrime(prime);
            setData(target, "minecraft:air");
            harness.runNextTick();
            assertEquals(ChangeAction.TNT_PRIME, harness.captureSingleChange().action());
        }
    }

    @Test
    void dispenserFallbackDoesNotLoadAnUnloadedChunkOrWorld() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.dispenseTarget("minecraft:air");
            harness.listener.onBlockDispense(harness.dispense(target, Material.STONE));
            setData(target, "minecraft:stone");
            when(harness.world.isChunkLoaded(1, 1)).thenReturn(false);
            harness.runNextTick();
            verify(harness.database, never()).insertAsync(any());
        }
    }

    private static void setData(Block block, String value) {
        BlockData data = iceData(value);
        when(block.getBlockData()).thenReturn(data);
    }

    @Test
    void recordsEntityBlockChangesWithEntityIdentityAndCause() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            UUID entityUuid = UUID.fromString("f9c6b634-0586-429d-b4e7-d50e16ab6d8c");
            Entity entity = mock(Entity.class);
            Block target = harness.block(30, 80, 30, "minecraft:grass_block", "minecraft:air");
            EntityChangeBlockEvent event = mock(EntityChangeBlockEvent.class);

            when(entity.getUniqueId()).thenReturn(entityUuid);
            when(entity.getType()).thenReturn(EntityType.ENDERMAN);
            when(event.getEntity()).thenReturn(entity);
            when(event.getBlock()).thenReturn(target);

            harness.listener.onEntityChangeBlock(event);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.ENTITY_CHANGE_BLOCK, change.action());
            assertEquals(entityUuid.toString(), change.actorUuid());
            assertEquals("Entity Block Change: Enderman", change.actorName());
            assertEquals("minecraft:air", change.afterData());
        }
    }

    @Test
    void recordsNaturalGrowthFadeFormSpreadAndDecayAsActualTransitions() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block grown = harness.block(40, 64, 40, "minecraft:wheat[age=6]", "minecraft:wheat[age=7]");
            Block faded = harness.block(41, 64, 40, "minecraft:ice", "minecraft:water[level=0]");
            Block formed = harness.block(42, 64, 40, "minecraft:water[level=0]", "minecraft:ice");
            Block spread = harness.block(43, 64, 40, "minecraft:air", "minecraft:vine[east=true]");
            Block source = mock(Block.class);
            BlockState spreadState = mock(BlockState.class);
            Block decayed = harness.block(44, 64, 40, "minecraft:oak_leaves[persistent=false]", "minecraft:air");

            BlockGrowEvent growEvent = mock(BlockGrowEvent.class);
            when(growEvent.getBlock()).thenReturn(grown);
            BlockFadeEvent fadeEvent = mock(BlockFadeEvent.class);
            when(fadeEvent.getBlock()).thenReturn(faded);
            BlockFormEvent formEvent = mock(BlockFormEvent.class);
            when(formEvent.getBlock()).thenReturn(formed);
            BlockSpreadEvent spreadEvent = mock(BlockSpreadEvent.class);
            when(spreadEvent.getBlock()).thenReturn(spread);
            when(spreadEvent.getSource()).thenReturn(source);
            when(spreadEvent.getNewState()).thenReturn(spreadState);
            when(source.getType()).thenReturn(Material.VINE);
            when(spreadState.getType()).thenReturn(Material.VINE);
            LeavesDecayEvent decayEvent = mock(LeavesDecayEvent.class);
            when(decayEvent.getBlock()).thenReturn(decayed);

            harness.listener.onBlockGrow(growEvent);
            harness.listener.onBlockFade(fadeEvent);
            harness.listener.onBlockForm(formEvent);
            harness.listener.onFireSpread(spreadEvent);
            harness.listener.onLeavesDecay(decayEvent);
            harness.runAllTasks();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(5)).insertAsync(changes.capture());
            assertEquals(
                    List.of(ChangeAction.BLOCK_GROW, ChangeAction.BLOCK_FADE, ChangeAction.BLOCK_FORM,
                            ChangeAction.BLOCK_SPREAD, ChangeAction.LEAVES_DECAY),
                    changes.getAllValues().stream().map(BlockChange::action).toList()
            );
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("listenerRegistrationOrders")
    void recordsNaturalFormationOnlyOnceWhenTheGrowthHandlerReceivesItsSubclass(
            String registrationOrder,
            boolean specializedFirst
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.block(45, 64, 40, "minecraft:water[level=0]", "minecraft:ice");
            BlockFormEvent event = mock(BlockFormEvent.class);
            when(event.getBlock()).thenReturn(target);

            if (specializedFirst) {
                harness.listener.onBlockForm(event);
            }
            harness.listener.onBlockGrow(event);
            if (!specializedFirst) {
                harness.listener.onBlockForm(event);
            }

            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.BLOCK_FORM, change.action());
            assertEquals("SYSTEM", change.actorUuid());
            assertEquals("Natural Block Form", change.actorName());
            assertEquals("minecraft:ice", change.afterData());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("specializedSpreadListenerOrders")
    void recordsSpreadOnlyOnceWithItsAuthoritativeSpecializedCause(
            String registrationOrder,
            boolean fireSpread,
            boolean specializedFirst
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            String afterData = fireSpread
                    ? "minecraft:fire[age=0,east=false,north=false,south=false,up=false,west=false]"
                    : "minecraft:vine[east=true]";
            Material spreadMaterial = fireSpread ? Material.FIRE : Material.VINE;
            Block target = harness.block(46, 64, 40, "minecraft:air", afterData);
            Block source = mock(Block.class);
            BlockState newState = mock(BlockState.class);
            BlockSpreadEvent event = mock(BlockSpreadEvent.class);
            when(event.getBlock()).thenReturn(target);
            when(event.getSource()).thenReturn(source);
            when(event.getNewState()).thenReturn(newState);
            when(source.getType()).thenReturn(spreadMaterial);
            when(newState.getType()).thenReturn(spreadMaterial);

            if (specializedFirst) {
                harness.listener.onFireSpread(event);
            }
            harness.listener.onBlockGrow(event);
            harness.listener.onBlockForm(event);
            if (!specializedFirst) {
                harness.listener.onFireSpread(event);
            }

            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(fireSpread ? ChangeAction.FIRE_SPREAD : ChangeAction.BLOCK_SPREAD, change.action());
            assertEquals("SYSTEM", change.actorUuid());
            assertEquals(fireSpread ? "Fire Spread" : "Natural Block Spread", change.actorName());
            assertEquals(afterData, change.afterData());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("entityFormationListenerOrders")
    void recordsEntityFormationOnlyOnceWithoutLosingPlayerOrEntityAttribution(
            String registrationOrder,
            boolean playerActor,
            boolean specializedFirst
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            UUID entityUuid = UUID.fromString("7d72a4f5-4b7e-406c-b044-8369ecfc6dd8");
            Entity actor = playerActor ? harness.player : mock(Entity.class);
            if (!playerActor) {
                when(actor.getUniqueId()).thenReturn(entityUuid);
                when(actor.getType()).thenReturn(EntityType.SNOW_GOLEM);
            }
            Block target = harness.block(47, 64, 40, "minecraft:air", "minecraft:snow[layers=1]");
            EntityBlockFormEvent event = mock(EntityBlockFormEvent.class);
            when(event.getBlock()).thenReturn(target);
            when(event.getEntity()).thenReturn(actor);

            if (specializedFirst) {
                harness.listener.onEntityBlockForm(event);
            }
            harness.listener.onBlockGrow(event);
            harness.listener.onBlockForm(event);
            if (!specializedFirst) {
                harness.listener.onEntityBlockForm(event);
            }

            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.ENTITY_BLOCK_FORM, change.action());
            assertEquals(playerActor ? PLAYER_UUID.toString() : entityUuid.toString(), change.actorUuid());
            assertEquals(playerActor ? "Builder" : "Entity Block Form: Snow Golem", change.actorName());
            assertEquals("minecraft:snow[layers=1]", change.afterData());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("listenerRegistrationOrders")
    void disabledFireSpreadCannotBeLoggedThroughGenericAncestorHandlers(
            String registrationOrder,
            boolean specializedFirst
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block target = harness.block(
                    48, 64, 40,
                    "minecraft:air",
                    "minecraft:fire[age=0,east=false,north=false,south=false,up=false,west=false]"
            );
            Block source = mock(Block.class);
            BlockState newState = mock(BlockState.class);
            BlockSpreadEvent event = mock(BlockSpreadEvent.class);
            when(harness.config.getBoolean("log-fire-spread", true)).thenReturn(false);
            when(event.getBlock()).thenReturn(target);
            when(event.getSource()).thenReturn(source);
            when(event.getNewState()).thenReturn(newState);
            when(source.getType()).thenReturn(Material.FIRE);
            when(newState.getType()).thenReturn(Material.FIRE);

            if (specializedFirst) {
                harness.listener.onFireSpread(event);
            }
            harness.listener.onBlockGrow(event);
            harness.listener.onBlockForm(event);
            if (!specializedFirst) {
                harness.listener.onFireSpread(event);
            }

            verify(harness.database, never()).insertAsync(any());
            verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));
        }
    }

    @Test
    void recordsStructureAndFertilizationChangesWithAvailablePlayerAttribution() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block trunk = harness.block(50, 64, 50, "minecraft:air", "minecraft:oak_log[axis=y]");
            Block leaves = harness.block(50, 65, 50, "minecraft:air", "minecraft:oak_leaves[persistent=false]");
            StructureGrowEvent structureEvent = mock(StructureGrowEvent.class);
            BlockState trunkState = harness.state(trunk);
            BlockState leavesState = harness.state(leaves);
            when(structureEvent.getBlocks()).thenReturn(List.of(trunkState, leavesState));
            when(structureEvent.isFromBonemeal()).thenReturn(false);

            Block crop = harness.block(60, 64, 60, "minecraft:wheat[age=2]", "minecraft:wheat[age=4]");
            BlockFertilizeEvent fertilizeEvent = mock(BlockFertilizeEvent.class);
            BlockState cropState = harness.state(crop);
            when(fertilizeEvent.getBlocks()).thenReturn(List.of(cropState));
            when(fertilizeEvent.getPlayer()).thenReturn(harness.player);

            harness.listener.onStructureGrow(structureEvent);
            harness.listener.onBlockFertilize(fertilizeEvent);
            harness.runAllTasks();

            ArgumentCaptor<BlockChange> changes = ArgumentCaptor.forClass(BlockChange.class);
            verify(harness.database, times(3)).insertAsync(changes.capture());
            assertEquals(
                    List.of(ChangeAction.STRUCTURE_GROW, ChangeAction.STRUCTURE_GROW,
                            ChangeAction.FERTILIZE),
                    changes.getAllValues().stream().map(BlockChange::action).toList()
            );
            BlockChange fertilized = changes.getAllValues().getLast();
            assertEquals(PLAYER_UUID.toString(), fertilized.actorUuid());
            assertEquals("Builder", fertilized.actorName());
        }
    }

    @Test
    void recordsPlayerInteractionsThatActuallyChangeBlockData() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block door = harness.block(
                    70, 64, 70,
                    "minecraft:oak_door[half=lower,open=false]",
                    "minecraft:oak_door[half=lower,open=true]"
            );
            PlayerInteractEvent event = harness.interactEvent(door);

            harness.listener.onPlayerInteract(event);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.PLAYER_INTERACT, change.action());
            assertEquals(PLAYER_UUID.toString(), change.actorUuid());
            assertEquals("Builder", change.actorName());
            assertEquals("minecraft:oak_door[half=lower,open=true]", change.afterData());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("transientBlockInteractions")
    void doesNotRecordTransientInteractionsWhoseAutomaticResetIsNotObserved(
            String interactionName,
            Material material,
            Action action,
            String beforeData,
            String afterData
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block block = harness.block(71, 64, 71, beforeData, afterData);
            PlayerInteractEvent event = harness.interactEvent(block);
            when(block.getType()).thenReturn(material);
            when(event.getAction()).thenReturn(action);

            harness.listener.onPlayerInteract(event);

            verify(harness.database, never()).insertAsync(any());
            verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));
            verify(block, never()).getBlockData();
            verify(block, never()).getState();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("persistentControlInteractions")
    void keepsPersistentControlsAndPhysicalBlockChangesInHistory(
            String interactionName,
            Material material,
            Action action,
            String beforeData,
            String afterData
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block block = harness.block(72, 64, 72, beforeData, afterData);
            PlayerInteractEvent event = harness.interactEvent(block);
            when(block.getType()).thenReturn(material);
            when(event.getAction()).thenReturn(action);

            harness.listener.onPlayerInteract(event);
            harness.runNextTick();

            BlockChange change = harness.captureSingleChange();
            assertEquals(ChangeAction.PLAYER_INTERACT, change.action());
            assertEquals(PLAYER_UUID.toString(), change.actorUuid());
            assertEquals(beforeData, change.beforeData());
            assertEquals(afterData, change.afterData());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inventoryBearingStructuralInteractions")
    void preservesInventorySnapshotsWhenPlayerInteractionsChangeBlockData(
            String interactionName,
            String beforeData,
            String afterData,
            Material material,
            boolean beforeOccupied
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block interactable = harness.block(75, 64, 75, beforeData, afterData);
            boolean lectern = material == Material.LECTERN;
            TileStateInventoryHolder beforeState = lectern
                    ? mock(Lectern.class)
                    : mock(TileStateInventoryHolder.class);
            TileStateInventoryHolder afterState = lectern
                    ? mock(Lectern.class)
                    : mock(TileStateInventoryHolder.class);
            Inventory beforeInventory = mock(Inventory.class);
            Inventory afterInventory = mock(Inventory.class);
            ItemStack[] occupiedContents = new ItemStack[]{mock(ItemStack.class)};
            ItemStack[] emptyContents = new ItemStack[]{null};
            ItemStack[] beforeContents = beforeOccupied ? occupiedContents : emptyContents;
            ItemStack[] afterContents = beforeOccupied ? emptyContents : occupiedContents;
            byte[] serializedBefore = beforeOccupied ? new byte[]{1, 0, 0, 0, 1, 0, 0, 0, 1, 1} : new byte[]{1, 0, 0, 0, 1, 0, 0, 0, 0};
            byte[] serializedAfter = beforeOccupied ? new byte[]{1, 0, 0, 0, 1, 0, 0, 0, 0} : new byte[]{1, 0, 0, 0, 1, 0, 0, 0, 1, 1};

            when(beforeState.getSnapshotInventory()).thenReturn(beforeInventory);
            when(beforeInventory.getContents()).thenReturn(beforeContents);
            when(afterState.getSnapshotInventory()).thenReturn(afterInventory);
            when(afterInventory.getContents()).thenReturn(afterContents);
            when(interactable.getType()).thenReturn(material);
            when(interactable.getState()).thenReturn(beforeState, afterState);

            try (MockedStatic<ItemStack> itemStacks = mockStatic(ItemStack.class)) {
                itemStacks.when(() -> ItemStack.serializeItemsAsBytes(beforeContents))
                        .thenReturn(serializedBefore);
                itemStacks.when(() -> ItemStack.serializeItemsAsBytes(afterContents))
                        .thenReturn(serializedAfter);
                itemStacks.when(() -> ItemStack.deserializeItemsFromBytes(serializedBefore))
                        .thenReturn(beforeContents);
                itemStacks.when(() -> ItemStack.deserializeItemsFromBytes(serializedAfter))
                        .thenReturn(afterContents);

                harness.listener.onPlayerInteract(harness.interactEvent(interactable));
                harness.runNextTick();

                BlockChange change = harness.captureSingleChange();
                assertEquals(ChangeAction.PLAYER_INTERACT, change.action());
                assertEquals(beforeData, change.beforeData());
                assertEquals(afterData, change.afterData());
                assertNotNull(change.beforeEntityData());
                assertNotNull(change.afterEntityData());
                assertFalse(Arrays.equals(change.beforeEntityData(), change.afterEntityData()));

                Block restorationBlock = mock(Block.class);
                TileStateInventoryHolder restorationState = lectern
                        ? mock(Lectern.class)
                        : mock(TileStateInventoryHolder.class);
                Inventory restorationInventory = mock(Inventory.class);
                when(restorationState.getSnapshotInventory()).thenReturn(restorationInventory);
                when(restorationState.update(true, false)).thenReturn(true);
                when(restorationBlock.getState()).thenReturn(restorationState);

                BlockEntitySnapshot.restore(restorationBlock, change.beforeEntityData());
                verify(restorationInventory).setContents(beforeContents);
                BlockEntitySnapshot.restore(restorationBlock, change.afterEntityData());
                verify(restorationInventory).setContents(afterContents);
            }
        }
    }

    @Test
    void recordsJukeboxDiscSwapWithUnchangedHasRecordFlagAsSystemPlaylistHistory() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            String data = "minecraft:jukebox[has_record=true,playlist_mode=true]";
            Block block = harness.block(75, 64, 75, data, data);
            when(block.getType()).thenReturn(Material.JUKEBOX);
            ItemStack flurry = mock(ItemStack.class);
            ItemStack other = mock(ItemStack.class);
            when(flurry.getType()).thenReturn(Material.MUSIC_DISC_FLURRY);
            when(other.getType()).thenReturn(Material.MUSIC_DISC_CAT);
            ItemStack[] before = {other};
            ItemStack[] after = {flurry};
            Jukebox first = jukeboxState(before);
            Jukebox second = jukeboxState(after);
            when(block.getState()).thenReturn(first, second);
            byte[] firstBytes = {1,0,0,0,1,0,0,0,1,1};
            byte[] secondBytes = {1,0,0,0,1,0,0,0,1,2};
            try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
                stacks.when(() -> ItemStack.serializeItemsAsBytes(before)).thenReturn(firstBytes);
                stacks.when(() -> ItemStack.serializeItemsAsBytes(after)).thenReturn(secondBytes);
                stacks.when(() -> ItemStack.deserializeItemsFromBytes(firstBytes)).thenReturn(before);
                stacks.when(() -> ItemStack.deserializeItemsFromBytes(secondBytes)).thenReturn(after);
                harness.listener.onPlayerInteract(harness.interactEvent(block));
                harness.runNextTick();
                BlockChange change = harness.captureSingleChange();
                assertEquals(data, change.beforeData());
                assertEquals(data, change.afterData());
                assertEquals("SYSTEM", change.actorUuid());
                assertEquals("Jukebox Playlist", change.actorName());
                assertFalse(Arrays.equals(change.beforeEntityData(), change.afterEntityData()));
            }
        }
    }

    @Test
    void playlistModeOnlyChangeAndPlaybackNoOpDoNotCreateHistory() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block block = harness.block(75, 64, 75, "minecraft:jukebox[has_record=false,playlist_mode=false]",
                    "minecraft:jukebox[has_record=false,playlist_mode=true]");
            when(block.getType()).thenReturn(Material.JUKEBOX);
            ItemStack[] contents = {null};
            Jukebox state = jukeboxState(contents);
            when(block.getState()).thenReturn(state);
            byte[] empty = {1,0,0,0,1,0,0,0,0};
            try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
                stacks.when(() -> ItemStack.serializeItemsAsBytes(contents)).thenReturn(empty);
                harness.listener.onPlayerInteract(harness.interactEvent(block));
                harness.runNextTick();
                verify(harness.database, never()).insertAsync(any());
            }
        }
    }

    private static Jukebox jukeboxState(ItemStack[] contents) {
        Jukebox state = mock(Jukebox.class);
        JukeboxInventory inventory = mock(JukeboxInventory.class);
        when(state.getSnapshotInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(contents);
        return state;
    }

    @Test
    void recordsBooksRemovedThroughLecternUiAfterAnUnchangedOpen() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            String occupiedData = "minecraft:lectern[facing=north,has_book=true,powered=false]";
            String emptyData = "minecraft:lectern[facing=north,has_book=false,powered=false]";
            Block lecternBlock = harness.block(76, 64, 76, occupiedData, emptyData);
            BlockData occupiedBlockData = mock(BlockData.class);
            BlockData emptyBlockData = mock(BlockData.class);
            Lectern occupiedState = mock(Lectern.class);
            Lectern emptyState = mock(Lectern.class);
            Inventory occupiedInventory = mock(Inventory.class);
            Inventory emptyInventory = mock(Inventory.class);
            ItemStack[] book = new ItemStack[]{mock(ItemStack.class)};
            ItemStack[] empty = new ItemStack[]{null};
            byte[] serializedBook = new byte[]{1, 0, 0, 0, 1, 0, 0, 0, 1, 7};
            byte[] serializedEmpty = new byte[]{1, 0, 0, 0, 1, 0, 0, 0, 0};

            when(occupiedBlockData.getAsString()).thenReturn(occupiedData);
            when(emptyBlockData.getAsString()).thenReturn(emptyData);
            when(lecternBlock.getType()).thenReturn(Material.LECTERN);
            when(lecternBlock.getBlockData()).thenReturn(occupiedBlockData, occupiedBlockData, emptyBlockData);
            when(lecternBlock.getState()).thenReturn(occupiedState, emptyState);
            when(occupiedState.getBlock()).thenReturn(lecternBlock);
            when(occupiedState.getBlockData()).thenReturn(occupiedBlockData);
            when(occupiedState.getSnapshotInventory()).thenReturn(occupiedInventory);
            when(occupiedState.getPage()).thenReturn(4);
            when(occupiedInventory.getContents()).thenReturn(book);
            when(emptyState.getSnapshotInventory()).thenReturn(emptyInventory);
            when(emptyInventory.getContents()).thenReturn(empty);

            PlayerTakeLecternBookEvent takeBook = mock(PlayerTakeLecternBookEvent.class);
            when(takeBook.getLectern()).thenReturn(occupiedState);
            when(takeBook.getPlayer()).thenReturn(harness.player);

            try (MockedStatic<ItemStack> itemStacks = mockStatic(ItemStack.class)) {
                itemStacks.when(() -> ItemStack.serializeItemsAsBytes(book)).thenReturn(serializedBook);
                itemStacks.when(() -> ItemStack.serializeItemsAsBytes(empty)).thenReturn(serializedEmpty);
                itemStacks.when(() -> ItemStack.deserializeItemsFromBytes(serializedBook)).thenReturn(book);
                itemStacks.when(() -> ItemStack.deserializeItemsFromBytes(serializedEmpty)).thenReturn(empty);

                harness.listener.onPlayerInteract(harness.interactEvent(lecternBlock));
                harness.runNextTick();
                verify(harness.database, never()).insertAsync(any());

                harness.listener.onPlayerTakeLecternBook(takeBook);
                harness.runNextTick();

                BlockChange change = harness.captureSingleChange();
                assertEquals(ChangeAction.PLAYER_INTERACT, change.action());
                assertEquals(PLAYER_UUID.toString(), change.actorUuid());
                assertEquals("Builder", change.actorName());
                assertEquals(occupiedData, change.beforeData());
                assertEquals(emptyData, change.afterData());
                assertNotNull(change.beforeEntityData());
                assertNotNull(change.afterEntityData());
                assertFalse(Arrays.equals(change.beforeEntityData(), change.afterEntityData()));

                Block restorationBlock = mock(Block.class);
                Lectern restorationState = mock(Lectern.class);
                Inventory restorationInventory = mock(Inventory.class);
                when(restorationState.getSnapshotInventory()).thenReturn(restorationInventory);
                when(restorationState.update(true, false)).thenReturn(true);
                when(restorationBlock.getState()).thenReturn(restorationState);

                BlockEntitySnapshot.restore(restorationBlock, change.beforeEntityData());
                verify(restorationInventory).setContents(book);
                verify(restorationState).setPage(4);

                BlockEntitySnapshot.restore(restorationBlock, change.afterEntityData());
                verify(restorationInventory).setContents(empty);
                verify(restorationState).setPage(0);
            }
        }
    }

    @Test
    void doesNotRecordLecternBookRemovalWhileLoggingIsSuppressed() {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            PlayerTakeLecternBookEvent takeBook = mock(PlayerTakeLecternBookEvent.class);

            BlockLoggingSuppression.runSuppressed(() -> harness.listener.onPlayerTakeLecternBook(takeBook));

            verify(takeBook, never()).getLectern();
            verify(harness.database, never()).insertAsync(any());
            verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ordinaryContainerInteractions")
    void doesNotSerializeOrLogInventoriesWhenAPlayerOnlyOpensAContainer(
            String containerName,
            Material material,
            String blockData
    ) {
        try (DeferredChangeHarness harness = new DeferredChangeHarness()) {
            Block container = harness.block(80, 64, 80, blockData, blockData);
            TileStateInventoryHolder inventoryState = mock(TileStateInventoryHolder.class);
            when(container.getType()).thenReturn(material);
            when(container.getState()).thenReturn(inventoryState);

            try (MockedStatic<ItemStack> itemStacks = mockStatic(ItemStack.class)) {
                harness.listener.onPlayerInteract(harness.interactEvent(container));

                verify(harness.database, never()).insertAsync(any());
                verify(inventoryState, never()).getSnapshotInventory();
                verify(harness.scheduler, never()).runTask(eq(harness.plugin), any(Runnable.class));
                itemStacks.verifyNoInteractions();
            }
        }
    }

    private static Stream<Arguments> playerIgnitionProjectiles() {
        return Stream.of(
                Arguments.of(
                        "player-fired flaming arrow",
                        BlockIgniteEvent.IgniteCause.ARROW,
                        EntityType.ARROW
                ),
                Arguments.of(
                        "player-launched fireball",
                        BlockIgniteEvent.IgniteCause.FIREBALL,
                        EntityType.FIREBALL
                ),
                Arguments.of(
                        "player-launched small fireball",
                        BlockIgniteEvent.IgniteCause.FIREBALL,
                        EntityType.SMALL_FIREBALL
                )
        );
    }

    private static Stream<Arguments> nonPlayerProjectileShooters() {
        return Stream.of(
                Arguments.of("non-player projectile shooter", true),
                Arguments.of("unknown projectile shooter", false)
        );
    }

    private static Stream<Arguments> listenerRegistrationOrders() {
        return Stream.of(
                Arguments.of("specialized listener runs first", true),
                Arguments.of("generic listeners run first", false)
        );
    }

    private static Stream<Arguments> specializedSpreadListenerOrders() {
        return Stream.of(
                Arguments.of("fire spread with specialized listener first", true, true),
                Arguments.of("fire spread with generic listeners first", true, false),
                Arguments.of("natural spread with specialized listener first", false, true),
                Arguments.of("natural spread with generic listeners first", false, false)
        );
    }

    private static Stream<Arguments> entityFormationListenerOrders() {
        return Stream.of(
                Arguments.of("entity formation with specialized listener first", false, true),
                Arguments.of("entity formation with generic listeners first", false, false),
                Arguments.of("player formation with specialized listener first", true, true),
                Arguments.of("player formation with generic listeners first", true, false)
        );
    }

    private static Stream<Arguments> transientBlockInteractions() {
        return Stream.of(
                Arguments.of(
                        "stone button press",
                        Material.STONE_BUTTON,
                        Action.RIGHT_CLICK_BLOCK,
                        "minecraft:stone_button[face=wall,facing=north,powered=false]",
                        "minecraft:stone_button[face=wall,facing=north,powered=true]"
                ),
                Arguments.of(
                        "oak button press",
                        Material.OAK_BUTTON,
                        Action.RIGHT_CLICK_BLOCK,
                        "minecraft:oak_button[face=wall,facing=north,powered=false]",
                        "minecraft:oak_button[face=wall,facing=north,powered=true]"
                ),
                Arguments.of(
                        "polished blackstone button press",
                        Material.POLISHED_BLACKSTONE_BUTTON,
                        Action.RIGHT_CLICK_BLOCK,
                        "minecraft:polished_blackstone_button[face=wall,facing=north,powered=false]",
                        "minecraft:polished_blackstone_button[face=wall,facing=north,powered=true]"
                ),
                Arguments.of(
                        "stone pressure-plate activation",
                        Material.STONE_PRESSURE_PLATE,
                        Action.PHYSICAL,
                        "minecraft:stone_pressure_plate[powered=false]",
                        "minecraft:stone_pressure_plate[powered=true]"
                ),
                Arguments.of(
                        "oak pressure-plate activation",
                        Material.OAK_PRESSURE_PLATE,
                        Action.PHYSICAL,
                        "minecraft:oak_pressure_plate[powered=false]",
                        "minecraft:oak_pressure_plate[powered=true]"
                ),
                Arguments.of(
                        "polished blackstone pressure-plate activation",
                        Material.POLISHED_BLACKSTONE_PRESSURE_PLATE,
                        Action.PHYSICAL,
                        "minecraft:polished_blackstone_pressure_plate[powered=false]",
                        "minecraft:polished_blackstone_pressure_plate[powered=true]"
                ),
                Arguments.of(
                        "light weighted pressure-plate activation",
                        Material.LIGHT_WEIGHTED_PRESSURE_PLATE,
                        Action.PHYSICAL,
                        "minecraft:light_weighted_pressure_plate[power=0]",
                        "minecraft:light_weighted_pressure_plate[power=1]"
                ),
                Arguments.of(
                        "heavy weighted pressure-plate activation",
                        Material.HEAVY_WEIGHTED_PRESSURE_PLATE,
                        Action.PHYSICAL,
                        "minecraft:heavy_weighted_pressure_plate[power=0]",
                        "minecraft:heavy_weighted_pressure_plate[power=1]"
                ),
                Arguments.of(
                        "tripwire activation resets after the player leaves",
                        Material.TRIPWIRE,
                        Action.PHYSICAL,
                        "minecraft:tripwire[attached=true,disarmed=false,east=true,north=false,powered=false,south=false,west=true]",
                        "minecraft:tripwire[attached=true,disarmed=false,east=true,north=false,powered=true,south=false,west=true]"
                ),
                Arguments.of(
                        "red-bed foot occupancy resets after the player leaves",
                        Material.RED_BED,
                        Action.RIGHT_CLICK_BLOCK,
                        "minecraft:red_bed[facing=north,occupied=false,part=foot]",
                        "minecraft:red_bed[facing=north,occupied=true,part=foot]"
                ),
                Arguments.of(
                        "blue-bed head occupancy resets after the player leaves",
                        Material.BLUE_BED,
                        Action.RIGHT_CLICK_BLOCK,
                        "minecraft:blue_bed[facing=south,occupied=false,part=head]",
                        "minecraft:blue_bed[facing=south,occupied=true,part=head]"
                )
        );
    }

    private static Stream<Arguments> persistentControlInteractions() {
        return Stream.of(
                Arguments.of(
                        "lever activation persists after the interaction",
                        Material.LEVER,
                        Action.RIGHT_CLICK_BLOCK,
                        "minecraft:lever[face=wall,facing=north,powered=false]",
                        "minecraft:lever[face=wall,facing=north,powered=true]"
                ),
                Arguments.of(
                        "farmland trampling remains a tracked physical block change",
                        Material.FARMLAND,
                        Action.PHYSICAL,
                        "minecraft:farmland[moisture=7]",
                        "minecraft:dirt"
                )
        );
    }

    private static Stream<Arguments> ordinaryContainerInteractions() {
        return Stream.of(
                Arguments.of("chest", Material.CHEST,
                        "minecraft:chest[facing=north,type=single,waterlogged=false]"),
                Arguments.of("trapped chest", Material.TRAPPED_CHEST,
                        "minecraft:trapped_chest[facing=north,type=single,waterlogged=false]"),
                Arguments.of("barrel", Material.BARREL,
                        "minecraft:barrel[facing=north,open=false]"),
                Arguments.of("hopper", Material.HOPPER,
                        "minecraft:hopper[enabled=true,facing=down]"),
                Arguments.of("furnace", Material.FURNACE,
                        "minecraft:furnace[facing=north,lit=false]"),
                Arguments.of("shulker box", Material.SHULKER_BOX,
                        "minecraft:shulker_box[facing=up]"),
                Arguments.of("dispenser", Material.DISPENSER,
                        "minecraft:dispenser[facing=north,triggered=false]"),
                Arguments.of("dropper", Material.DROPPER,
                        "minecraft:dropper[facing=north,triggered=false]"),
                Arguments.of("brewing stand", Material.BREWING_STAND,
                        "minecraft:brewing_stand[has_bottle_0=false,has_bottle_1=false,has_bottle_2=false]"),
                Arguments.of("crafter", Material.CRAFTER,
                        "minecraft:crafter[crafting=false,orientation=north_up,triggered=false]")
        );
    }

    private static Stream<Arguments> inventoryBearingStructuralInteractions() {
        return Stream.of(
                Arguments.of(
                        "remove a book from a chiseled bookshelf",
                        "minecraft:chiseled_bookshelf[slot_0_occupied=true]",
                        "minecraft:chiseled_bookshelf[slot_0_occupied=false]",
                        Material.CHISELED_BOOKSHELF,
                        true
                ),
                Arguments.of(
                        "insert a book into a chiseled bookshelf",
                        "minecraft:chiseled_bookshelf[slot_0_occupied=false]",
                        "minecraft:chiseled_bookshelf[slot_0_occupied=true]",
                        Material.CHISELED_BOOKSHELF,
                        false
                ),
                Arguments.of(
                        "remove a book from a lectern",
                        "minecraft:lectern[facing=north,has_book=true,powered=false]",
                        "minecraft:lectern[facing=north,has_book=false,powered=false]",
                        Material.LECTERN,
                        true
                ),
                Arguments.of(
                        "insert a book into a lectern",
                        "minecraft:lectern[facing=north,has_book=false,powered=false]",
                        "minecraft:lectern[facing=north,has_book=true,powered=false]",
                        Material.LECTERN,
                        false
                ),
                Arguments.of(
                        "remove a music disc from a jukebox",
                        "minecraft:jukebox[has_record=true]",
                        "minecraft:jukebox[has_record=false]",
                        Material.JUKEBOX,
                        true
                ),
                Arguments.of(
                        "insert a music disc into a jukebox",
                        "minecraft:jukebox[has_record=false]",
                        "minecraft:jukebox[has_record=true]",
                        Material.JUKEBOX,
                        false
                )
        );
    }

    private static Stream<Arguments> postBreakTransitions() {
        return Stream.of(
                Arguments.of(
                        "waterlogged block",
                        "minecraft:oak_slab[type=bottom,waterlogged=true]",
                        "minecraft:water[level=0]"
                ),
                Arguments.of(
                        "ice becoming water",
                        "minecraft:ice",
                        "minecraft:water[level=0]"
                )
        );
    }

    private static Stream<Arguments> pairedStructures() {
        return Stream.of(
                Arguments.of(
                        "door",
                        BlockFace.UP,
                        "minecraft:oak_door[half=lower]",
                        "minecraft:oak_door[half=upper]"
                ),
                Arguments.of(
                        "bed",
                        BlockFace.NORTH,
                        "minecraft:red_bed[part=foot]",
                        "minecraft:red_bed[part=head]"
                )
        );
    }

    private static BlockState mockReplacedState(PlacedPart part) {
        World world = mock(World.class);
        Block block = mock(Block.class);
        BlockState replacedState = mock(BlockState.class);
        BlockData beforeData = mock(BlockData.class);
        BlockData afterData = mock(BlockData.class);

        when(world.getName()).thenReturn("world");
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(part.x());
        when(block.getY()).thenReturn(part.y());
        when(block.getZ()).thenReturn(part.z());
        when(block.getBlockData()).thenReturn(afterData);
        when(afterData.getAsString()).thenReturn(part.afterData());
        when(replacedState.getBlock()).thenReturn(block);
        when(replacedState.getBlockData()).thenReturn(beforeData);
        when(beforeData.getAsString()).thenReturn(part.beforeData());

        return replacedState;
    }

    private static Stream<Arguments> multiBlockPlacements() {
        return Stream.of(
                Arguments.of("bed", List.of(
                        new PlacedPart(10, 64, 10, "minecraft:air",
                                "minecraft:red_bed[facing=north,occupied=false,part=foot]"),
                        new PlacedPart(10, 64, 9, "minecraft:air",
                                "minecraft:red_bed[facing=north,occupied=false,part=head]")
                )),
                Arguments.of("door", List.of(
                        new PlacedPart(20, 64, 20, "minecraft:air",
                                "minecraft:oak_door[facing=east,half=lower,hinge=left,open=false,powered=false]"),
                        new PlacedPart(20, 65, 20, "minecraft:air",
                                "minecraft:oak_door[facing=east,half=upper,hinge=left,open=false,powered=false]")
                )),
                Arguments.of("tall plant", List.of(
                        new PlacedPart(30, 64, 30, "minecraft:air",
                                "minecraft:sunflower[half=lower]"),
                        new PlacedPart(30, 65, 30, "minecraft:air",
                                "minecraft:sunflower[half=upper]")
                )),
                Arguments.of("pointed dripstone", List.of(
                        new PlacedPart(40, 70, 40, "minecraft:air",
                                "minecraft:pointed_dripstone[thickness=base,vertical_direction=down]"),
                        new PlacedPart(40, 69, 40, "minecraft:air",
                                "minecraft:pointed_dripstone[thickness=tip,vertical_direction=down]")
                ))
        );
    }

    private static final class DeferredChangeHarness implements AutoCloseable {
        private final FragGuardPlugin plugin = mock(FragGuardPlugin.class);
        private final Database database = mock(Database.class);
        private final FileConfiguration config = mock(FileConfiguration.class);
        private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        private final BukkitTask task = mock(BukkitTask.class);
        private final World world = mock(World.class);
        private final Player player = mock(Player.class);
        private final Map<BlockCoordinate, Block> blocks = new HashMap<>();
        private final List<Runnable> scheduledTasks = new ArrayList<>();
        private final MockedStatic<Bukkit> bukkit = mockStaticBukkit();
        private final BlockChangeListener listener = new BlockChangeListener(plugin, database);

        private DeferredChangeHarness() {
            when(plugin.getConfig()).thenReturn(config);
            when(config.getBoolean("log-fire-spread", true)).thenReturn(true);
            when(config.getBoolean("log-liquid-flow", true)).thenReturn(true);
            when(config.getBoolean("log-explosions", true)).thenReturn(true);
            when(world.getName()).thenReturn("world");
            when(player.getUniqueId()).thenReturn(PLAYER_UUID);
            when(player.getName()).thenReturn("Builder");
            when(world.getBlockAt(anyInt(), anyInt(), anyInt()))
                    .thenAnswer(invocation -> blocks.get(new BlockCoordinate(
                            invocation.getArgument(0),
                            invocation.getArgument(1),
                            invocation.getArgument(2)
                    )));
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(invocation -> {
                scheduledTasks.add(invocation.getArgument(1));
                return task;
            });
        }

        private MockedStatic<Bukkit> mockStaticBukkit() {
            MockedStatic<Bukkit> mockedBukkit = org.mockito.Mockito.mockStatic(Bukkit.class);
            mockedBukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            mockedBukkit.when(Bukkit::getCurrentTick).thenReturn(500);
            mockedBukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
            return mockedBukkit;
        }

        private Block block(int x, int y, int z, String beforeData, String afterData) {
            Block block = mock(Block.class);
            BlockData before = mock(BlockData.class);
            BlockData after = mock(BlockData.class);
            BlockState state = mock(BlockState.class);

            when(before.getAsString()).thenReturn(beforeData);
            when(after.getAsString()).thenReturn(afterData);
            when(block.getWorld()).thenReturn(world);
            when(block.getX()).thenReturn(x);
            when(block.getY()).thenReturn(y);
            when(block.getZ()).thenReturn(z);
            when(block.getBlockData()).thenReturn(before, after);
            when(block.getState()).thenReturn(state);
            blocks.put(new BlockCoordinate(x, y, z), block);
            return block;
        }

        private Block dispenseTarget(String before) {
            Block target = block(21, 70, 20, before, before);
            setData(target, before);
            when(world.getMinHeight()).thenReturn(-64);
            when(world.getMaxHeight()).thenReturn(320);
            when(world.isChunkLoaded(1, 1)).thenReturn(true);
            return target;
        }

        private BlockDispenseEvent dispense(Block target, Material itemType) {
            Block dispenser = mock(Block.class);
            Directional direction = mock(Directional.class);
            when(dispenser.getType()).thenReturn(Material.DISPENSER);
            when(dispenser.getBlockData()).thenReturn(direction);
            when(direction.getFacing()).thenReturn(BlockFace.EAST);
            when(dispenser.getWorld()).thenReturn(world);
            int targetX = target.getX(), targetY = target.getY(), targetZ = target.getZ();
            when(dispenser.getX()).thenReturn(targetX - 1);
            when(dispenser.getY()).thenReturn(targetY);
            when(dispenser.getZ()).thenReturn(targetZ);
            ItemStack item = mock(ItemStack.class);
            when(item.getType()).thenReturn(itemType);
            BlockDispenseEvent event = mock(BlockDispenseEvent.class);
            when(event.getBlock()).thenReturn(dispenser);
            when(event.getItem()).thenReturn(item);
            when(event.getVelocity()).thenReturn(new Vector(targetX, targetY, targetZ));
            return event;
        }

        private Block fragileIce(Material material, String before) {
            Block block = block(60, 64, 60, before, before);
            when(block.getType()).thenReturn(material);
            BlockData data = iceData(before);
            when(block.getBlockData()).thenReturn(data);
            when(world.isChunkLoaded(3, 3)).thenReturn(true);
            return block;
        }

        private BlockState state(Block block) {
            BlockState state = mock(BlockState.class);
            when(state.getBlock()).thenReturn(block);
            return state;
        }

        private PlayerInteractEvent interactEvent(Block block) {
            PlayerInteractEvent event = mock(PlayerInteractEvent.class);
            when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
            when(event.useInteractedBlock()).thenReturn(Event.Result.DEFAULT);
            when(event.useItemInHand()).thenReturn(Event.Result.DEFAULT);
            when(event.getClickedBlock()).thenReturn(block);
            when(event.getPlayer()).thenReturn(player);
            return event;
        }

        private void runNextTick() {
            assertEquals(1, scheduledTasks.size());
            scheduledTasks.removeFirst().run();
        }

        private void runAllTasks() {
            while (!scheduledTasks.isEmpty()) {
                scheduledTasks.removeFirst().run();
            }
        }

        private BlockChange captureSingleChange() {
            ArgumentCaptor<BlockChange> change = ArgumentCaptor.forClass(BlockChange.class);
            verify(database).insertAsync(change.capture());
            return change.getValue();
        }

        @Override
        public void close() {
            bukkit.close();
        }
    }

    private static final class BreakHarness implements AutoCloseable {
        private static final StateChange UNCHANGED_AIR =
                new StateChange("minecraft:air", "minecraft:air");
        private static final BlockFace[] NEIGHBOR_FACES = {
                BlockFace.UP,
                BlockFace.DOWN,
                BlockFace.NORTH,
                BlockFace.SOUTH,
                BlockFace.EAST,
                BlockFace.WEST
        };

        private final FragGuardPlugin plugin =
                mock(FragGuardPlugin.class);
        private final Database database = mock(Database.class);
        private final BukkitScheduler scheduler =
                mock(BukkitScheduler.class);
        private final BukkitTask task = mock(BukkitTask.class);
        private final World world = mock(World.class);
        private final Player player = mock(Player.class);
        private final Map<BlockCoordinate, Block> blocks =
                new HashMap<>();
        private final List<Runnable> scheduledTasks =
                new ArrayList<>();
        private final MockedStatic<Bukkit> bukkit =
                mockStaticBukkit();
        private final BlockChangeListener listener =
                new BlockChangeListener(plugin, database);

        private BreakHarness() {
            when(world.getName()).thenReturn("world");
            when(player.getUniqueId()).thenReturn(PLAYER_UUID);
            when(player.getName()).thenReturn("Builder");
            when(world.getBlockAt(anyInt(), anyInt(), anyInt()))
                    .thenAnswer(invocation -> blocks.get(
                            new BlockCoordinate(
                                    invocation.getArgument(0),
                                    invocation.getArgument(1),
                                    invocation.getArgument(2)
                            )
                    ));
            when(scheduler.runTask(
                    eq(plugin),
                    any(Runnable.class)
            )).thenAnswer(invocation -> {
                scheduledTasks.add(invocation.getArgument(1));
                return task;
            });
        }

        private MockedStatic<Bukkit> mockStaticBukkit() {
            MockedStatic<Bukkit> mockedBukkit =
                    org.mockito.Mockito.mockStatic(Bukkit.class);
            mockedBukkit.when(Bukkit::getScheduler)
                    .thenReturn(scheduler);
            mockedBukkit.when(() -> Bukkit.getWorld("world"))
                    .thenReturn(world);
            return mockedBukkit;
        }

        private Neighborhood neighborhood(
                int x,
                int y,
                int z,
                String beforeData,
                String afterData,
                Map<BlockFace, StateChange> changedNeighbors
        ) {
            Block center = block(
                    x,
                    y,
                    z,
                    beforeData,
                    afterData
            );
            Map<BlockFace, Block> neighbors =
                    new EnumMap<>(BlockFace.class);

            for (BlockFace face : NEIGHBOR_FACES) {
                StateChange state = changedNeighbors.getOrDefault(
                        face,
                        UNCHANGED_AIR
                );
                Block neighbor = block(
                        x + face.getModX(),
                        y + face.getModY(),
                        z + face.getModZ(),
                        state.beforeData(),
                        state.afterData()
                );
                neighbors.put(face, neighbor);
                when(center.getRelative(face)).thenReturn(neighbor);
            }

            return new Neighborhood(center, neighbors);
        }

        private Block block(
                int x,
                int y,
                int z,
                String beforeData,
                String afterData
        ) {
            Block block = mock(Block.class);
            BlockData before = mock(BlockData.class);
            BlockData after = mock(BlockData.class);

            when(before.getAsString()).thenReturn(beforeData);
            when(after.getAsString()).thenReturn(afterData);
            when(block.getWorld()).thenReturn(world);
            when(block.getX()).thenReturn(x);
            when(block.getY()).thenReturn(y);
            when(block.getZ()).thenReturn(z);
            when(block.getBlockData()).thenReturn(before, after);
            blocks.put(new BlockCoordinate(x, y, z), block);
            return block;
        }

        private BlockBreakEvent breakEvent(Block block) {
            BlockBreakEvent event = mock(BlockBreakEvent.class);
            when(event.getPlayer()).thenReturn(player);
            when(event.getBlock()).thenReturn(block);
            return event;
        }

        private BlockPhysicsEvent physicsEvent(
                Block affectedBlock,
                Block sourceBlock
        ) {
            BlockPhysicsEvent event =
                    mock(BlockPhysicsEvent.class);
            when(event.getBlock()).thenReturn(affectedBlock);
            when(event.getSourceBlock()).thenReturn(sourceBlock);
            return event;
        }

        private void runNextTick() {
            assertEquals(1, scheduledTasks.size());
            scheduledTasks.removeFirst().run();
        }

        @Override
        public void close() {
            bukkit.close();
        }
    }

    private record Neighborhood(
            Block center,
            Map<BlockFace, Block> neighbors
    ) {
    }

    private record StateChange(
            String beforeData,
            String afterData
    ) {
    }

    private record BlockCoordinate(int x, int y, int z) {
    }

    private record PlacedPart(
            int x,
            int y,
            int z,
            String beforeData,
            String afterData
    ) {
    }
}
