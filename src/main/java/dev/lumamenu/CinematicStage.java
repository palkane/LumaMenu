package dev.lumamenu;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.math.Position;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The world as a cinematic shot's viewer sees it ({@link DisplayRenderer.Stage}). {@code clear-view}: every block in a box
 * round the viewer's feet, above the one they stand on and the shot's reach out each way and up, is air (or, with {@code light}, a light block)
 * for the viewer alone, so the camera sees no wall from any framing and no hole left by another; the client relights
 * the space itself. Block updates the server sends for those positions meanwhile stay staged, and the real blocks come
 * back when the camera is home. {@code set}: a structure file ({@code sets/<name>.nbt}) built in that space for the
 * viewer alone, its bottom layer on the block they stand on (or in: a slab, a carpet; the stand-in is raised onto it)
 * and its middle column at their feet, turned whole quarter
 * turns so its north side lies the way they faced; its air is the space's air or light.
 * {@code hide-entities}: every other entity (players, mobs, armor stands, item frames, displays and the furniture built
 * on them) but the viewer's vehicles and riders is untracked for the viewer, so nothing of the world stands in the
 * cleared space or the set; new ones are not tracked until the camera is home.
 */
final class CinematicStage implements DisplayRenderer.Stage, Listener {

    private final Plugin plugin;
    private final Path sets;
    private final Map<UUID, State> states = new ConcurrentHashMap<>();
    private final Map<String, Built> built = new ConcurrentHashMap<>();

    private static final class State {
        World world;
        /** Staged positions ({@link #key}) and the block id each shows; read by the packet guard on network threads. */
        final Map<Long, Integer> cleared = new ConcurrentHashMap<>();
        final List<Entity> hidden = new ArrayList<>();
        /** Entity ids the viewer keeps seeing (its vehicles and riders); read by the async tracker. */
        volatile Set<Integer> kept = Set.of();
        volatile boolean hiding;
    }

    CinematicStage(Plugin plugin, Path sets) {
        this.plugin = plugin;
        this.sets = sets;
    }

    /** A structure file's blocks, by offset from its middle column on its bottom layer; reread when the file changes. */
    record Built(long modified, List<Piece> pieces) {}
    record Piece(int x, int y, int z, BlockData data) {}

    @Override public void frame(Player player, DisplayRenderer.Scene scene) {
        State state = states.computeIfAbsent(player.getUniqueId(), id -> new State());
        if (state.world != null && state.world != scene.world()) release(player, state);
        state.world = scene.world();
        if (!player.isOnline() || player.getWorld() != scene.world()) return;
        if (scene.clearView()) {
            Map<Long, BlockData> wanted = new HashMap<>();
            BlockData space = staged(scene.light());
            for (long key : blocks(scene)) wanted.put(key, space);
            if (scene.set() != null) build(wanted, set(scene.set()), scene, space);
            clear(player, state, wanted);
        }
        if (scene.hideEntities() && !state.hiding) hide(player, state);
    }

    @Override public void end(Player player) {
        State state = states.remove(player.getUniqueId());
        if (state != null) release(player, state);
    }

    private void release(Player player, State state) {
        state.hiding = false;
        if (!player.isOnline()) return;
        for (Entity entity : state.hidden) player.showEntity(plugin, entity);
        state.hidden.clear();
        restore(player, state, Set.copyOf(state.cleared.keySet()));
    }

    /** Stages {@code wanted} and gives back what was staged before but is not wanted any more. */
    private static void clear(Player player, State state, Map<Long, BlockData> wanted) {
        Set<Long> back = new HashSet<>(state.cleared.keySet());
        back.removeAll(wanted.keySet());
        Map<Position, BlockData> staged = new HashMap<>();
        Map<BlockData, Integer> ids = new HashMap<>();
        wanted.forEach((key, data) -> {
            int id = ids.computeIfAbsent(data, d -> SpigotConversionUtil.fromBukkitBlockData(d).getGlobalId());
            Integer was = state.cleared.put(key, id);
            if (was == null || was != id) staged.put(position(key), data);
        });
        if (!staged.isEmpty()) player.sendMultiBlockChange(staged);
        restore(player, state, back);
    }

    /** The set's blocks over {@code wanted}: its air shows {@code space}, the rest itself, turned to the scene's yaw. */
    static void build(Map<Long, BlockData> wanted, List<Piece> pieces, DisplayRenderer.Scene scene, BlockData space) {
        double[] feet = scene.feet();
        int fx = floor(feet[0]), fz = floor(feet[2]), floorY = floorY(feet[1]);
        World world = scene.world();
        StructureRotation turn = turn(scene.yaw());
        for (Piece piece : pieces) {
            int y = floorY + piece.y();
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) continue;
            int[] at = turned(piece.x(), piece.z(), turn);
            int x = fx + at[0], z = fz + at[1];
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
            BlockData data = space;
            if (!piece.data().getMaterial().isAir()) {
                data = piece.data().clone();
                data.rotate(turn);
            }
            wanted.put(key(x, y, z), data);
        }
    }

    /** The quarter turn that brings a set's north side the way {@code yaw} faces. */
    static StructureRotation turn(float yaw) {
        int quarters = Math.floorMod(Math.round((yaw - 180) / 90f), 4);
        return switch (quarters) {
            case 1 -> StructureRotation.CLOCKWISE_90;
            case 2 -> StructureRotation.CLOCKWISE_180;
            case 3 -> StructureRotation.COUNTERCLOCKWISE_90;
            default -> StructureRotation.NONE;
        };
    }

    /** An offset across turned like vanilla's structure placement. */
    static int[] turned(int x, int z, StructureRotation turn) {
        return switch (turn) {
            case CLOCKWISE_90 -> new int[]{-z, x};
            case CLOCKWISE_180 -> new int[]{-x, -z};
            case COUNTERCLOCKWISE_90 -> new int[]{z, -x};
            default -> new int[]{x, z};
        };
    }

    /** The set's pieces, loaded on first use and again whenever its file changes; none (and a warning) when it fails. */
    private List<Piece> set(String name) {
        File file = sets.resolve(name + ".nbt").toFile();
        long modified = file.lastModified();
        Built known = built.get(name);
        if (known != null && known.modified() == modified) return known.pieces();
        List<Piece> pieces = new ArrayList<>();
        try {
            var structure = plugin.getServer().getStructureManager().loadStructure(file);
            if (structure.getPaletteCount() == 0) throw new IllegalArgumentException(Messages.tr("cinematic-stage.003"));
            var size = structure.getSize();
            int cx = size.getBlockX() / 2, cz = size.getBlockZ() / 2;
            for (var block : structure.getPalettes().getFirst().getBlocks())
                pieces.add(new Piece(block.getX() - cx, block.getY(), block.getZ() - cz, block.getBlockData()));
            // Unknown palette entries read as air: a file written in another version's palette format builds nothing.
            if (pieces.stream().allMatch(piece -> piece.data().getMaterial().isAir()))
                plugin.getLogger().warning(Messages.tr("cinematic-stage.002", name));
        } catch (Exception error) {
            plugin.getLogger().warning(Messages.tr("cinematic-stage.001", name, error));
            pieces.clear();
        }
        built.put(name, new Built(modified, List.copyOf(pieces)));
        return pieces;
    }

    /** The real blocks, with their block entity data (sign text, banner patterns, heads), for the given positions. */
    private static void restore(Player player, State state, Set<Long> keys) {
        // Out of the guard first, so the real blocks pass it.
        state.cleared.keySet().removeAll(keys);
        World world = state.world;
        if (keys.isEmpty() || world == null || player.getWorld() != world) return;
        Map<Position, BlockData> real = new HashMap<>();
        List<TileState> tiles = new ArrayList<>();
        for (long key : keys) {
            int x = x(key), y = y(key), z = z(key);
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
            Block block = world.getBlockAt(x, y, z);
            real.put(Position.block(x, y, z), block.getBlockData());
            if (block.getState(false) instanceof TileState tile) tiles.add(tile);
        }
        if (!real.isEmpty()) player.sendMultiBlockChange(real);
        for (TileState tile : tiles) player.sendBlockUpdate(tile.getLocation(), tile);
    }

    /** Air, or a light block of {@code level}. */
    static BlockData staged(int level) {
        if (level <= 0) return Material.AIR.createBlockData();
        return Material.LIGHT.createBlockData(data -> ((Levelled) data).setLevel(Math.min(15, level)));
    }

    /**
     * The positions to stage: a box round the feet, {@link DisplayRenderer.Scene#reach} out each way across and that
     * high, from above the block under the feet (a slab or carpet stood on stays), in loaded chunks; without light
     * only the non-air ones.
     */
    static Set<Long> blocks(DisplayRenderer.Scene scene) {
        World world = scene.world();
        double[] feet = scene.feet();
        double reach = scene.reach();
        boolean all = scene.light() > 0;
        int bottom = Math.max(world.getMinHeight(), floorY(feet[1]) + 1);
        int top = Math.min(world.getMaxHeight() - 1, floor(feet[1] + reach));
        Set<Long> found = new HashSet<>();
        for (int x = floor(feet[0] - reach); x <= floor(feet[0] + reach); x++)
            for (int z = floor(feet[2] - reach); z <= floor(feet[2] + reach); z++) {
                if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
                for (int y = bottom; y <= top; y++)
                    if (all || !world.getBlockAt(x, y, z).getType().isAir()) found.add(key(x, y, z));
            }
        return found;
    }

    private void hide(Player player, State state) {
        Set<Integer> kept = new HashSet<>();
        for (Entity ride = player.getVehicle(); ride != null; ride = ride.getVehicle()) kept.add(ride.getEntityId());
        riders(player, kept);
        state.kept = Set.copyOf(kept);
        state.hiding = true;
        for (Entity entity : player.getWorld().getEntities())
            if (hides(player, state, entity) && entity.isTrackedBy(player)) {
                player.hideEntity(plugin, entity);
                state.hidden.add(entity);
            }
    }

    private static void riders(Entity entity, Set<Integer> kept) {
        for (Entity rider : entity.getPassengers()) {
            kept.add(rider.getEntityId());
            riders(rider, kept);
        }
    }

    private static boolean hides(Player viewer, State state, Entity entity) {
        return entity != viewer && !state.kept.contains(entity.getEntityId());
    }

    /** Entities that come near while the camera is out stay untracked; the tracker retries once it is home. */
    @EventHandler(ignoreCancelled = true)
    public void track(PlayerTrackEntityEvent event) {
        State state = states.get(event.getPlayer().getUniqueId());
        if (state != null && state.hiding && hides(event.getPlayer(), state, event.getEntity())) event.setCancelled(true);
    }

    /** Server block updates for cleared positions reach the viewer staged. */
    PacketListenerAbstract guard() {
        return new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            @Override public void onPacketSend(PacketSendEvent event) {
                var type = event.getPacketType();
                if (type != PacketType.Play.Server.BLOCK_CHANGE && type != PacketType.Play.Server.MULTI_BLOCK_CHANGE) return;
                UUID id = event.getUser().getUUID();
                State state = id == null ? null : states.get(id);
                if (state == null || state.cleared.isEmpty() || event.isCancelled()) return;
                if (type == PacketType.Play.Server.BLOCK_CHANGE) {
                    var packet = new WrapperPlayServerBlockChange(event);
                    var at = packet.getBlockPosition();
                    Integer staged = state.cleared.get(key(at.getX(), at.getY(), at.getZ()));
                    if (staged == null || packet.getBlockId() == staged) return;
                    packet.setBlockID(staged);
                } else {
                    var packet = new WrapperPlayServerMultiBlockChange(event);
                    boolean changed = false;
                    for (var block : packet.getBlocks()) {
                        Integer staged = state.cleared.get(key(block.getX(), block.getY(), block.getZ()));
                        if (staged != null && block.getBlockId() != staged) {
                            block.setBlockId(staged);
                            changed = true;
                        }
                    }
                    if (!changed) return;
                }
                event.markForReEncode(true);
            }
        };
    }

    private static int floor(double value) { return (int) Math.floor(value); }

    /** The block feet at {@code feetY} stand on or in: a set's bottom layer, the cleared space starts above it. */
    static int floorY(double feetY) { return floor(feetY - 1e-3); }

    /** Packed like vanilla's BlockPos: 26 bits x, 26 bits z, 12 bits y. */
    static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
    }
    static int x(long key) { return (int) (key >> 38); }
    static int y(long key) { return (int) (key << 52 >> 52); }
    static int z(long key) { return (int) (key << 26 >> 38); }
    private static Position position(long key) { return Position.block(x(key), y(key), z(key)); }
}
