package org.pinnaclesmp.fragguard;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Jukebox;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.JukeboxInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JukeboxRollbackSafetyTest {
    private static final String AIR = "minecraft:air";
    private static final String EMPTY = "minecraft:jukebox[has_record=false,playlist_mode=false]";
    private static final String OCCUPIED = "minecraft:jukebox[has_record=true,playlist_mode=false]";
    private static final String PLAYLIST = "minecraft:jukebox[has_record=false,playlist_mode=true]";
    private static final byte[] EMPTY_ARRAY = {1,0,0,0,1,0,0,0,0};
    private static final byte[] OCCUPIED_ARRAY = {1,0,0,0,1,0,0,0,1,42};

    @Test
    void emptyStandaloneJukeboxCanBePlacedOrRemovedButUnknownAndOccupiedCannot() {
        byte[] empty = snapshot(false);
        byte[] occupied = snapshot(true);
        assertTrue(BlockEntitySnapshot.isEmptyJukeboxSnapshot(empty));
        assertFalse(BlockEntitySnapshot.isEmptyJukeboxSnapshot(occupied));
        assertFalse(BlockEntitySnapshot.isEmptyJukeboxSnapshot(null));
        assertFalse(BlockEntitySnapshot.isEmptyJukeboxSnapshot(new byte[]{1,2,3}));
        assertFalse(JukeboxRollbackSafety.protectedState(EMPTY, empty));
        assertFalse(JukeboxRollbackSafety.protectedState("minecraft:jukebox[has_record=false]", empty));
        assertTrue(JukeboxRollbackSafety.protectedState(EMPTY, null));
        assertTrue(JukeboxRollbackSafety.protectedState(EMPTY, occupied));
        assertTrue(JukeboxRollbackSafety.protectedState(OCCUPIED, occupied));
        assertTrue(JukeboxRollbackSafety.protectedState(PLAYLIST, empty));

        Block block = mock(Block.class);
        Block above = mock(Block.class);
        when(above.getType()).thenReturn(Material.AIR);
        when(block.getRelative(BlockFace.UP)).thenReturn(above);
        RollbackJobChange job = new RollbackJobChange(0, "world", 0,64,0,
                AIR, EMPTY, AIR, false,false,false,false,
                null,empty,null,null,null,null,false);
        assertTrue(JukeboxRollbackSafety.allows(block, job, AIR,null,EMPTY,empty));
        assertTrue(JukeboxRollbackSafety.allows(block, job, EMPTY,empty,AIR,null));
        assertFalse(JukeboxRollbackSafety.allows(block, job, OCCUPIED,occupied,AIR,null));
        when(above.getType()).thenReturn(Material.CHEST);
        assertFalse(JukeboxRollbackSafety.allows(block, job, AIR,null,EMPTY,empty));
        assertFalse(JukeboxRollbackSafety.allows(block, job, EMPTY,empty,AIR,null));
    }

    @ParameterizedTest
    @EnumSource(value=Material.class, names={"CHEST","TRAPPED_CHEST","COPPER_CHEST",
            "EXPOSED_COPPER_CHEST","WEATHERED_COPPER_CHEST","OXIDIZED_COPPER_CHEST",
            "WAXED_COPPER_CHEST","WAXED_EXPOSED_COPPER_CHEST","WAXED_WEATHERED_COPPER_CHEST","WAXED_OXIDIZED_COPPER_CHEST"})
    void linkedChestSnapshotIsProtectedEvenAfterItsJukeboxIsRemoved(Material material) {
        Chest chest = mock(Chest.class);
        Block block = mock(Block.class);
        Block below = mock(Block.class);
        when(chest.getType()).thenReturn(material);
        when(chest.isPlaced()).thenReturn(true);
        when(chest.getBlock()).thenReturn(block);
        when(block.getState()).thenReturn(chest);
        when(block.getRelative(BlockFace.DOWN)).thenReturn(below);
        when(below.getType()).thenReturn(Material.JUKEBOX);
        Inventory inventory = mock(Inventory.class);
        when(chest.getSnapshotInventory()).thenReturn(inventory);
        ItemStack[] contents = {null};
        when(inventory.getContents()).thenReturn(contents);
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.serializeItemsAsBytes(contents)).thenReturn(EMPTY_ARRAY);
            stacks.when(() -> ItemStack.deserializeItemsFromBytes(EMPTY_ARRAY)).thenReturn(contents);
            byte[] linked = BlockEntitySnapshot.capture(chest);
            assertTrue(BlockEntitySnapshot.isPlaylistChestSnapshot(linked));
            assertTrue(BlockEntitySnapshot.describe(linked).readable());
            String data = "minecraft:" + material.name().toLowerCase(java.util.Locale.ROOT);
            when(below.getType()).thenReturn(Material.AIR);
            byte[] unrelated = BlockEntitySnapshot.capture(chest);
            assertFalse(BlockEntitySnapshot.isPlaylistChestSnapshot(unrelated));
            assertFalse(BlockEntitySnapshot.equivalent(linked, unrelated));
            assertTrue(BlockEntitySnapshot.equivalentIgnoringPlaylistChestLink(linked, unrelated));
            assertTrue(JukeboxRollbackSafety.protectedState(data, linked));
            assertFalse(JukeboxRollbackSafety.protectedState(data, unrelated));
            RollbackJobChange job = new RollbackJobChange(0, "world",0,64,0,
                    AIR,data,AIR,false,false,false,false,null,linked,null,null,null,null,false);
            assertFalse(JukeboxRollbackSafety.allows(block,job,AIR,null,data,linked));
            assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.restore(block,linked));
            verify(inventory,never()).setContents(any(ItemStack[].class));
            verify(chest,never()).update(anyBoolean(),anyBoolean());

            // A chest with no recorded link still cannot be changed when a
            // jukebox is currently below it, even if its historical payload is ordinary.
            when(below.getType()).thenReturn(Material.JUKEBOX);
            RollbackJobChange ordinary = new RollbackJobChange(0,"world",0,64,0,
                    AIR,data,AIR,false,false,false,false,null,unrelated,null,null,null,null,false);
            assertFalse(JukeboxRollbackSafety.allows(block,ordinary,AIR,null,data,unrelated));
        }
    }

    @Test
    void directSnapshotRestorationCannotInsertAnUntrackedDisc() {
        byte[] occupied = snapshot(true);
        Jukebox state = mock(Jukebox.class);
        JukeboxInventory inventory = mock(JukeboxInventory.class);
        Block block = mock(Block.class);
        when(block.getState()).thenReturn(state);
        when(state.getSnapshotInventory()).thenReturn(inventory);
        assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.restore(block, occupied));
        verify(inventory,never()).setContents(any(ItemStack[].class));
        verify(state,never()).update(anyBoolean(),anyBoolean());
    }

    @Test
    void directEmptySnapshotRestoreDoesNotClearAnOccupiedJukebox() {
        byte[] empty = snapshot(false);
        Jukebox state = mock(Jukebox.class);
        JukeboxInventory inventory = mock(JukeboxInventory.class);
        Block block = mock(Block.class);
        when(block.getState()).thenReturn(state);
        when(state.getSnapshotInventory()).thenReturn(inventory);
        ItemStack[] contents = {mock(ItemStack.class)};
        when(inventory.getContents()).thenReturn(contents);
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.serializeItemsAsBytes(contents)).thenReturn(OCCUPIED_ARRAY);
            assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.restore(block, empty));
        }
        verify(inventory,never()).setContents(any(ItemStack[].class));
        verify(state,never()).update(anyBoolean(),anyBoolean());
    }

    @Test
    void validEmptyStandaloneSnapshotRestoresWithoutInventingADisc() {
        byte[] empty = snapshot(false);
        Jukebox state = mock(Jukebox.class);
        JukeboxInventory inventory = mock(JukeboxInventory.class);
        Block block = mock(Block.class);
        when(block.getState()).thenReturn(state);
        when(state.getSnapshotInventory()).thenReturn(inventory);
        when(state.update(true, false)).thenReturn(true);
        ItemStack[] contents = {null};
        when(inventory.getContents()).thenReturn(contents);
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.serializeItemsAsBytes(contents)).thenReturn(EMPTY_ARRAY);
            stacks.when(() -> ItemStack.deserializeItemsFromBytes(EMPTY_ARRAY)).thenReturn(contents);
            BlockEntitySnapshot.restore(block, empty);
        }
        verify(inventory).setContents(contents);
        verify(state).update(true,false);
    }

    private byte[] snapshot(boolean occupied) {
        Jukebox jukebox = mock(Jukebox.class);
        JukeboxInventory inventory = mock(JukeboxInventory.class);
        ItemStack item = occupied ? mock(ItemStack.class) : null;
        if (item != null) when(item.getType()).thenReturn(Material.MUSIC_DISC_FLURRY);
        ItemStack[] contents = {item};
        when(jukebox.getSnapshotInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(contents);
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.serializeItemsAsBytes(contents))
                    .thenReturn(occupied ? OCCUPIED_ARRAY : EMPTY_ARRAY);
            return BlockEntitySnapshot.capture(jukebox);
        }
    }
}
