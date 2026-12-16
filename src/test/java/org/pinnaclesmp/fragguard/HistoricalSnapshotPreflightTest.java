package org.pinnaclesmp.fragguard;

import io.papermc.paper.block.TileStateInventoryHolder;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HistoricalSnapshotPreflightTest {
    private static final byte[] EMPTY_SLOT = {1,0,0,0,1,0,0,0,0};
    private static final byte[] OLD_ITEM = {1,0,0,0,1,0,0,0,2,4,8};

    @Test
    void validatesConvertedInventoryOnDetachedStateWithoutUpdatingWorld() throws Exception {
        BlockData desired = mock(BlockData.class);
        when(desired.getAsString()).thenReturn("minecraft:chest");
        TileStateInventoryHolder detached = mock(TileStateInventoryHolder.class);
        when(desired.createBlockState()).thenReturn(detached);
        Inventory inventory = mock(Inventory.class);
        when(detached.getSnapshotInventory()).thenReturn(inventory);
        when(inventory.getSize()).thenReturn(1);
        ItemStack converted = mock(ItemStack.class);
        ItemStack[] items = {converted};
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.deserializeItemsFromBytes(OLD_ITEM)).thenReturn(items);
            BlockEntitySnapshot.validateForRestore(desired, inventorySnapshot(OLD_ITEM, false));
            verify(inventory).setContents(items);
            stacks.verify(() -> ItemStack.deserializeItemsFromBytes(OLD_ITEM));
        }
        verify(detached, never()).update(anyBoolean(), anyBoolean());
        verify(detached, never()).getBlock();
    }

    @Test
    void rejectsConverterFailureAndSlotLayoutMismatchBeforeAnyLiveMutation() throws Exception {
        BlockData desired = mock(BlockData.class);
        when(desired.getAsString()).thenReturn("minecraft:chest");
        TileStateInventoryHolder detached = mock(TileStateInventoryHolder.class);
        when(desired.createBlockState()).thenReturn(detached);
        Inventory inventory = mock(Inventory.class);
        when(detached.getSnapshotInventory()).thenReturn(inventory);
        when(inventory.getSize()).thenReturn(27);
        byte[] payload = inventorySnapshot(OLD_ITEM, false);
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.deserializeItemsFromBytes(OLD_ITEM))
                    .thenThrow(new IllegalArgumentException("unsupported historical DataVersion"));
            assertThrows(IllegalStateException.class,
                    () -> BlockEntitySnapshot.validateForRestore(desired, payload));
            stacks.when(() -> ItemStack.deserializeItemsFromBytes(OLD_ITEM))
                    .thenReturn(new ItemStack[]{mock(ItemStack.class)});
            assertThrows(IllegalStateException.class,
                    () -> BlockEntitySnapshot.validateForRestore(desired, payload));
        }
        verify(inventory, never()).setContents(any(ItemStack[].class));
        verify(detached, never()).update(anyBoolean(), anyBoolean());
    }

    @ParameterizedTest
    @ValueSource(strings={"minecraft:chest","minecraft:oak_shelf","minecraft:jukebox",
            "minecraft:waxed_oxidized_copper_chest","minecraft:player_wall_head",
            "minecraft:oak_wall_sign","minecraft:lectern","minecraft:decorated_pot"})
    void missingHistoricalSnapshotCannotBeTreatedAsEmpty(String data) {
        BlockData desired = mock(BlockData.class);
        when(desired.getAsString()).thenReturn(data);
        assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.validateForRestore(desired, null));
        verify(desired, never()).createBlockState();
    }

    @Test
    void plainBlockNeedsNoSnapshotButCannotAcceptContainerPayload() throws Exception {
        BlockData desired = mock(BlockData.class);
        when(desired.getAsString()).thenReturn("minecraft:stone");
        BlockState detached = mock(BlockState.class);
        when(desired.createBlockState()).thenReturn(detached);
        assertDoesNotThrow(() -> BlockEntitySnapshot.validateForRestore(desired, null));
        byte[] payload = inventorySnapshot(EMPTY_SLOT, false);
        assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.validateForRestore(desired, payload));
        verify(detached, never()).update(anyBoolean(), anyBoolean());
    }

    @Test
    void trailingOrCorruptHistoryCannotBeDescribedOrApplied() throws Exception {
        byte[] trailing = inventorySnapshot(EMPTY_SLOT, true);
        BlockData desired = mock(BlockData.class);
        when(desired.getAsString()).thenReturn("minecraft:chest");
        TileStateInventoryHolder detached = mock(TileStateInventoryHolder.class);
        when(desired.createBlockState()).thenReturn(detached);
        Inventory inventory = mock(Inventory.class);
        when(detached.getSnapshotInventory()).thenReturn(inventory);
        when(inventory.getSize()).thenReturn(1);
        try (MockedStatic<ItemStack> stacks = mockStatic(ItemStack.class)) {
            stacks.when(() -> ItemStack.deserializeItemsFromBytes(EMPTY_SLOT)).thenReturn(new ItemStack[]{null});
            assertFalse(BlockEntitySnapshot.describe(trailing).readable());
            assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.validateForRestore(desired, trailing));
            assertThrows(IllegalStateException.class,
                    () -> BlockEntitySnapshot.validateForRestore(desired, new byte[]{1,2,3}));
            Block block = mock(Block.class);
            when(block.getState()).thenReturn(detached);
            assertThrows(IllegalStateException.class, () -> BlockEntitySnapshot.restore(block, trailing));
        }
        verify(detached, never()).update(anyBoolean(), anyBoolean());
    }

    @Test
    void onlyKnownEmptyJukeboxDefaultIsCompatibleWithLegacyHistory() throws Exception {
        byte[] empty = inventorySnapshot(EMPTY_SLOT, false);
        String old = "minecraft:jukebox[has_record=false]";
        assertTrue(FragGuardCommand.matchesHistoricalState(
                "minecraft:jukebox[has_record=false,playlist_mode=false]", empty, old, empty));
        assertFalse(FragGuardCommand.matchesHistoricalState(
                "minecraft:jukebox[has_record=false,playlist_mode=true]", empty, old, empty));
        assertFalse(FragGuardCommand.matchesHistoricalState(
                "minecraft:jukebox[has_record=false,playlist_mode=false]", empty, old, null));
        assertFalse(FragGuardCommand.matchesHistoricalState(
                "minecraft:stone", null, "minecraft:unknown_removed_block", null));
    }

    static byte[] inventorySnapshot(byte[] items, boolean trailing) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(new GZIPOutputStream(bytes))) {
            output.writeInt(0x46474245);
            output.writeByte(1);
            output.writeUTF("INVENTORY");
            output.writeBoolean(false);
            output.writeInt(items.length);
            output.write(items);
            if (trailing) output.writeByte(7);
        }
        return bytes.toByteArray();
    }
}
