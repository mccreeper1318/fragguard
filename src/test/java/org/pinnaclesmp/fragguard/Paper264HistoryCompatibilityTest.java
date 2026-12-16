package org.pinnaclesmp.fragguard;

import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Synthetic schema-v9 history using the unchanged 26.3 release wire format.
 * Actual 26.3 world/NBT conversion remains a final server validation case. */
class Paper264HistoryCompatibilityTest {
    private static final String PLAYER = "714ea63f-075e-4694-b2c4-ae06a79748aa";
    private static final String WORLD = "563fce36-6445-43e9-9e79-3bb6d0780b13";
    private static final String NETHER = "563fce36-6445-43e9-9e79-3bb6d0780b14";
    private static final String CHEST = "minecraft:chest[facing=north,type=single,waterlogged=false]";
    private static final String SHELF = "minecraft:oak_shelf[facing=north,powered=false,side_chain=unconnected,waterlogged=false]";
    @TempDir Path directory;
    private Database db;

    @AfterEach void close() {
        if (db != null) db.shutdown();
    }

    @Test
    void copiedV9HistoryAndResumableJobSurviveReopenAndNew264Writes() throws Exception {
        Path original = Files.createDirectory(directory.resolve("original"));
        Path upgraded = Files.createDirectory(directory.resolve("upgraded"));
        byte[] legacy = HistoricalSnapshotPreflightTest.inventorySnapshot(
                new byte[]{1,0,0,0,1,0,0,0,0}, false);
        long now = System.currentTimeMillis();
        db = start(original);
        db.insertRequiredAsync(List.of(
                new BlockChange(now-3000, PLAYER,"Builder","world",1,64,1,
                        ChangeAction.BREAK,CHEST,"minecraft:air",legacy,null),
                new BlockChange(now-2000, PLAYER,"Builder","world",2,64,2,
                        ChangeAction.BREAK,SHELF,"minecraft:air",legacy,null),
                new BlockChange(now-1000,PLAYER,"Builder","world_nether",3,64,3,
                        ChangeAction.PLACE,"minecraft:air","minecraft:stone")
        )).join();
        RollbackJob job = db.createRollbackJobAsync(PLAYER,"Builder","world",1,1,4,
                now-5000,now,false,List.of(new RollbackTarget("world",1,64,1,
                        CHEST,"minecraft:air",legacy,null))).join();
        RollbackJobChange queued = db.loadRollbackChangesAsync(job.id(),false).join().getFirst();
        db.prepareRollbackBatchAsync(job.id(),List.of(queued.withBeforeState("minecraft:air",null))).join();
        db.markRollbackBatchAppliedAsync(job.id(),List.of(new RollbackStepResult(queued.sequence(),true,false,CHEST,legacy))).join();
        db.completeRollbackJobAsync(job.id(),false).join();
        db.beginUndoAsync(job.id()).join();
        db.shutdown();
        db = null;

        Path originalDb=original.resolve("fragguard.db");
        Files.copy(originalDb,upgraded.resolve("fragguard.db"));
        byte[] originalBytes=Files.readAllBytes(originalDb);
        db=start(upgraded);
        assertEquals(9,Database.SCHEMA_VERSION);
        try (var connection=DriverManager.getConnection("jdbc:sqlite:"+upgraded.resolve("fragguard.db"));
             var statement=connection.createStatement();
             var version=statement.executeQuery("PRAGMA user_version")) {
            assertTrue(version.next());
            assertEquals(9,version.getInt(1));
        }
        assertEquals(2,db.lookupAsync("world",1,1,5,1,20,30).join().totalRows());
        assertEquals(3,db.lookupPlayerAsync(PLAYER,null,1,20,0,30).join().totalRows());
        var legacyRows=db.lookupAsync("world",1,1,5,1,20,30).join().rows();
        assertArrayEquals(legacy,legacyRows.stream().filter(r->r.x()==1).findFirst().orElseThrow().beforeEntityData());
        var recovered=db.loadResumableJobsAsync().join().stream().filter(j->j.id()==job.id()).findFirst().orElseThrow();
        assertEquals("UNDOING",recovered.status());
        var undo=db.loadRollbackChangesAsync(job.id(),true).join().getFirst();
        assertEquals(WORLD,undo.worldUuid());
        assertArrayEquals(legacy,undo.targetEntityData());
        assertArrayEquals(legacy,undo.appliedEntityData());

        db.insertRequiredAsync(List.of(new BlockChange(System.currentTimeMillis(),PLAYER,"Builder","world",4,64,4,
                ChangeAction.DISPENSER_BLOCK_CHANGE,"minecraft:air","minecraft:brittle_ice[age=0]"))).join();
        assertEquals(4,db.lookupPlayerAsync(PLAYER,null,1,20,0,30).join().totalRows());
        long upgradedAt = System.currentTimeMillis();
        var radius=db.rollbackTargetsAsync("world",1,1,6,now-5000,upgradedAt,20).join();
        assertTrue(radius.stream().anyMatch(t->t.x()==2 && SHELF.equals(t.blockData())
                && java.util.Arrays.equals(legacy,t.targetEntityData())));
        GuiLookupStore gui=new GuiLookupStore(upgraded.toFile(),5);
        var raw=gui.selectRowsAsync(WORLD,"world",1,1,6,now-5000,upgradedAt,50).join();
        var row=raw.stream().filter(r->r.x()==2).findFirst().orElseThrow();
        assertArrayEquals(legacy,gui.loadEventPayloadAsync(row.id()).join().beforeEntityData());
        assertFalse(LookupActivityGrouper.group(raw,15000,24).isEmpty());
        db.markUndoBatchAppliedAsync(job.id(),List.of(new RollbackStepResult(undo.sequence(),true,false))).join();
        assertEquals("UNDONE",db.completeRollbackJobAsync(job.id(),true).join().status());
        assertArrayEquals(originalBytes,Files.readAllBytes(originalDb),"original pre-upgrade copy must remain untouched");
    }

    private Database start(Path folder) throws Exception {
        JavaPlugin plugin=mock(JavaPlugin.class);
        Server server=mock(Server.class);
        World world=mock(World.class);
        World nether=mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getUID()).thenReturn(UUID.fromString(WORLD));
        when(nether.getName()).thenReturn("world_nether");
        when(nether.getUID()).thenReturn(UUID.fromString(NETHER));
        when(server.getWorld("world")).thenReturn(world);
        when(server.getWorld("world_nether")).thenReturn(nether);
        when(server.getWorlds()).thenReturn(List.of(world,nether));
        when(server.getCurrentTick()).thenReturn(100);
        YamlConfiguration config=new YamlConfiguration();
        config.set("database-write-queue-capacity",64);
        config.set("database-write-batch-size",16);
        config.set("database-query-timeout-seconds",5);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("Paper264HistoryCompatibilityTest"));
        Database database=new Database(plugin);
        database.init();
        return database;
    }
}
