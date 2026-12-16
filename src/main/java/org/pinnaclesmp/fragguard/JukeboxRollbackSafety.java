package org.pinnaclesmp.fragguard;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Playlist swaps cross inventory boundaries without a paired public event.
 * Fail closed on record-bearing, unknown or playlist jukebox states and on
 * linked chest snapshots. Force must not bypass this protection.
 */
final class JukeboxRollbackSafety {
    private JukeboxRollbackSafety() {}

    static boolean isJukebox(String data) {
        return "minecraft:jukebox".equals(material(data));
    }

    static boolean isPlaylist(String data) {
        return isJukebox(data) && property(data, "playlist_mode", "true");
    }

    static boolean isChest(Material type) {
        if (type == null) return false;
        String name = type.name();
        return name.equals("CHEST") || name.equals("TRAPPED_CHEST")
                || name.equals("COPPER_CHEST") || name.endsWith("_COPPER_CHEST");
    }

    private static boolean isChest(String data) {
        String name = material(data);
        return name.equals("minecraft:chest") || name.equals("minecraft:trapped_chest")
                || name.equals("minecraft:copper_chest") || name.endsWith("_copper_chest");
    }

    private static String material(String data) {
        if (data == null) return "";
        int i = data.indexOf('[');
        return i < 0 ? data : data.substring(0, i);
    }

    private static boolean property(String data, String key, String value) {
        int start = data.indexOf('[');
        return start >= 0 && data.endsWith("]")
                && Arrays.asList(data.substring(start + 1, data.length() - 1).split(","))
                    .contains(key + "=" + value);
    }

    static String withoutPlaylistMode(String data) {
        int start = data.indexOf('[');
        if (start < 0 || !data.endsWith("]")) return data;
        return data.substring(0, start) + "[" + Arrays.stream(
                data.substring(start + 1, data.length() - 1).split(","))
                .filter(property -> !property.startsWith("playlist_mode="))
                .collect(Collectors.joining(",")) + "]";
    }

    static boolean protectedState(String data, byte[] payload) {
        if (isJukebox(data)) {
            return isPlaylist(data) || !property(data, "has_record", "false")
                    || !BlockEntitySnapshot.isEmptyJukeboxSnapshot(payload);
        }
        return isChest(data) && BlockEntitySnapshot.isPlaylistChestSnapshot(payload);
    }

    static Block verticalNeighbor(Block block, BlockFace face) {
        World world = block.getWorld();
        int y = block.getY() + face.getModY();
        if (world != null && world.getMaxHeight() > world.getMinHeight()
                && (y < world.getMinHeight() || y >= world.getMaxHeight())) {
            return null;
        }
        // Vertical neighbors never cross a chunk boundary.
        return block.getRelative(face);
    }

    static boolean allows(Block block, RollbackJobChange change,
                          String actual, byte[] actualSnapshot,
                          String desired, byte[] desiredSnapshot) {
        if (protectedState(actual, actualSnapshot) || protectedState(desired, desiredSnapshot)
                || protectedState(change.beforeData(), change.beforeEntityData())
                || protectedState(change.targetData(), change.targetEntityData())
                || protectedState(change.expectedData(), change.expectedEntityData())
                || protectedState(change.appliedData(), change.appliedEntityData())) {
            return false;
        }
        // Recheck on the main thread immediately before mutation, including
        // retries and undo. Adjacent chest could have been placed since preview.
        if (isJukebox(actual) || isJukebox(desired)) {
            Block above = verticalNeighbor(block, BlockFace.UP);
            if (above != null && isChest(above.getType())) return false;
        }
        if (isChest(actual) || isChest(desired)) {
            Block below = verticalNeighbor(block, BlockFace.DOWN);
            if (below != null && below.getType() == Material.JUKEBOX) return false;
        }
        return true;
    }
}
