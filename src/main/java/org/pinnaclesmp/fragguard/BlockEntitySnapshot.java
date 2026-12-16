package org.pinnaclesmp.fragguard;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.block.TileStateInventoryHolder;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.Nameable;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Banner;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Jukebox;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Lectern;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class BlockEntitySnapshot {
    static final int FORMAT_VERSION = 1;
    private static final int MAGIC = 0x46474245;
    private static final int MAX_ITEM_BYTES = 16 * 1024 * 1024;
    private static final int PAPER_ITEM_ARRAY_SERIALIZATION_VERSION = 1;
    private static final int MAX_COLLECTION_SIZE = 4_096;
    private static final int MAX_DESCRIBED_INVENTORY_SLOTS = 6;

    private BlockEntitySnapshot() {
    }

    static byte[] capture(Block block) {
        return block == null ? null : capture(block.getState());
    }

    static byte[] capture(BlockState state) {
        Kind kind = Kind.of(state);
        if (kind == null) {
            return null;
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(new GZIPOutputStream(bytes))) {
            output.writeInt(MAGIC);
            output.writeByte(FORMAT_VERSION);
            output.writeUTF(kind.name());
            writeComponent(output, state instanceof Nameable nameable ? nameable.customName() : null);

            switch (kind) {
                case SIGN -> writeSign(output, (Sign) state);
                case BANNER -> writeBanner(output, (Banner) state);
                case SKULL -> writeSkull(output, (Skull) state);
                case LECTERN -> {
                    Lectern lectern = (Lectern) state;
                    writeInventory(output, lectern);
                    output.writeInt(lectern.getPage());
                }
                case DECORATED_POT -> {
                    DecoratedPot pot = (DecoratedPot) state;
                    writeInventory(output, pot);
                    output.writeInt(DecoratedPot.Side.values().length);
                    for (DecoratedPot.Side side : DecoratedPot.Side.values()) {
                        output.writeUTF(side.name());
                        output.writeUTF(pot.getSherd(side).name());
                    }
                }
                case INVENTORY, PLAYLIST_CHEST -> writeInventory(output, (TileStateInventoryHolder) state);
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Could not serialize " + kind + " block-entity data", exception);
        }
        return bytes.toByteArray();
    }

    static SnapshotDescription describe(byte[] payload) {
        if (payload == null) {
            return new SnapshotDescription("None", List.of(), true);
        }

        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Invalid block-entity snapshot header");
            }
            int version = input.readUnsignedByte();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported block-entity snapshot format version " + version);
            }

            Kind kind = Kind.valueOf(input.readUTF());
            List<String> details = new ArrayList<>();
            Component customName = readComponent(input);
            if (customName != null) {
                details.add("Custom name: " + plain(customName));
            }

            switch (kind) {
                case SIGN -> describeSign(input, details);
                case BANNER -> describeBanner(input, details);
                case SKULL -> describeSkull(input, details);
                case LECTERN -> {
                    describeInventory(input, details);
                    details.add("Page index: " + input.readInt());
                }
                case DECORATED_POT -> {
                    describeInventory(input, details);
                    int count = readCollectionSize(input, "decorated-pot sides");
                    for (int index = 0; index < count; index++) {
                        String side = pretty(input.readUTF());
                        String material = pretty(input.readUTF());
                        details.add(side + " sherd: " + material);
                    }
                }
                case INVENTORY, PLAYLIST_CHEST -> describeInventory(input, details);
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected trailing block-entity snapshot data");
            }
            return new SnapshotDescription(kind.displayName(), details, true);
        } catch (IOException | RuntimeException exception) {
            return new SnapshotDescription("Stored block entity",
                    List.of("Stored snapshot could not be decoded."), false);
        }
    }

    static boolean equivalent(byte[] first, byte[] second) {
        if (Arrays.equals(first, second)) {
            return true;
        }
        if (first == null || second == null) {
            return false;
        }
        try {
            return Arrays.equals(canonicalize(first), canonicalize(second));
        } catch (IOException | RuntimeException exception) {
            // Historical state that cannot be proven equivalent must remain a conflict.
            return false;
        }
    }

    static boolean equivalentIgnoringPlaylistChestLink(byte[] first, byte[] second) {
        // Link metadata is safety evidence, not a change to chest contents.
        // Keep it in stored snapshots and in rollback conflict comparisons.
        if (first == null || second == null
                || isPlaylistChestSnapshot(first) == isPlaylistChestSnapshot(second)) {
            return false;
        }
        try {
            return Arrays.equals(canonicalize(first, true), canonicalize(second, true));
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private static byte[] canonicalize(byte[] payload) throws IOException {
        return canonicalize(payload, false);
    }

    private static byte[] canonicalize(byte[] payload, boolean ignorePlaylistChestLink) throws IOException {
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)));
             ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Invalid block-entity snapshot header");
            }
            int version = input.readUnsignedByte();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported block-entity snapshot format version " + version);
            }

            Kind kind = Kind.valueOf(input.readUTF());
            output.writeInt(MAGIC);
            output.writeByte(version);
            output.writeUTF(ignorePlaylistChestLink && kind == Kind.PLAYLIST_CHEST
                    ? Kind.INVENTORY.name() : kind.name());
            writeComponent(output, readComponent(input));

            switch (kind) {
                case SIGN -> canonicalizeSign(input, output);
                case BANNER -> canonicalizeBanner(input, output);
                case SKULL -> canonicalizeSkull(input, output);
                case LECTERN -> {
                    canonicalizeInventory(input, output);
                    output.writeInt(input.readInt());
                }
                case DECORATED_POT -> {
                    canonicalizeInventory(input, output);
                    int count = readCollectionSize(input, "decorated-pot sides");
                    writeCollectionSize(output, count, "decorated-pot sides");
                    for (int index = 0; index < count; index++) {
                        output.writeUTF(input.readUTF());
                        output.writeUTF(input.readUTF());
                    }
                }
                case INVENTORY, PLAYLIST_CHEST -> canonicalizeInventory(input, output);
            }

            if (input.read() != -1) {
                throw new IOException("Unexpected trailing block-entity snapshot data");
            }
            output.flush();
            return bytes.toByteArray();
        }
    }

    private static void canonicalizeSign(DataInputStream input, DataOutputStream output) throws IOException {
        output.writeBoolean(input.readBoolean());
        for (int side = 0; side < 2; side++) {
            output.writeUTF(input.readUTF());
            output.writeBoolean(input.readBoolean());
            int count = readCollectionSize(input, "sign lines");
            writeCollectionSize(output, count, "sign lines");
            for (int index = 0; index < count; index++) {
                writeComponent(output, readComponent(input));
            }
        }
    }

    private static void canonicalizeBanner(DataInputStream input, DataOutputStream output) throws IOException {
        int count = readCollectionSize(input, "banner patterns");
        writeCollectionSize(output, count, "banner patterns");
        for (int index = 0; index < count; index++) {
            output.writeUTF(input.readUTF());
            output.writeUTF(input.readUTF());
        }
    }

    private static void canonicalizeSkull(DataInputStream input, DataOutputStream output) throws IOException {
        boolean present = input.readBoolean();
        output.writeBoolean(present);
        if (!present) {
            return;
        }
        writeNullableString(output, readNullableString(input));
        writeNullableString(output, readNullableString(input));
        int count = readCollectionSize(input, "skull profile properties");
        writeCollectionSize(output, count, "skull profile properties");
        for (int index = 0; index < count; index++) {
            output.writeUTF(input.readUTF());
            output.writeUTF(input.readUTF());
            writeNullableString(output, readNullableString(input));
        }
    }

    private static void canonicalizeInventory(DataInputStream input, DataOutputStream output) throws IOException {
        int length = input.readInt();
        validateInventoryLength(length);
        byte[] storedItems = input.readNBytes(length);
        if (storedItems.length != length) {
            throw new IOException("Incomplete serialized inventory");
        }

        ItemStack[] contents = deserializeItemsSafely(storedItems);
        byte[] currentItems = ItemStack.serializeItemsAsBytes(contents);
        validateInventoryLength(currentItems.length);
        output.writeInt(currentItems.length);
        output.write(currentItems);
    }

    static boolean isPlaylistChestSnapshot(byte[] payload) {
        if (payload == null) return false;
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            return input.readInt() == MAGIC && input.readUnsignedByte() == FORMAT_VERSION
                    && Kind.PLAYLIST_CHEST.name().equals(input.readUTF());
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    // The existing Paper item-array envelope represents an empty single slot
    // with a zero-length item. Require a complete, well-formed snapshot, not
    // just has_record=false or a missing historical BLOB.
    static boolean isEmptyJukeboxSnapshot(byte[] payload) {
        if (payload == null) return false;
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            if (input.readInt() != MAGIC || input.readUnsignedByte() != FORMAT_VERSION
                    || !Kind.INVENTORY.name().equals(input.readUTF())) return false;
            readComponent(input);
            int length = input.readInt();
            if (length != 9) return false;
            return input.readUnsignedByte() == PAPER_ITEM_ARRAY_SERIALIZATION_VERSION
                    && input.readInt() == 1 && input.readInt() == 0 && input.read() == -1;
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    static void restore(Block block, byte[] payload) {
        restore(block, payload, false);
    }

    static boolean restoreIfCompatible(Block block, byte[] payload) {
        return restore(block, payload, true);
    }

    private static boolean restore(Block block, byte[] payload, boolean ignoreIncompatibleState) {
        if (payload == null) {
            return false;
        }

        BlockState state = block.getState();
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Invalid block-entity snapshot header");
            }
            int version = input.readUnsignedByte();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported block-entity snapshot format version " + version);
            }

            Kind kind = Kind.valueOf(input.readUTF());
            Kind liveKind = Kind.of(state);
            if (kind == Kind.PLAYLIST_CHEST || liveKind == Kind.PLAYLIST_CHEST) {
                throw new IOException("Playlist chest restoration requires an atomic inventory history");
            }
            if (liveKind != kind) {
                if (ignoreIncompatibleState) {
                    return false;
                }
                throw new IOException("Snapshot type " + kind + " does not match " + state.getType());
            }

            if (state instanceof Jukebox) {
                if (!isEmptyJukeboxSnapshot(payload) || !isEmptyJukeboxSnapshot(capture(state))) {
                    throw new IOException("Record-bearing jukebox restoration requires an atomic inventory history");
                }
                Block above = JukeboxRollbackSafety.verticalNeighbor(block, BlockFace.UP);
                if (above != null && JukeboxRollbackSafety.isChest(above.getType())) {
                    throw new IOException("Linked jukebox restoration requires an atomic inventory history");
                }
            }
            decodeIntoState(input, kind, state);

            if (!state.update(true, false)) {
                throw new IOException("The restored block-entity state was rejected");
            }
            return true;
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Could not restore block-entity data at " + block.getX() + ","
                    + block.getY() + "," + block.getZ(), exception);
        }
    }

    /**
     * Validate the target snapshot on a detached Paper block state before any
     * live block mutation. This invokes the real item data converter and
     * registry/profile readers without applying the state to the world.
     */
    static void validateForRestore(BlockData desired, byte[] payload) {
        String data = desired.getAsString();
        if (payload == null) {
            if (requiresSnapshot(data)) {
                throw new IllegalStateException("Missing historical block-entity snapshot for " + data);
            }
            return;
        }
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            if (input.readInt() != MAGIC || input.readUnsignedByte() != FORMAT_VERSION) {
                throw new IOException("Invalid or unsupported block-entity snapshot header");
            }
            Kind kind = Kind.valueOf(input.readUTF());
            BlockState detached = desired.createBlockState();
            if (detached == null || detached.isPlaced() || Kind.of(detached) != kind
                    || kind == Kind.PLAYLIST_CHEST) {
                throw new IOException("Snapshot type " + kind + " does not match a restorable " + data);
            }
            if (detached instanceof Jukebox && !isEmptyJukeboxSnapshot(payload)) {
                throw new IOException("Record-bearing jukebox restoration is unsupported");
            }
            decodeIntoState(input, kind, detached);
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot decode historical block-entity state for " + data, exception);
        }
    }

    static boolean requiresSnapshot(String block) {
        if (block == null) return false;
        int bracket = block.indexOf('[');
        String material = (bracket >= 0 ? block.substring(0, bracket) : block)
                .replace("minecraft:", "");
        return material.endsWith("_sign") || material.endsWith("_banner")
                || material.endsWith("_head") || material.endsWith("_skull")
                || material.equals("shulker_box") || material.endsWith("_shulker_box")
                || material.endsWith("_shelf") || material.endsWith("_copper_chest")
                || material.equals("copper_chest")
                || switch (material) {
                    case "chest", "trapped_chest", "barrel", "hopper", "furnace",
                         "blast_furnace", "smoker", "dropper", "dispenser",
                         "brewing_stand", "lectern", "decorated_pot",
                         "chiseled_bookshelf", "crafter", "jukebox" -> true;
                    default -> false;
                };
    }

    private static void decodeIntoState(DataInputStream input, Kind kind, BlockState state)
            throws IOException {
        Component customName = readComponent(input);
        if (state instanceof Nameable nameable) {
            nameable.customName(customName);
        }

        switch (kind) {
            case SIGN -> readSign(input, (Sign) state);
            case BANNER -> readBanner(input, (Banner) state);
            case SKULL -> readSkull(input, (Skull) state);
            case LECTERN -> {
                Lectern lectern = (Lectern) state;
                readInventory(input, lectern);
                lectern.setPage(input.readInt());
            }
            case DECORATED_POT -> {
                DecoratedPot pot = (DecoratedPot) state;
                readInventory(input, pot);
                int count = readCollectionSize(input, "decorated-pot sides");
                for (int index = 0; index < count; index++) {
                    pot.setSherd(DecoratedPot.Side.valueOf(input.readUTF()), Material.valueOf(input.readUTF()));
                }
            }
            case INVENTORY -> readInventory(input, (TileStateInventoryHolder) state);
            case PLAYLIST_CHEST -> throw new IOException("Playlist chest restoration is unsupported");
        }

        if (input.read() != -1) {
            throw new IOException("Unexpected trailing block-entity snapshot data");
        }
    }

    private static void writeSign(DataOutputStream output, Sign sign) throws IOException {
        output.writeBoolean(sign.isWaxed());
        for (Side side : new Side[]{Side.FRONT, Side.BACK}) {
            SignSide face = sign.getSide(side);
            output.writeUTF(face.getColor().name());
            output.writeBoolean(face.isGlowingText());
            List<Component> lines = face.lines();
            writeCollectionSize(output, lines.size(), "sign lines");
            for (Component line : lines) {
                writeComponent(output, line);
            }
        }
    }

    private static void describeSign(DataInputStream input, List<String> details) throws IOException {
        details.add("Waxed: " + yesNo(input.readBoolean()));
        for (Side side : new Side[]{Side.FRONT, Side.BACK}) {
            String color = pretty(input.readUTF());
            boolean glowing = input.readBoolean();
            int count = readCollectionSize(input, "sign lines");
            List<String> lines = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                Component line = readComponent(input);
                lines.add(line == null ? "" : plain(line));
            }
            String text = String.join(" | ", lines).trim();
            details.add(pretty(side.name()) + ": " + (text.isBlank() ? "(blank)" : text));
            details.add(pretty(side.name()) + " style: " + color + (glowing ? ", glowing" : ""));
        }
    }

    private static void readSign(DataInputStream input, Sign sign) throws IOException {
        sign.setWaxed(input.readBoolean());
        for (Side side : new Side[]{Side.FRONT, Side.BACK}) {
            SignSide face = sign.getSide(side);
            face.setColor(DyeColor.valueOf(input.readUTF()));
            face.setGlowingText(input.readBoolean());
            int count = readCollectionSize(input, "sign lines");
            if (count > face.lines().size()) {
                throw new IOException("Snapshot contains more sign lines than this block supports");
            }
            for (int index = 0; index < count; index++) {
                face.line(index, Objects.requireNonNullElse(readComponent(input), Component.empty()));
            }
        }
    }

    private static void writeBanner(DataOutputStream output, Banner banner) throws IOException {
        List<Pattern> patterns = banner.getPatterns();
        writeCollectionSize(output, patterns.size(), "banner patterns");
        if (patterns.isEmpty()) {
            return;
        }

        Registry<PatternType> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN);
        for (Pattern pattern : patterns) {
            output.writeUTF(pattern.getColor().name());
            output.writeUTF(registry.getKeyOrThrow(pattern.getPattern()).toString());
        }
    }

    private static void describeBanner(DataInputStream input, List<String> details) throws IOException {
        int count = readCollectionSize(input, "banner patterns");
        details.add("Patterns: " + count);
        for (int index = 0; index < count; index++) {
            String color = pretty(input.readUTF());
            String pattern = pretty(input.readUTF().replace("minecraft:", ""));
            if (index < 6) {
                details.add("Pattern " + (index + 1) + ": " + color + " " + pattern);
            }
        }
        if (count > 6) {
            details.add("... and " + (count - 6) + " more pattern(s)");
        }
    }

    private static void readBanner(DataInputStream input, Banner banner) throws IOException {
        int count = readCollectionSize(input, "banner patterns");
        List<Pattern> patterns = new ArrayList<>(count);
        if (count == 0) {
            banner.setPatterns(patterns);
            return;
        }

        Registry<PatternType> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN);
        for (int index = 0; index < count; index++) {
            DyeColor color = DyeColor.valueOf(input.readUTF());
            NamespacedKey key = NamespacedKey.fromString(input.readUTF());
            if (key == null) {
                throw new IOException("Invalid banner pattern registry key");
            }
            patterns.add(new Pattern(color, registry.getOrThrow(key)));
        }
        banner.setPatterns(patterns);
    }

    private static void writeSkull(DataOutputStream output, Skull skull) throws IOException {
        ResolvableProfile profile = skull.getProfile();
        output.writeBoolean(profile != null);
        if (profile == null) {
            return;
        }
        writeNullableString(output, profile.uuid() == null ? null : profile.uuid().toString());
        writeNullableString(output, profile.name());
        Collection<ProfileProperty> profileProperties = profile.properties();
        validateCollectionSize(profileProperties.size(), "skull profile properties");
        List<ProfileProperty> properties = profileProperties.stream()
                .sorted(Comparator.comparing(ProfileProperty::getName)
                        .thenComparing(ProfileProperty::getValue)
                        .thenComparing(property -> Objects.toString(property.getSignature(), "")))
                .toList();
        writeCollectionSize(output, properties.size(), "skull profile properties");
        for (ProfileProperty property : properties) {
            output.writeUTF(property.getName());
            output.writeUTF(property.getValue());
            writeNullableString(output, property.getSignature());
        }
    }

    private static void describeSkull(DataInputStream input, List<String> details) throws IOException {
        if (!input.readBoolean()) {
            details.add("Profile: none");
            return;
        }
        String uuid = readNullableString(input);
        String name = readNullableString(input);
        details.add("Profile name: " + Objects.requireNonNullElse(name, "unknown"));
        details.add("Profile UUID: " + Objects.requireNonNullElse(uuid, "unknown"));
        int count = readCollectionSize(input, "skull profile properties");
        for (int index = 0; index < count; index++) {
            input.readUTF();
            input.readUTF();
            readNullableString(input);
        }
        details.add("Profile properties: " + count);
    }

    private static void readSkull(DataInputStream input, Skull skull) throws IOException {
        if (!input.readBoolean()) {
            skull.setProfile(null);
            return;
        }
        String uuid = readNullableString(input);
        String name = readNullableString(input);
        ResolvableProfile.Builder builder = ResolvableProfile.resolvableProfile()
                .uuid(uuid == null ? null : UUID.fromString(uuid))
                .name(name);
        int count = readCollectionSize(input, "skull profile properties");
        for (int index = 0; index < count; index++) {
            builder.addProperty(new ProfileProperty(input.readUTF(), input.readUTF(), readNullableString(input)));
        }
        skull.setProfile(builder.build());
    }

    private static void writeInventory(DataOutputStream output, TileStateInventoryHolder holder) throws IOException {
        byte[] items = ItemStack.serializeItemsAsBytes(holder.getSnapshotInventory().getContents());
        validateInventoryLength(items.length);
        output.writeInt(items.length);
        output.write(items);
    }

    private static void describeInventory(DataInputStream input, List<String> details) throws IOException {
        int length = input.readInt();
        validateInventoryLength(length);
        byte[] items = input.readNBytes(length);
        if (items.length != length) {
            throw new IOException("Incomplete serialized inventory");
        }
        ItemStack[] contents = deserializeItemsSafely(items);
        int nonEmpty = 0;
        for (ItemStack item : contents) {
            if (item != null && item.getType() != null && !item.getType().isAir()) {
                nonEmpty++;
            }
        }
        details.add("Items: " + nonEmpty + " non-empty slot(s)");
        int described = 0;
        for (int slot = 0; slot < contents.length && described < MAX_DESCRIBED_INVENTORY_SLOTS; slot++) {
            ItemStack item = contents[slot];
            if (item == null || item.getType() == null || item.getType().isAir()) {
                continue;
            }
            details.add("Slot " + (slot + 1) + ": " + item.getAmount() + "x " + pretty(item.getType().name()));
            described++;
        }
        if (nonEmpty > described) {
            details.add("... and " + (nonEmpty - described) + " more occupied slot(s)");
        }
    }

    private static void readInventory(DataInputStream input, TileStateInventoryHolder holder) throws IOException {
        int length = input.readInt();
        validateInventoryLength(length);
        byte[] items = input.readNBytes(length);
        if (items.length != length) {
            throw new IOException("Incomplete serialized inventory");
        }
        ItemStack[] contents = deserializeItemsSafely(items);
        var inventory = holder.getSnapshotInventory();
        // Reject changed slot layouts instead of silently clearing or truncating
        // a container when applying history from an older Minecraft version.
        if (contents == null || (inventory.getSize() > 0 && contents.length != inventory.getSize())) {
            throw new IOException("Historical inventory slot count does not match the target block");
        }
        inventory.setContents(contents);
    }

    private static void validateInventoryLength(int length) throws IOException {
        if (length < 0 || length > MAX_ITEM_BYTES) {
            throw new IOException("Invalid serialized inventory length: " + length);
        }
    }

    private static ItemStack[] deserializeItemsSafely(byte[] items) throws IOException {
        validateSerializedItemArray(items);
        return ItemStack.deserializeItemsFromBytes(items);
    }

    private static void validateSerializedItemArray(byte[] items) throws IOException {
        validateInventoryLength(items.length);
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(items))) {
            int version = input.readUnsignedByte();
            if (version != PAPER_ITEM_ARRAY_SERIALIZATION_VERSION) {
                throw new IOException("Unsupported serialized inventory version: " + version);
            }

            int count = readCollectionSize(input, "serialized inventory slots");
            for (int slot = 0; slot < count; slot++) {
                int itemLength = input.readInt();
                if (itemLength < 0 || itemLength > MAX_ITEM_BYTES || itemLength > input.available()) {
                    throw new IOException("Invalid serialized item length at slot " + slot + ": " + itemLength);
                }
                input.skipNBytes(itemLength);
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected trailing serialized inventory data");
            }
        }
    }

    private static void writeComponent(DataOutputStream output, Component component) throws IOException {
        writeNullableString(output, component == null ? null : GsonComponentSerializer.gson().serialize(component));
    }

    private static Component readComponent(DataInputStream input) throws IOException {
        String value = readNullableString(input);
        return value == null ? null : GsonComponentSerializer.gson().deserialize(value);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String yesNo(boolean value) {
        return value ? "Yes" : "No";
    }

    private static String pretty(String value) {
        if (value == null || value.isBlank()) {
            return "Unknown";
        }
        String cleaned = value.replace("minecraft:", "").toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder();
        for (String word : cleaned.split("_")) {
            if (word.isBlank()) {
                continue;
            }
            if (result.length() > 0) {
                result.append(' ');
            }
            result.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                result.append(word.substring(1));
            }
        }
        return result.length() == 0 ? "Unknown" : result.toString();
    }

    private static void writeNullableString(DataOutputStream output, String value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            output.writeUTF(value);
        }
    }

    private static String readNullableString(DataInputStream input) throws IOException {
        return input.readBoolean() ? input.readUTF() : null;
    }

    private static void writeCollectionSize(DataOutputStream output, int count,
                                            String description) throws IOException {
        validateCollectionSize(count, description);
        output.writeInt(count);
    }

    private static int readCollectionSize(DataInputStream input, String description) throws IOException {
        int count = input.readInt();
        validateCollectionSize(count, description);
        return count;
    }

    private static void validateCollectionSize(int count, String description) throws IOException {
        if (count < 0 || count > MAX_COLLECTION_SIZE) {
            throw new IOException("Invalid " + description + " count: " + count);
        }
    }

    record SnapshotDescription(String type, List<String> details, boolean readable) {
        SnapshotDescription {
            details = List.copyOf(details);
        }
    }

    private enum Kind {
        SIGN("Sign"),
        BANNER("Banner"),
        SKULL("Player head"),
        LECTERN("Lectern"),
        DECORATED_POT("Decorated pot"),
        INVENTORY("Container"),
        PLAYLIST_CHEST("Playlist chest (protected)");

        private final String displayName;

        Kind(String displayName) {
            this.displayName = displayName;
        }

        private String displayName() {
            return displayName;
        }

        private static Kind of(BlockState state) {
            if (state instanceof Sign) {
                return SIGN;
            }
            if (state instanceof Banner) {
                return BANNER;
            }
            if (state instanceof Skull) {
                return SKULL;
            }
            if (state instanceof Lectern) {
                return LECTERN;
            }
            if (state instanceof DecoratedPot) {
                return DECORATED_POT;
            }
            if (state instanceof TileStateInventoryHolder) {
                // A chest snapshot captured above a jukebox is evidence of a
                // potentially shared disc inventory, not a reversible transfer.
                if (state.isPlaced() && JukeboxRollbackSafety.isChest(state.getType())) {
                    Block below = JukeboxRollbackSafety.verticalNeighbor(state.getBlock(), BlockFace.DOWN);
                    if (below != null && below.getType() == Material.JUKEBOX) {
                        return PLAYLIST_CHEST;
                    }
                }
                return INVENTORY;
            }
            return null;
        }
    }
}
