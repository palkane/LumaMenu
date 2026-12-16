package dev.lumamenu;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemModel;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemProfile;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemCustomModelData;
import com.github.retrooper.packetevents.protocol.color.Color;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.joml.Quaternionf;
import org.joml.Matrix4f;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

final class DisplayRenderer {
    static final double NEAR_CLEARANCE = .06;
    /**
     * Enhanced-mode carrier: a menu point m (camera-plane units, z = -depth) is sent as GAIN·m + (0, 0, -LIFT) in the
     * viewer's billboard frame, far ahead of anything the world draws. The resource pack's shaders recognise that band
     * and draw m orthographically; the client mod undoes the same mapping. Both are powers of two, so the mapping is
     * exact in float and keeps camera-plane precision near 1e-5 across the 64-unit depth range.
     */
    static final float MENU_GAIN = 131072f, MENU_LIFT = 65536f;
    /** 26.3 {@code ItemDisplayContext} ids sent as ItemDisplay metadata 24. */
    static final byte NONE_CONTEXT = 0, GUI_CONTEXT = 6;
    private static final AtomicInteger IDS = new AtomicInteger(-2_000_000), SERIALS = new AtomicInteger();
    private final BiConsumer<Player, PacketWrapper<?>> sender;
    private BiConsumer<Player, int[]> selfMount = (player, menu) -> {
        for (var packet : mounts(player.getEntityId(), standIn(player.getUniqueId()), realPassengers(player), menu))
            send(player, packet);
    };
    /** Wires how the viewer's own riders are mounted: on them with {@code menu} appended, or on their stand-in ({@link #mounts}). */
    void selfMount(BiConsumer<Player, int[]> wire) { selfMount = wire; }
    /** Standing 26.3 Avatar: passenger attachment at height 1.8, eye at 1.62 (both scale with the SCALE attribute). */
    static final double RIDER_ABOVE_EYE = (double) 1.8f - (double) 1.62f;
    /** Vanilla eye height of a scalable box ({@code EntityDimensions.defaultEyeHeight}): 0.85 of its height. */
    static final float EYE_RATIO = .85f;
    /** Camera pitch of looked-down pages outside the Nether. */
    static final float DOWN = 90f;
    /** Half the widest view in camera-plane units, for clients whose screen is unknown: FOV 110° on 32:9. */
    static final double WIDEST_HALF_VIEW = Math.tan(Math.toRadians(55)) * 32 / 9;
    /** GUI pixels between a menu waiting off screen and the screen edge. */
    static final double OFFSCREEN_MARGIN = 16;
    /** The viewer's current pose: passenger attachment height and eye height above the feet, scale included. */
    record Body(double height, double eye) {
        static Body standing(double scale) { return new Body(1.8f * scale, 1.62f * scale); }
        double riderAboveEye() { return height - eye; }
        Location attachment(org.bukkit.Location eyes) {
            return new Location(eyes.getX(), eyes.getY() + riderAboveEye(), eyes.getZ(), 0, 0);
        }
    }

    private Body liveBody(Player player) {
        Body current = body.apply(player);
        return Double.isFinite(current.height) && Double.isFinite(current.eye) && current.height > 0 && current.eye > 0
            ? current : Body.standing(1);
    }
    private final Map<UUID, View> views = new HashMap<>();
    /** Menus whose exit motion is still playing: their displays and camera stay until it ends. */
    private final Map<UUID, Leaving> leaving = new HashMap<>();
    record Leaving(View view, Runnable after) {}
    /** Cinematic shots flying back after their menu closed; the player's client restore waits for them. */
    private final Map<UUID, Shot> returning = new HashMap<>();
    /** Netty-visible: the client's own SET_PASSENGERS must keep these displays mounted on the viewer. */
    private final Map<UUID, Riding> riding = new ConcurrentHashMap<>();
    record Riding(int vehicle, int[] passengers) {}
    /**
     * Netty-visible: the viewer's shown cinematic stand-in. The viewer's own riders (a backpack, a name tag) ride it
     * meanwhile, so they stand where it stands; the menu's riders stay on the viewer.
     */
    private final Map<UUID, Integer> stands = new ConcurrentHashMap<>();

    /**
     * Every layout-to-camera calculation in this record happens at reload/calibration, never open. {@code icon}: for a
     * variable image or eligible inventory icon, the alternate glyph geometry ({@link #twin}).
     * The actual glyph is resolved by {@link #choose} for the viewer, never cached in the layout.
     */
    record Prepared(Layouts.Visual visual, double depth, double side, double up,
                    float sx, float sy, float sz, float tx, float ty, float tz,
                    float qx, float qy, float qz, float qw, int lineWidth, double halfDepth,
                    float rqx, float rqy, float rqz, float rqw, Prepared icon) {
        Prepared {
            Objects.requireNonNull(visual);
            for (double value : new double[]{depth, side, up, sx, sy, sz, tx, ty, tz, qx, qy, qz, qw,
                    halfDepth, rqx, rqy, rqz, rqw})
                if (!Double.isFinite(value)) throw new IllegalArgumentException(Messages.tr("display-renderer.012"));
            if (depth <= 0 || sx <= 0 || sy <= 0 || sz <= 0 || halfDepth < 0 || lineWidth < 1)
                throw new IllegalArgumentException(Messages.tr("display-renderer.011"));
            // Format-2 caches predating affine composition have no right rotation.
            if (rqx == 0 && rqy == 0 && rqz == 0 && rqw == 0) rqw = 1;
        }
        Prepared(Layouts.Visual visual, double depth, double side, double up,
                 float sx, float sy, float sz, float tx, float ty, float tz,
                 float qx, float qy, float qz, float qw, int lineWidth, double halfDepth,
                 float rqx, float rqy, float rqz, float rqw) {
            this(visual, depth, side, up, sx, sy, sz, tx, ty, tz, qx, qy, qz, qw, lineWidth, halfDepth,
                rqx, rqy, rqz, rqw, null);
        }
        Prepared(Layouts.Visual visual, double depth, double side, double up,
                 float sx, float sy, float sz, float tx, float ty, float tz,
                 float qx, float qy, float qz, float qw, int lineWidth, double halfDepth) {
            this(visual, depth, side, up, sx, sy, sz, tx, ty, tz, qx, qy, qz, qw, lineWidth, halfDepth,
                0, 0, 0, 1);
        }
        Prepared scaled(double scale) {
            return new Prepared(visual, depth * scale, side * scale, up * scale,
                (float) (sx * scale), (float) (sy * scale), (float) (sz * scale),
                (float) (tx * scale), (float) (ty * scale), (float) (tz * scale),
                qx, qy, qz, qw, lineWidth, halfDepth * scale, rqx, rqy, rqz, rqw,
                icon == null ? null : icon.scaled(scale));
        }
        Prepared withIcon(Prepared next) {
            return new Prepared(visual, depth, side, up, sx, sy, sz, tx, ty, tz, qx, qy, qz, qw, lineWidth, halfDepth,
                rqx, rqy, rqz, rqw, next);
        }
    }

    private static final String VANILLA_ITEM = ImageCatalog.MODEL_PREFIX + "vanilla/item/";
    private static final CraftEngineImages.Glyph ICON_BOX = new CraftEngineImages.Glyph("", "", -4.5, 0, 5.5, 10);

    static boolean twinned(Layouts.Visual v) {
        if (dynamicImage(v)) return true;
        if (v.rx() != 0 || v.ry() != 0 || v.rz() != 0 || v.transforms().stream().anyMatch(step -> !step.identity())) return false;
        if (v.width() != v.height() || v.bx() != 1 || v.by() != 1 || v.bz() != 1) return false;
        if (model(v)) return v.inventoryPose() && v.content().isEmpty() && !v.source().equals("minecraft:player_head");
        if (v.color() != 0xffffff || !v.colorSource().isEmpty()) return false;
        if (v.kind().equals("image")) return v.itemModel().startsWith(VANILLA_ITEM);
        if (!v.kind().equals("glyph")) return false;
        var provider = MenuIcons.provider();
        return provider != null && (dynamicGlyph(v) || (v.itemModel().startsWith("images/")
            && provider.picture(v.itemModel().substring(7)) != null));
    }

    static Layouts.Visual twin(Layouts.Visual v) {
        if (!dynamicImage(v)) {
            double side = Math.min(v.width(), v.height());
            return new Layouts.Visual(v.id(), "glyph", v.x(), v.y(), v.z(), side, side, v.size(),
                0xffffff, "", "", "", 0, 0, 0, 1, 1, 1, v.transforms(), null, ICON_BOX,
                v.visibleIf(), false, "", "", v.dim());
        }
        return new Layouts.Visual(v.id(), "glyph", v.x(), v.y(), v.z(), v.width(), v.height(), v.size(),
            v.color(), ImageCatalog.UNIT.character(), v.source(), "", 0, 0, 0, 1, 1, 1,
            v.transforms(), null, ImageCatalog.UNIT, v.visibleIf(), false, v.colorSource(), "", v.dim());
    }

    private static boolean animated(Layouts.Page page, Layouts.Visual visual) {
        if (page.motion().transition() != null) return true;
        for (var track : page.motion().loops().values())
            if (visual.id().equals(track.target()) || visual.id().startsWith(track.target() + "/")) return true;
        return false;
    }

    static List<Prepared> timelineModels(List<Prepared> prepared, Animations.Plan plan) {
        List<Prepared> result = null;
        for (var channel : plan.opening()) for (int slot : channel.slots()) {
            var p = prepared.get(slot);
            if (p.icon == null || dynamicImage(p.visual)) continue;
            if (result == null) result = new ArrayList<>(prepared);
            result.set(slot, p.withIcon(null));
        }
        return result == null ? prepared : result;
    }

    static List<Prepared> prepare(Layouts.Page page, Calibration.Mapping mapping) {
        List<Prepared> raw = new ArrayList<>();
        double cursor = 1;
        for (Layouts.Visual v : page.visuals()) {
            Quaternionf rotation = new Quaternionf().rotationXYZ((float) Math.toRadians(v.rx()),
                (float) Math.toRadians(v.ry()), (float) Math.toRadians(v.rz()));
            double nx, ny, nz, half = 0;
            if (v.kind().equals("text")) {
                nx = 40 / mapping.sx() * v.size() / 8;
                ny = 40 / mapping.sy() * v.size() / 8;
                nz = Math.min(nx, ny);
            } else if (flat(v)) {
                double[] n = flatScale(v, mapping);
                nx = n[0]; ny = n[1]; nz = n[2];
            } else {
                nx = v.width() / mapping.sx();
                ny = v.height() / mapping.sy();
                nz = Math.min(nx, ny);
                org.joml.Vector3f x = rotation.transform(new org.joml.Vector3f((float) (nx * v.bx() / 2), 0, 0));
                org.joml.Vector3f y = rotation.transform(new org.joml.Vector3f(0, (float) (ny * v.by() / 2), 0));
                org.joml.Vector3f z = rotation.transform(new org.joml.Vector3f(0, 0, (float) (nz * v.bz() / 2)));
                half = Math.abs(x.z) + Math.abs(y.z) + Math.abs(z.z);
                if (v.transforms().isEmpty() && half >= .9) throw new IllegalArgumentException(Messages.tr("display-renderer.010", page.id(), v.id()));
            }
            double start = cursor;
            Prepared p;
            if (!v.transforms().isEmpty()) {
                p = affine(v, mapping, nx, ny, nz, cursor, page.id());
                cursor = p.depth - p.halfDepth - .002 * p.depth;
            } else {
                double depth = cursor / (1 + half + .002);
                cursor = depth * (1 - half - .002);
                p = flatAt(v, mapping, nx, ny, nz, depth, rotation, half);
            }
            if (twinned(v) && (dynamicImage(v) || !animated(page, v))) {
                // The twin shares the item's depth slot, so swapping one for the other keeps every layer in place.
                var twin = twin(v);
                double[] n = flatScale(twin, mapping);
                Prepared glyph = twin.transforms().isEmpty()
                    ? flatAt(twin, mapping, n[0], n[1], n[2], start / 1.002, new Quaternionf(), 0)
                    : affine(twin, mapping, n[0], n[1], n[2], start, page.id());
                p = p.withIcon(glyph.scaled(p.depth / glyph.depth));
            }
            raw.add(p);
        }
        double scale = NEAR_CLEARANCE / cursor;
        return raw.stream().map(v -> v.scaled(scale)).toList();
    }

    private static Prepared flatAt(Layouts.Visual v, Calibration.Mapping mapping, double nx, double ny, double nz,
                                   double depth, Quaternionf rotation, double half) {
        float sx = (float) (nx * depth), sy = (float) (ny * depth), sz = (float) (nz * depth);
        var center = Transforms.center(v);
        float tx = -center.x * sx, ty = -center.y * sy, tz = 0;
        var plane = mapping.cameraPlane(new Calibration.Point(v.x(), v.y()));
        return new Prepared(v, depth, depth * plane.x(), -depth * plane.y(),
            sx, sy, sz, tx, ty, tz, rotation.x, rotation.y, rotation.z, rotation.w, 8192, depth * half);
    }

    static Prepared prepareHit(Layouts.Visual v, Calibration.Mapping mapping) {
        double[] n = flatScale(v, mapping);
        return affine(v, mapping, n[0], n[1], n[2], 1, v.id());
    }

    /** Zero-thickness visuals: TextDisplay backgrounds and glyphs, and flat image models. */
    static boolean flat(Layouts.Visual v) {
        return v.kind().equals("plane") || v.kind().equals("glyph") || v.kind().equals("image");
    }

    /** Model scale that stretches a flat visual's local rectangle to its layout box. */
    private static double[] flatScale(Layouts.Visual v, Calibration.Mapping mapping) {
        var half = Transforms.halfSize(v);
        double nx = v.width() / mapping.sx() / (2 * half.x), ny = v.height() / mapping.sy() / (2 * half.y);
        return new double[]{nx, ny, Math.min(nx, ny)};
    }

    /** Models keep the enhanced orientation and are flattened parallel to the screen (see {@link #flatten}); tilted
     *  fixed images are flattened too. */
    static List<Prepared> compatible(List<Prepared> authored, Calibration.Mapping mapping) {
        if (authored.stream().noneMatch(p -> model(p.visual) || tiltedImage(p))) return authored;
        List<Prepared> result = new ArrayList<>();
        double cursor = 1;
        for (Prepared original : authored) {
            Prepared p = original.scaled(1 / original.depth);
            Prepared icon = p.icon;
            if (model(p.visual)) p = ModelFit.fit(flatten(p), mapping, RenderMode.COMPATIBLE).withIcon(icon);
            else if (tiltedImage(p)) p = flatten(p).withIcon(icon);
            if (p.halfDepth >= .9)
                throw new IllegalArgumentException(Messages.tr("display-renderer.009", p.visual.id()));
            double depth = cursor / (1 + p.halfDepth + .002);
            cursor = depth * (1 - p.halfDepth - .002);
            result.add(p.scaled(depth));
        }
        double scale = NEAR_CLEARANCE / cursor;
        return result.stream().map(p -> p.scaled(scale)).toList();
    }

    private static boolean model(Layouts.Visual v) {
        return v.kind().equals("item") || v.kind().equals("block");
    }

    /** A fixed image whose plane is not parallel to the screen; variable images keep their axes for live rescaling. */
    private static boolean tiltedImage(Prepared p) {
        return p.visual.kind().equals("image") && !dynamicImage(p.visual) && !parallel(p);
    }

    /** The visual's local XY plane faces the camera (normal within about 2.5 degrees of camera Z). */
    private static boolean parallel(Prepared p) {
        var linear = new org.joml.Matrix3f().rotation(new Quaternionf(p.qx, p.qy, p.qz, p.qw))
            .scale(p.sx, p.sy, p.sz).rotate(new Quaternionf(p.rqx, p.rqy, p.rqz, p.rqw));
        var normal = linear.invert().transpose().transform(new org.joml.Vector3f(0, 0, 1)).normalize();
        return Math.abs(normal.z) > .999f;
    }

    /** Enhanced-mode models in the inventory pose take the inventory's face lighting from the menu shader. */
    static boolean lit(Layouts.Visual v) {
        return model(v) && v.inventoryPose();
    }

    /** Brightness overrides (sky 15); block 14 marks {@link #lit} enhanced models for menu.glsl {@code LUMA_LIT_LIGHT}. */
    static final int LIT_LIGHT = (14 << 4) | (15 << 20), FULL_LIGHT = (15 << 4) | (15 << 20), DIM_LIGHT = 0;

    /**
     * Compatible mode never relies on the pack's shaders (shader packs replace them): full brightness only. A
     * {@code dim} item or block gets no light at all in every mode, which draws it nearly black.
     */
    static int brightness(Prepared p, RenderMode mode) {
        if (p.visual.dim()) return DIM_LIGHT;
        return mode == RenderMode.ENHANCED && lit(p.visual) ? LIT_LIGHT : FULL_LIGHT;
    }

    /** Depth that remains of a flattened model; thin enough that every visible face takes the sheet normal. */
    static final float SQUASH = .005f;

    /**
     * Keeps the authored (enhanced) orientation and squashes camera-space Z around the model center, so the model
     * becomes a sheet parallel to the screen. Under perspective such a sheet projects exactly like the enhanced
     * orthographic image (no off-axis widening) at any pitch, and every face takes the sheet normal, so the level light
     * of a {@link Look} for looked-down pages lights all of them fully without any shader.
     */
    static Prepared flatten(Prepared p) {
        var left = new Quaternionf(p.qx, p.qy, p.qz, p.qw);
        var right = new Quaternionf(p.rqx, p.rqy, p.rqz, p.rqw);
        var linear = new org.joml.Matrix3f().rotation(left).scale(p.sx, p.sy, p.sz).rotate(right);
        var translation = new org.joml.Vector3f(p.tx, p.ty, p.tz);
        var center = linear.transform(Transforms.center(p.visual), new org.joml.Vector3f()).add(translation);
        var flat = new org.joml.Matrix3f().scaling(1, 1, SQUASH);
        var squashed = flat.mul(linear, new org.joml.Matrix3f());
        var moved = flat.transform(new org.joml.Vector3f(translation).sub(center)).add(center);
        var matrix = new Matrix4f().set(squashed);
        var lengths = matrix.getScale(new org.joml.Vector3f());
        float normalization = 64 / Math.max(lengths.x, Math.max(lengths.y, lengths.z));
        var ignored = new org.joml.Vector3f();
        var scale = new org.joml.Vector3f();
        Quaternionf l = new Quaternionf(), r = new Quaternionf();
        ServerMath.svdDecompose(new Matrix4f(matrix).scale(normalization), ignored, l, scale, r);
        scale.div(normalization);
        return new Prepared(p.visual, p.depth, p.side, p.up, scale.x, scale.y, scale.z,
            moved.x, moved.y, moved.z, l.x, l.y, l.z, l.w, p.lineWidth, p.halfDepth, r.x, r.y, r.z, r.w);
    }

    /** Orthographic XY uses the same authored affine matrices without perspective depth scaling. */
    static List<Prepared> enhanced(List<Prepared> authored, Calibration.Mapping mapping) {
        List<Prepared> result = new ArrayList<>(authored);
        double cursor = .25;
        for (int i = result.size() - 1; i >= 0; i--) {
            Prepared original = authored.get(i);
            Prepared p = model(original.visual) ? ModelFit.fit(original.scaled(1 / original.depth),
                mapping, RenderMode.ENHANCED) : original;
            double half = p.halfDepth / p.depth;
            double depth = cursor + half;
            cursor = depth + half + .002;
            if (cursor >= 63)
                throw new IllegalArgumentException(Messages.tr("display-renderer.008", p.visual.id()));
            result.set(i, orthographic(p, depth).withIcon(original.icon == null || model(original.visual) ? null : orthographic(original.icon, depth)));
        }
        return List.copyOf(result);
    }

    static Prepared orthographic(Prepared p, double depth) {
        double d = p.depth;
        return new Prepared(p.visual, depth, p.side / d, p.up / d,
            (float) (p.sx / d), (float) (p.sy / d), (float) (p.sz / d),
            (float) (p.tx / d), (float) (p.ty / d), (float) (p.tz / d),
            p.qx, p.qy, p.qz, p.qw, p.lineWidth, p.halfDepth / d, p.rqx, p.rqy, p.rqz, p.rqw);
    }

    private static Prepared affine(Layouts.Visual v, Calibration.Mapping mapping,
                                   double nx, double ny, double nz, double cursor, String page) {
        var ray = mapping.cameraPlane(new Calibration.Point(v.x(), v.y()));
        Matrix4f matrix = Transforms.parent(v.transforms(), mapping)
            .translate((float) ray.x(), (float) -ray.y(), 0)
            .rotateXYZ((float) Math.toRadians(v.rx()), (float) Math.toRadians(v.ry()),
                (float) Math.toRadians(v.rz()))
            .scale((float) nx, (float) ny, (float) nz);
        var center = Transforms.center(v);
        matrix.translate(-center.x, -center.y, -center.z);
        var halfSize = Transforms.halfSize(v);
        double half = 0;
        for (int x : new int[]{-1, 1}) for (int y : new int[]{-1, 1}) for (int z : new int[]{-1, 1}) {
            var corner = matrix.transformPosition(new org.joml.Vector3f(center.x + x * halfSize.x,
                center.y + y * halfSize.y, center.z + z * halfSize.z));
            half = Math.max(half, Math.abs(corner.z));
        }
        if (half >= .9) throw new IllegalArgumentException(Messages.tr("display-renderer.007", page, v.id()));
        double depth = cursor / (1 + half + .002);
        org.joml.Vector3f translation = new org.joml.Vector3f(), scale = new org.joml.Vector3f();
        Quaternionf left = new Quaternionf(), right = new Quaternionf();
        // Native SVD has absolute epsilon thresholds; normalize tiny camera-space units first.
        var lengths = matrix.getScale(new org.joml.Vector3f());
        float normalization = 64 / Math.max(lengths.x, Math.max(lengths.y, lengths.z));
        ServerMath.svdDecompose(new Matrix4f(matrix).scale(normalization),
            translation, left, scale, right);
        scale.div(normalization);
        return new Prepared(v, depth, depth * ray.x(), -depth * ray.y(),
            (float) (scale.x * depth), (float) (scale.y * depth), (float) (scale.z * depth),
            (float) ((translation.x - ray.x()) * depth), (float) ((translation.y + ray.y()) * depth),
            (float) (translation.z * depth), left.x, left.y, left.z, left.w, 8192, half * depth,
            right.x, right.y, right.z, right.w);
    }

    static void validateSource(String kind, String source, String model) {
        if (kind.equals("block") && source.contains("["))
            throw new IllegalArgumentException(Messages.tr("display-renderer.006", source));
        if (ItemTypes.getByName(source) == null || source.equals("minecraft:air"))
            throw new IllegalArgumentException(Messages.tr("display-renderer.005", source));
        if (!model.isEmpty()) new ResourceLocation(model);
    }

    private final java.util.function.Function<Player, Body> body;
    /** Images that variable-built sources may name; replaced on reload. */
    /** A {@code plane}: a single zero-advance character, so the TextDisplay background is exactly 1x10 text pixels. */
    private static final Component PANEL = HitSurface.space(0);

    static final int MAX_TINTS = 1024;
    private static final java.util.regex.Pattern TINT = java.util.regex.Pattern.compile("#?([0-9A-Fa-f]{6})");
    /** {@code #RRGGBB} (or bare {@code RRGGBB}) values separated by commas or spaces; null if any is invalid. */
    static List<Color> tints(String text) {
        String trimmed = text.strip();
        if (trimmed.isEmpty()) return List.of();
        String[] parts = trimmed.split("[,\\s]+");
        if (parts.length > MAX_TINTS) return null;
        List<Color> colors = new ArrayList<>(parts.length);
        for (String part : parts) {
            var match = TINT.matcher(part);
            if (!match.matches()) return null;
            colors.add(new Color(Integer.parseInt(match.group(1), 16)));
        }
        return colors;
    }
    /** An item visual's tints now: its {@code tints} template expanded; an invalid list tints nothing. */
    private static List<Color> tints(Layouts.Visual v, UnaryOperator<String> variables) {
        if (v.colorSource().isEmpty()) return List.of();
        List<Color> colors = tints(variables.apply(v.colorSource()));
        return colors == null ? List.of() : colors;
    }
    private static ItemStack tinted(ItemStack stack, List<Color> colors) {
        if (colors.isEmpty() || stack.isEmpty()) return stack;
        stack.setComponent(ComponentTypes.CUSTOM_MODEL_DATA_LISTS,
            new ItemCustomModelData(List.of(), List.of(), List.of(), colors));
        return stack;
    }

    /** Text, planes and CraftEngine glyphs are TextDisplays: only their lightmap shades them, never view direction. */
    static boolean textDisplay(Layouts.Visual v) {
        return v.kind().equals("text") || v.kind().equals("plane") || v.kind().equals("glyph");
    }
    static boolean dynamicImage(Layouts.Visual v) { return v.kind().equals("image") && !v.source().isEmpty(); }
    /** A glyph whose picture a variable names (a variable image, or an image twin). */
    static boolean dynamicGlyph(Layouts.Visual v) { return v.kind().equals("glyph") && !v.source().isEmpty(); }
    /** Grid icons: an item model named by a variable. */
    static boolean dynamicItem(Layouts.Visual v) { return v.kind().equals("item") && v.itemModel().contains("{"); }
    /** Player heads whose owner (an item visual's content, from {@code profile}) is a variable. */
    static boolean dynamicHead(Layouts.Visual v) { return v.kind().equals("item") && v.content().contains("{"); }
    /** Resolves a head owner to its profile component; replaceable by checks that run without a server. */
    static java.util.function.Function<String, ItemProfile> heads = DisplayRenderer::headProfile;
    /**
     * An online player's own profile with its skin properties; otherwise a partial profile (name or UUID only) that
     * the 26.3 client resolves itself. Null for blank or invalid owners, which shows the default head.
     */
    static ItemProfile headProfile(String owner) {
        String value = owner.strip();
        if (value.isEmpty()) return null;
        UUID id = null;
        try { id = UUID.fromString(value); } catch (IllegalArgumentException notUuid) {
            if (!value.matches("[A-Za-z0-9_.]{1,16}")) return null;
        }
        Player online = org.bukkit.Bukkit.getServer() == null ? null
            : id != null ? org.bukkit.Bukkit.getPlayer(id) : org.bukkit.Bukkit.getPlayerExact(value);
        if (online != null) {
            List<ItemProfile.Property> properties = new ArrayList<>();
            for (var property : online.getPlayerProfile().getProperties())
                properties.add(new ItemProfile.Property(property.getName(), property.getValue(), property.getSignature()));
            String name = online.getName();
            if (properties.stream().anyMatch(p -> p.getName().equals("textures")) && name.length() <= 16)
                return new ItemProfile(name, online.getUniqueId(), properties);
            return name.length() <= 16 ? new ItemProfile(name, null, List.of())
                : new ItemProfile(null, online.getUniqueId(), List.of());
        }
        return id != null ? new ItemProfile(null, id, List.of()) : new ItemProfile(value, null, List.of());
    }
    /** The expanded value whose change needs new metadata, or null for visuals that never change. */
    private static String changing(Layouts.Visual v, UnaryOperator<String> variables) {
        String value = null;
        if (v.kind().equals("text")) value = variables.apply(v.content());
        else if (dynamicImage(v) || dynamicGlyph(v)) value = variables.apply(v.source());
        else if (dynamicItem(v)) value = variables.apply(v.itemModel());
        else if (dynamicHead(v)) value = variables.apply(v.content());
        if (v.colorSource().isEmpty() && v.fillSource().isEmpty()) return value;
        return (value == null ? "" : value) + '\u0000' + variables.apply(v.colorSource())
            + '\u0000' + variables.apply(v.fillSource());
    }
    /** A bar fill's share of its full width now; 0 hides it. */
    static double fill(Layouts.Visual v, UnaryOperator<String> variables) {
        if (v.fillSource().isEmpty()) return 1;
        double value = Layouts.fraction(variables.apply(v.fillSource()));
        return Double.isNaN(value) ? 0 : value;
    }
    /** The visual's color: its variable template when it has one and expands to {@code #RRGGBB}, else the fixed color. */
    static int color(Layouts.Visual v, UnaryOperator<String> variables) {
        if (v.colorSource().isEmpty()) return v.color();
        String value = variables.apply(v.colorSource()).trim();
        return value.matches("#[0-9A-Fa-f]{6}") ? Integer.parseInt(value.substring(1), 16) : v.color();
    }

    private volatile ImageCatalog images = ImageCatalog.EMPTY;
    void images(ImageCatalog catalog) { images = Objects.requireNonNull(catalog); }

    /** Lets other plugins change what the cinematic stand-in wears (see {@link LumaMenuStandInEvent}). */
    private BiConsumer<Player, Map<org.bukkit.inventory.EquipmentSlot, org.bukkit.inventory.ItemStack>> dresser = (player, gear) -> {};
    void dresser(BiConsumer<Player, Map<org.bukkit.inventory.EquipmentSlot, org.bukkit.inventory.ItemStack>> dresser) {
        this.dresser = Objects.requireNonNull(dresser);
    }

    /** Sends the stand-in's equipment again; false when the player's cinematic stand-in is not shown. */
    boolean redress(Player player) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player || view.shot == null || !view.shot.standing) return false;
        dress(view.shot);
        return true;
    }

    /**
     * What a cinematic shot with {@code clear-view} or {@code hide-entities} asks of the world the viewer sees, once
     * when the camera leaves; {@link #end} comes once the camera is back (or the viewer is gone).
     */
    interface Stage {
        void frame(Player player, Scene scene);
        void end(Player player);
    }
    /**
     * {@code clearView}: the blocks in a box round {@code feet}, {@code reach} out each way and up from above the
     * block under them, are emptied into light blocks of level {@code light} (0: air); {@code set} (null: none) is
     * the structure built there, turned to {@code yaw} (the way the viewer faced when the camera left).
     */
    record Scene(org.bukkit.World world, double[] feet, float yaw, double reach, int light, boolean clearView,
                 boolean hideEntities, String set) {}
    private Stage stage = new Stage() {
        public void frame(Player player, Scene scene) {}
        public void end(Player player) {}
    };
    void stage(Stage stage) { this.stage = Objects.requireNonNull(stage); }

    /**
     * Moves the player's cinematic camera to the page's shot {@code name} (null: the page's own framing); false when no
     * cinematic camera is out for an open page. Throws when the page has no such shot.
     */
    boolean shot(Player player, String name) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player || view.shot == null || view.shot.owner != view) return false;
        Shot shot = view.shot;
        Layouts.Framing framing = shot.config.framing(name);
        if (framing == null) throw new IllegalArgumentException(Messages.tr("display-renderer.004", name));
        // During the opening flight the new framing waits for the arrival: the flight is a straight line from the eye.
        if (shot.flying) { shot.queued = framing.equals(shot.framing) ? null : framing; return true; }
        shot.queued = null;
        if (framing.equals(shot.framing)) return true;
        shot.glideTo(framing);
        return true;
    }

    /** Hands the shot's scene to the stage: the space every framing of the page keeps clear, for the whole shot. */
    private void stage(Shot shot) {
        var config = shot.config;
        if (!config.clearView() && !config.hideEntities()) return;
        shot.staged = true;
        stage.frame(shot.player, new Scene(shot.world, shot.feet, shot.facing, reach(config, shot.body) + shot.lift,
            config.light(), config.clearView(), config.hideEntities(), config.set()));
    }

    /** The quarter turn nearest {@code yaw}: a set's camera faces square to its walls. */
    static float square(float yaw) { return Math.round(yaw / 90f) * 90f; }

    /**
     * How far a set raises the stand-in above feet at {@code feetY}: a set's floor takes the block under the feet
     * ({@link CinematicStage#build}), so on a slab, carpet or path the stand-in would stand inside it.
     */
    static double standLift(double feetY) { return Math.max(0, CinematicStage.floorY(feetY) + 1 - feetY); }

    /** Blocks kept clear past the farthest camera eye or subject point: the camera never stands at a block's face. */
    static final double CLEAR_MARGIN = 1;

    /**
     * How far from the viewer's feet the shot reaches: the farthest camera eye ({@code distance} and {@code side}
     * across, the eye height plus {@code height} up) or subject column point of any framing, plus {@link #CLEAR_MARGIN}.
     * Every pose of a glide lies within its framings' reach, and the flights are straight lines from the eye.
     */
    static double reach(Layouts.Cinematic config, Body body) {
        List<Layouts.Framing> framings = new ArrayList<>(config.shots().values());
        framings.add(config.framing(null));
        double reach = 0;
        for (Layouts.Framing f : framings) {
            double up = f.subjectHeight() > 0 ? f.subjectHeight() : body.height + .5;
            reach = Math.max(reach, Math.hypot(Math.hypot(f.distance(), f.side()), body.eye + f.height()));
            reach = Math.max(reach, Math.hypot(f.subjectRadius(), up));
        }
        return reach + CLEAR_MARGIN;
    }

    private void unstage(Shot shot) {
        if (!shot.staged) return;
        shot.staged = false;
        stage.end(shot.player);
    }

    DisplayRenderer(BiConsumer<Player, PacketWrapper<?>> sender) {
        this(sender, player -> new Body(player.getHeight(), player.getEyeHeight()));
    }
    /** {@code body} reads the pose-dependent, scaled dimensions; checks without a server entity inject them. */
    DisplayRenderer(BiConsumer<Player, PacketWrapper<?>> sender, java.util.function.Function<Player, Body> body) {
        this.sender = sender;
        this.body = body;
        this.animator = new Animator(sender, DisplayRenderer::everyTick);
    }
    private final Animator animator;
    /** Animation playback and its clock; checks drive it with {@link Animator#tick()}. */
    Animator animator() { return animator; }
    /** A repeating server task running {@code task} every tick; the returned action cancels it. */
    private static Runnable everyTick(Runnable task) {
        var plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(DisplayRenderer.class);
        var handle = org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, task, 1, 1);
        return handle::cancel;
    }

    void show(Player player, List<Prepared> prepared, Map<String, String> variables) {
        show(player, prepared, variables, RenderMode.COMPATIBLE);
    }

    void show(Player player, List<Prepared> prepared, Map<String, String> variables, RenderMode mode) {
        show(player, prepared, variables, mode, false);
    }

    /**
     * The client camera is moved onto a private two-link rig riding the viewer: a negative-height Interaction brings
     * the attachment back to the feet and a second Interaction whose eye height equals the viewer's eye carries the
     * camera. Vanilla smooths camera eye height toward the camera entity's, so matching it keeps the view from
     * sliding on open and close. A non-player camera also hides the hotbar, hearts and own model, and pins the FOV
     * modifier to 1, so speed and flying no longer move the menu.
     */
    void show(Player player, List<Prepared> prepared, Map<String, String> variables, RenderMode mode, boolean down) {
        show(player, prepared, text -> expand(text, variables), mode, down, Set.of());
    }

    /** {@code hidden}: indices of visuals whose visible-if is false; they spawn empty and keep their place. */
    void show(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode, boolean down,
              Set<Integer> hidden) {
        show(player, prepared, variables, mode, down, hidden, (ClientMods.Screen) null);
    }

    /**
     * {@code cinematic}: the page's camera shot, or null. A viewer with the client mod ({@code screen}) gets the shot
     * too, with the menu drawn by the mod ({@link #cinematicScene}).
     */
    void show(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode, boolean down,
              Set<Integer> hidden, ClientMods.Screen screen, Layouts.Cinematic cinematic) {
        show(player, prepared, variables, mode, down, hidden, screen, cinematic, Animations.Plan.NONE, null);
    }

    /**
     * {@code plan}: the page's animations (see {@link Animations}); cinematic shots ignore it and slide the menu in themselves. {@code mapping}: the viewer's calibration, to turn canvas units into camera space.
     */
    void show(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode, boolean down,
              Set<Integer> hidden, ClientMods.Screen screen, Layouts.Cinematic cinematic, Animations.Plan plan,
              Calibration.Mapping mapping) {
        if (cinematic == null) show(player, prepared, variables, mode, down, hidden, screen, plan, mapping);
        else if (screen == null) cinematic(player, prepared, variables, mode, hidden, cinematic, mapping);
        else cinematicScene(player, prepared, variables, mode, hidden, cinematic, screen, mapping);
    }

    /**
     * {@code screen}: the viewer runs the LumaMenu client mod ({@link ClientMods}). The scene's ids go out before its
     * displays spawn, so the mod keeps them out of the world renderer and draws them in its GUI pass at the camera
     * origin: no camera rig, no rider offset, enhanced metadata only.
     *
     * <p>A page change that keeps the camera (same viewer, same mod state, same rig direction) keeps the rig and
     * reconciles the displays against the shown ones ({@link #reuse}): identical displays stay untouched, others of the
     * same entity type and metadata shape get only their changed metadata, and only the rest spawn or go.
     */
    void show(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode, boolean down,
              Set<Integer> hidden, ClientMods.Screen screen) {
        show(player, prepared, variables, mode, down, hidden, screen, Animations.Plan.NONE, null);
    }

    void show(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode, boolean down,
              Set<Integer> hidden, ClientMods.Screen screen, Animations.Plan plan, Calibration.Mapping mapping) {
        if (screen != null && mode != RenderMode.ENHANCED) throw new IllegalArgumentException(Messages.tr("display-renderer.001"));
        View previous = views.get(player.getUniqueId());
        var eye = player.getEyeLocation();
        var look = Look.of(eye, down);
        boolean overlay = screen != null;
        boolean continuing = previous != null && previous.player == player && previous.shot == null
            && previous.overlay == overlay;
        boolean keep = continuing && (overlay || previous.look.equals(look));
        View view = new View(player, prepared, mode, overlay, keep ? previous : null);
        views.put(player.getUniqueId(), view);
        if (previous != null && previous.anim != null) previous.anim.cancel();
        if (mapping != null) {
            view.anim = animator.begin(view, mapping, variables);
            view.anim.open(plan, previous == null);
        }
        Set<Integer> kept = new HashSet<>();
        try {
            // The rig keeps its opening geometry, but new passengers must start where existing riders are now.
            Body current = liveBody(player);
            Body pose = continuing ? previous.body : current;
            view.body = pose;
            if (!overlay) view.drift = continuing ? previous.drift : openingDrift(player, pose) * .5;
            view.look = look;
            view.anchor = keep ? previous.anchor
                : view.overlay ? new org.joml.Vector3d() : Camera.of(look).offset(pose.riderAboveEye());
            List<List<EntityData<?>>> target = new ArrayList<>(prepared.size());
            for (int i = 0; i < prepared.size(); i++) {
                Prepared p = choose(prepared.get(i), variables);
                view.prepared.set(i, p);
                view.types[i] = type(p.visual);
                // Mod scenes need every announced ID. Animated slots need their initial transform.
                if (hidden.contains(i) && !overlay && (view.anim == null || !view.anim.slots.containsKey(i))) {
                    view.hidden[i] = true;
                    target.add(null);
                    continue;
                }
                List<EntityData<?>> data = metadata(p, variables, mode, view.anchor, images);
                if (hidden.contains(i)) {
                    view.hidden[i] = true;
                    var blank = empty(p.visual);
                    data.removeIf(d -> blank.stream().anyMatch(e -> e.getIndex() == d.getIndex()));
                    data.addAll(blank);
                } else {
                    view.texts[i] = changing(p.visual, variables);
                    if (view.anim != null) data = view.anim.initial(i, data);
                }
                target.add(data);
            }
            int[] from = keep ? reuse(previous, view.types, target) : null;
            if (from != null) for (int i = 0; i < from.length; i++)
                if (from[i] >= 0) { view.ids[i] = previous.ids[from[i]]; kept.add(view.ids[i]); }
            if (view.overlay) send(player, ClientMods.show(view.serial, screen, view.ids));
            var spawn = current.attachment(eye);
            for (int i = 0; i < prepared.size(); i++) {
                int id = view.ids[i];
                var data = target.get(i);
                if (data == null) continue;
                if (from != null && from[i] >= 0) {
                    var changed = changes(previous.state[from[i]], data);
                    view.state[i] = previous.state[from[i]];
                    merge(view.state[i], changed);
                    if (!changed.isEmpty()) send(player, new WrapperPlayServerEntityMetadata(id, changed));
                    continue;
                }
                send(player, new WrapperPlayServerSpawnEntity(id, UUID.randomUUID(), view.types[i], spawn, 0, 0, new Vector3d(0, 0, 0)));
                merge(view.state[i] = new LinkedHashMap<>(), data);
                send(player, new WrapperPlayServerEntityMetadata(id, data));
            }
            if (keep) {
                int[] mounted = view.mounted();
                riding.put(player.getUniqueId(), new Riding(player.getEntityId(), mounted));
                if (!sameIds(previous.mounted(), mounted))
                    selfMount.accept(player, mounted);
                retire(previous, kept);
                if (view.anim != null) view.anim.launch();
                return;
            }
            if (!view.overlay) {
                // The spawn supplies the previous interpolation endpoint, the first passenger tick the next one.
                var feet = new Location(spawn.getX(), spawn.getY() - pose.height - 2 * view.drift, spawn.getZ(), look.yaw(), look.pitch());
                send(player, new WrapperPlayServerSpawnEntity(view.foot, UUID.randomUUID(), EntityTypes.INTERACTION, spawn, 0, 0, new Vector3d(0, 0, 0)));
                send(player, new WrapperPlayServerEntityMetadata(view.foot, interaction((float) (-pose.height - view.drift))));
                send(player, new WrapperPlayServerSpawnEntity(view.camera, UUID.randomUUID(), EntityTypes.INTERACTION, feet, 0, 0, new Vector3d(0, 0, 0)));
                send(player, new WrapperPlayServerEntityMetadata(view.camera, interaction((float) (pose.eye / EYE_RATIO))));
            }
            int vehicle = player.getEntityId();
            int[] mounted = view.mounted();
            riding.put(player.getUniqueId(), new Riding(vehicle, mounted));
            selfMount.accept(player, mounted);
            if (!view.overlay) {
                send(player, new WrapperPlayServerSetPassengers(view.foot, new int[]{view.camera}));
                send(player, new WrapperPlayServerCamera(view.camera));
            } else if (previous != null && (!previous.overlay || previous.shot != null))
                send(player, new WrapperPlayServerCamera(player.getEntityId()));
            if (view.anim != null) view.anim.launch();
        } catch (RuntimeException error) {
            close(player);
            if (previous != null && previous != view) destroy(previous);
            throw error;
        }
        // The new rig already holds the camera, so the old one goes without a flicker back to the player.
        if (previous != null) destroy(previous);
    }

    /**
     * For each new display, the index of the shown display it takes over, or -1 to spawn one. Like keyed
     * reconciliation, a display is only ever reused by one of the same entity type and the same metadata indices, so
     * sending the differing values leaves nothing of the former display behind. Identical displays (found among those
     * with the same translation) are matched first; the rest take any remaining display of their shape in order.
     */
    static int[] reuse(View previous, EntityType[] types, List<List<EntityData<?>>> target) {
        record Shape(EntityType type, Set<Integer> indices) {}
        record Spot(Shape shape, Object translation) {}
        Map<Shape, Deque<Integer>> byShape = new HashMap<>();
        Map<Spot, List<Integer>> bySpot = new HashMap<>();
        for (int j = 0; j < previous.ids.length; j++) {
            var state = previous.state[j];
            if (state == null) continue;
            Shape shape = new Shape(previous.types[j], Set.copyOf(state.keySet()));
            byShape.computeIfAbsent(shape, key -> new ArrayDeque<>()).add(j);
            var translation = state.get(11);
            bySpot.computeIfAbsent(new Spot(shape, translation == null ? null : translation.getValue()),
                key -> new ArrayList<>()).add(j);
        }
        int[] from = new int[target.size()];
        Arrays.fill(from, -1);
        boolean[] taken = new boolean[previous.ids.length];
        Shape[] shapes = new Shape[target.size()];
        for (int i = 0; i < from.length; i++) {
            if (target.get(i) == null) continue;
            Set<Integer> indices = new HashSet<>();
            Object translation = null;
            for (var data : target.get(i)) {
                indices.add(data.getIndex());
                if (data.getIndex() == 11) translation = data.getValue();
            }
            shapes[i] = new Shape(types[i], Set.copyOf(indices));
            for (int j : bySpot.getOrDefault(new Spot(shapes[i], translation), List.of()))
                if (!taken[j] && changes(previous.state[j], target.get(i)).isEmpty()) {
                    from[i] = j;
                    taken[j] = true;
                    break;
                }
        }
        for (int i = 0; i < from.length; i++) {
            if (from[i] >= 0 || target.get(i) == null) continue;
            var free = byShape.get(shapes[i]);
            while (free != null && !free.isEmpty()) {
                int j = free.poll();
                if (taken[j]) continue;
                from[i] = j;
                taken[j] = true;
                break;
            }
        }
        return from;
    }

    /** The entries of {@code data} the client does not already have in {@code state}. */
    static List<EntityData<?>> changes(Map<Integer, EntityData<?>> state, List<EntityData<?>> data) {
        List<EntityData<?>> result = new ArrayList<>();
        for (var entry : data) {
            var current = state.get(entry.getIndex());
            if (current == null || !sameValue(current.getValue(), entry.getValue())) result.add(entry);
        }
        return result;
    }
    /** PacketEvents' Quaternion4f has no equals; every other metadata value type compares by value. */
    private static boolean sameValue(Object a, Object b) {
        if (a instanceof Quaternion4f p && b instanceof Quaternion4f q)
            return p.getX() == q.getX() && p.getY() == q.getY() && p.getZ() == q.getZ() && p.getW() == q.getW();
        return Objects.equals(a, b);
    }
    private static void merge(Map<Integer, EntityData<?>> state, List<EntityData<?>> data) {
        for (var entry : data) state.put(entry.getIndex(), entry);
    }
    private static boolean sameIds(int[] a, int[] b) {
        int[] x = a.clone(), y = b.clone();
        Arrays.sort(x);
        Arrays.sort(y);
        return Arrays.equals(x, y);
    }
    /** Sends the metadata of display {@code i} the client does not have yet. */
    private void update(View view, int i, List<EntityData<?>> data) {
        if (view.anim != null) data = view.anim.intercept(i, data);
        var changed = changes(view.state[i], data);
        if (changed.isEmpty()) return;
        merge(view.state[i], changed);
        send(view.player, new WrapperPlayServerEntityMetadata(view.ids[i], changed));
    }
    /** After a reconciled page change: the previous page's displays nobody took over go; the rig stays. */
    private void retire(View previous, Set<Integer> kept) {
        if (!previous.player.isOnline()) return;
        int[] gone = Arrays.stream(previous.spawned()).filter(id -> !kept.contains(id)).toArray();
        if (gone.length > 0) send(previous.player, new WrapperPlayServerDestroyEntities(gone));
        if (previous.overlay) send(previous.player, ClientMods.end(previous.serial));
    }

    private static final int EYE_TICKS = 14;
    private final Map<UUID, Integer> sneakTicks = new HashMap<>();

    void sneak(UUID id, boolean down) {
        if (down) sneakTicks.putIfAbsent(id, 0);
        else sneakTicks.remove(id);
    }

    void clientTick(UUID id) {
        Integer ticks = sneakTicks.get(id);
        if (ticks != null && ticks < EYE_TICKS) sneakTicks.put(id, ticks + 1);
    }

    /** The client ticks Camera before updating the player pose. Its first tick end after Shift thus counts
     * zero eased steps. The opening input still has to travel to the server and the rig back to the client. */
    private double openingDrift(Player player, Body pose) {
        int ticks = sneakTicks.getOrDefault(player.getUniqueId(), EYE_TICKS);
        if (ticks >= EYE_TICKS || player.getPose() != org.bukkit.entity.Pose.SNEAKING || !player.isOnGround()
                || player.isInsideVehicle() || player.isFlying()) return 0;
        var input = player.getCurrentInput();
        if (input == null || !input.isSneak() || input.isJump()) return 0;
        int elapsed = Math.max(1, ticks) + Math.max(0, player.getPing()) / 50;
        if (elapsed >= EYE_TICKS) return 0;
        double gap = Body.standing(pose.height / 1.5).eye - pose.eye;
        return Math.scalb(gap, -elapsed);
    }

    /** Camera.tick halves the residual each tick; lower just the camera's mount by the same amount.
     * Camera and display positions are interpolated together, including at non-zero pitch. */
    void ease(Player player) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player || view.drift == 0) return;
        view.drift = Math.abs(view.drift) < Math.scalb(view.body.height, -EYE_TICKS) ? 0 : view.drift * .5;
        send(player, new WrapperPlayServerEntityMetadata(view.foot, List.of(
            new EntityData<>(9, EntityDataTypes.FLOAT, (float) (-view.body.height - view.drift)))));
    }

    /** Invisible, unpickable-in-practice box: width 0, the given (possibly negative) height. */
    private static List<EntityData<?>> interaction(float height) {
        return List.of(new EntityData<>(8, EntityDataTypes.FLOAT, 0f),
            new EntityData<>(9, EntityDataTypes.FLOAT, height));
    }

    /** Vanilla and other plugins' passengers stay; this menu's displays are appended exactly once. */
    static int[] compose(int[] vanilla, int[] menu) {
        Set<Integer> own = new HashSet<>();
        for (int id : menu) own.add(id);
        List<Integer> result = new ArrayList<>();
        for (int id : vanilla) if (!own.contains(id)) result.add(id);
        for (int id : menu) result.add(id);
        return result.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Whether this viewer currently has menu entities riding their own player. */
    boolean riding(UUID viewer) { return riding.containsKey(viewer); }

    private static final int[] NO_RIDERS = {};
    int[] menuRiders(UUID viewer, int vehicle) {
        Riding active = riding.get(viewer);
        return active != null && active.vehicle == vehicle ? active.passengers : NO_RIDERS;
    }

    /** The viewer's cinematic stand-in entity id while it is shown, 0 otherwise. */
    int standIn(UUID viewer) { return stands.getOrDefault(viewer, 0); }

    /**
     * The passenger packets for the viewer's own riders {@code external} and the menu's {@code menu}: all on the
     * viewer, or with a stand-in shown ({@code stand} not 0) the external ones on it and only the menu's on the viewer.
     */
    static List<WrapperPlayServerSetPassengers> mounts(int viewer, int stand, int[] external, int[] menu) {
        if (stand == 0) return List.of(new WrapperPlayServerSetPassengers(viewer, compose(external, menu)));
        int[] own = Arrays.stream(external).filter(id -> Arrays.stream(menu).noneMatch(m -> m == id)).toArray();
        return List.of(new WrapperPlayServerSetPassengers(stand, own), new WrapperPlayServerSetPassengers(viewer, menu.clone()));
    }

    static int[] realPassengers(Player player) {
        List<Entity> passengers = player.getPassengers();
        return passengers == null ? new int[0] : passengers.stream().mapToInt(Entity::getEntityId).toArray();
    }

    void calibration(Player player, Calibration.Attempt attempt) {
        Layouts.Visual marker = new Layouts.Visual("target", "item", 226, 90, 0, 1, 1, 8, 0xFFFFFF,
            "", "minecraft:paper", ResourceNamespace.id("target"), 0, 0, 0, 1, 1, 1);
        var target = attempt.target();
        float size = attempt.markerScale();
        Prepared prepared = new Prepared(marker, .06, .06 * target.x(), -.06 * target.y(),
            size, size, size, 0, 0, 0, 0, 0, 0, 1, 100, 0);
        Layouts.Visual backing = new Layouts.Visual("target-backing", "plane", 226, 90, -1, 1, 1, 8, 0x202020,
            "", "", "", 0, 0, 0, 1, 1, 1);
        // Match projected centers and keep a dark margin at every refinement size.
        double depth = .061;
        float side = size * 1.5f * (float) (depth / prepared.depth);
        var half = Transforms.halfSize(backing);
        float bx = side / (2 * half.x), by = side / (2 * half.y);
        Prepared background = new Prepared(backing, depth, depth * target.x(), -depth * target.y(),
            bx, by, Math.min(bx, by), -side / 2, -side / 2, 0, 0, 0, 0, 1, 100, 0);
        show(player, List.of(background, prepared), Map.of());
    }

    void updateText(Player player, Map<String, String> variables) {
        refresh(player, text -> expand(text, variables), Set.of());
    }

    /**
     * Sends only what changed since the last presentation: visible-if switches (an entity is emptied or restored in
     * place), text and variable-built images.
     */
    void refresh(Player player, UnaryOperator<String> variables, Set<Integer> hidden) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player) return;
        if (view.pending) { view.variables = variables; view.hiddenSet = Set.copyOf(hidden); return; }
        if (view.anim != null) view.anim.variables = variables;
        Location reveal = null;
        for (int i = 0; i < view.prepared.size(); i++) {
            Prepared p = view.prepared.get(i);
            Prepared next = choose(view.base.get(i), variables);
            if (view.state[i] == null && view.hidden[i] && view.shot == null && !view.overlay) {
                if (hidden.contains(i)) continue;
                if (reveal == null) reveal = liveBody(player).attachment(player.getEyeLocation());
                view.prepared.set(i, next);
                view.types[i] = type(next.visual);
                view.texts[i] = changing(next.visual, variables);
                var data = metadata(next, variables, view.mode, view.anchor, images);
                merge(view.state[i] = new LinkedHashMap<>(), data);
                view.hidden[i] = false;
                send(player, new WrapperPlayServerSpawnEntity(view.ids[i], UUID.randomUUID(), view.types[i], reveal, 0, 0, new Vector3d(0, 0, 0)));
                send(player, new WrapperPlayServerEntityMetadata(view.ids[i], data));
                continue;
            }
            if (!next.visual.kind().equals(p.visual.kind())) {
                respawn(view, i, next, variables, hidden.contains(i));
                continue;
            }
            boolean glyphChanged = !Objects.equals(next.visual.glyph(), p.visual.glyph());
            if (next != p) view.prepared.set(i, p = next);
            if (hidden.contains(i)) {
                if (!view.hidden[i]) update(view, i, empty(p.visual));
                view.hidden[i] = true;
                view.texts[i] = null;
                continue;
            }
            if (view.hidden[i] || glyphChanged) {
                view.hidden[i] = false;
                update(view, i, metadata(p, variables, view.mode, view.anchor, images));
                view.texts[i] = changing(p.visual, variables);
                continue;
            }
            if (dynamicItem(p.visual) || dynamicHead(p.visual) || !p.visual.colorSource().isEmpty()
                || !p.visual.fillSource().isEmpty()) {
                String value = changing(p.visual, variables);
                if (value.equals(view.texts[i])) continue;
                update(view, i, metadata(p, variables, view.mode, view.anchor, images));
                view.texts[i] = value;
                continue;
            }
            if (dynamicGlyph(p.visual)) {
                String source = variables.apply(p.visual.source());
                if (source.equals(view.texts[i])) continue;
                var glyph = glyph(p, variables, view.mode, images);
                update(view, i, List.of(
                    new EntityData<>(12, EntityDataTypes.VECTOR3F, glyph.scale()),
                    new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, glyph.text())));
                view.texts[i] = source;
                continue;
            }
            if (dynamicImage(p.visual)) {
                String source = variables.apply(p.visual.source());
                if (source.equals(view.texts[i])) continue;
                var image = image(p, variables, view.mode, images);
                update(view, i, List.of(
                    new EntityData<>(12, EntityDataTypes.VECTOR3F, image.scale()),
                    new EntityData<>(23, EntityDataTypes.ITEMSTACK, image.stack())));
                view.texts[i] = source;
                continue;
            }
            if (!p.visual.kind().equals("text")) continue;
            String text = variables.apply(p.visual.content());
            if (text.equals(view.texts[i])) continue;
            update(view, i, List.of(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, content(p.visual, variables))));
            view.texts[i] = text;
        }
        if (reveal != null) {
            int[] mounted = view.mounted();
            riding.put(player.getUniqueId(), new Riding(player.getEntityId(), mounted));
            selfMount.accept(player, mounted);
        }
    }

    /**
     * Switches the shown page to another placement of the same visuals (variable offsets): displays whose pose changed
     * get new metadata in place, nothing respawns; then the usual refresh.
     */
    void move(Player player, List<Prepared> prepared, UnaryOperator<String> variables, Set<Integer> hidden) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player) return;
        if (prepared.size() != view.prepared.size()) throw new IllegalArgumentException(Messages.tr("display-renderer.003"));
        if (view.pending) {
            view.base = prepared;
            for (int i = 0; i < prepared.size(); i++) view.prepared.set(i, prepared.get(i));
            refresh(player, variables, hidden);
            return;
        }
        if (prepared != view.base) {
            for (int i = 0; i < prepared.size(); i++) {
                Prepared next = choose(prepared.get(i), variables), shown = view.prepared.get(i);
                if (next.equals(shown)) continue;
                if (!next.visual.id().equals(shown.visual.id()))
                    throw new IllegalArgumentException(Messages.tr("display-renderer.002"));
                if (next.visual.kind().equals(shown.visual.kind())) {
                    view.prepared.set(i, next);
                    if (!view.hidden[i] && !hidden.contains(i)) {
                        update(view, i, metadata(next, variables, view.mode, view.anchor, images));
                        view.texts[i] = changing(next.visual, variables);
                    }
                }
            }
            view.base = prepared;
        }
        refresh(player, variables, hidden);
    }

    String debugCounts(List<Prepared> page, UnaryOperator<String> variables) {
        long text = page.stream().filter(p -> textDisplay(choose(p, variables).visual)).count();
        return "TextDisplay: " + text + "   ItemDisplay: " + (page.size() - text);
    }

    static EntityType type(Layouts.Visual v) { return textDisplay(v) ? EntityTypes.TEXT_DISPLAY : EntityTypes.ITEM_DISPLAY; }

    boolean needsLight(List<Prepared> prepared, UnaryOperator<String> values, Set<Integer> hidden) {
        for (int i = 0; i < prepared.size(); i++) {
            Prepared p = prepared.get(i);
            if (hidden.contains(i) || textDisplay(p.visual)) continue;
            var v = choose(p, values).visual;
            if (textDisplay(v)) continue;
            if (dynamicItem(v)) {
                String id = images.model(values.apply(v.itemModel()));
                if (!validItem(id)) continue;
            }
            if (dynamicImage(v)) {
                var image = images.find(values.apply(v.source()));
                if (image == null || image.glyph()) continue;
            }
            return true;
        }
        return false;
    }

    private static final java.util.regex.Pattern ITEM_KEY = java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
    private static boolean validItem(String id) {
        return !id.equals("minecraft:air") && ITEM_KEY.matcher(id).matches();
    }

    Prepared choose(Prepared p, UnaryOperator<String> variables) {
        if (p.icon == null) return p;
        var v = p.visual;
        if (dynamicImage(v)) return picture(p.icon.visual, variables) != null ? p.icon : p;
        var provider = MenuIcons.provider();
        if (provider == null) return p;
        MenuIcons.Icon resolved;
        if (model(v)) {
            if (!v.colorSource().isEmpty() && !variables.apply(v.colorSource()).isBlank()) return p;
            String id = v.itemModel().isEmpty() || !v.source().startsWith("minecraft:")
                ? v.source() : variables.apply(v.itemModel());
            if (!validItem(id) || id.equals("minecraft:player_head")) return p;
            resolved = provider.item(id);
        } else if (v.kind().equals("image")) {
            resolved = provider.item("minecraft:" + v.itemModel().substring(VANILLA_ITEM.length()));
        } else {
            String path = dynamicGlyph(v) ? variables.apply(v.source()) : v.itemModel().substring(7);
            resolved = provider.picture(path);
        }
        if (resolved == null) return p;
        Prepared t = p.icon;
        var g = new CraftEngineImages.Glyph(resolved.font().asString(), resolved.characters(),
            ICON_BOX.left(), ICON_BOX.bottom(), ICON_BOX.right(), ICON_BOX.top());
        var icon = new Layouts.Visual(v.id(), "glyph", v.x(), v.y(), v.z(), t.visual.width(), t.visual.height(),
            v.size(), 0xffffff, g.character(), "", "", 0, 0, 0, 1, 1, 1, v.transforms(), null, g,
            v.visibleIf(), false, "", "", v.dim());
        return new Prepared(icon, t.depth, t.side, t.up, t.sx, t.sy, t.sz, t.tx, t.ty, t.tz,
            t.qx, t.qy, t.qz, t.qw, t.lineWidth, t.halfDepth, t.rqx, t.rqy, t.rqz, t.rqw);
    }

    /** The picture a variable glyph draws now; null when its value names none it can centre. */
    private static ImageCatalog.Image picture(Layouts.Visual twin, UnaryOperator<String> variables, ImageCatalog catalog) {
        String value = variables.apply(twin.source());
        ImageCatalog.Image picture = catalog.find(value);
        return picture != null && picture.glyph() && picture.centred() ? picture : null;
    }
    private ImageCatalog.Image picture(Layouts.Visual twin, UnaryOperator<String> variables) {
        return picture(twin, variables, images);
    }

    /**
     * Display {@code i} now needs the other entity type (a variable icon switched between an item and a glyph): the
     * same entity ID is respawned as {@code next}, mounted again with the rest and handed to the running animation.
     */
    private void respawn(View view, int i, Prepared next, UnaryOperator<String> variables, boolean hide) {
        view.prepared.set(i, next);
        if (view.pending) return;
        Player player = view.player;
        int id = view.ids[i];
        var data = metadata(next, variables, view.mode, view.anchor, images);
        view.hidden[i] = hide;
        if (hide) {
            var blank = empty(next.visual);
            data.removeIf(d -> blank.stream().anyMatch(e -> e.getIndex() == d.getIndex()));
            data.addAll(blank);
            view.texts[i] = null;
        } else {
            view.texts[i] = changing(next.visual, variables);
            if (view.anim != null) data = view.anim.initial(i, data);
        }
        view.types[i] = type(next.visual);
        send(player, new WrapperPlayServerDestroyEntities(id));
        boolean onCamera = view.shot != null && !view.overlay;
        var spawn = onCamera ? new Location(view.shot.end.x, view.shot.end.y + view.shot.camBody.height, view.shot.end.z, 0, 0)
            : liveBody(player).attachment(player.getEyeLocation());
        send(player, new WrapperPlayServerSpawnEntity(id, UUID.randomUUID(), view.types[i], spawn, 0, 0, new Vector3d(0, 0, 0)));
        merge(view.state[i] = new LinkedHashMap<>(), data);
        send(player, new WrapperPlayServerEntityMetadata(id, data));
        if (onCamera) send(player, new WrapperPlayServerSetPassengers(view.shot.camera, riders(view.shot, view.ids)));
        else selfMount.accept(player, view.mounted());
    }

    void close(Player player) { closeLater(player, null); }

    /**
     * Closes the shown menu. A cinematic shot with {@code return-ticks} flies the camera back to the eye first; then
     * {@code after} runs (the caller's client restore: the hidden hotbar must stay hidden while the camera is away,
     * because a non-player camera still draws the local player's hands). Returns whether {@code after} was deferred.
     */
    boolean closeLater(Player player, Runnable after) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player) return false;
        views.remove(player.getUniqueId());
        Shot shot = view.shot;
        boolean flies = after != null && shot != null && shot.owner == view && shot.config.returnTicks() > 0;
        if (player.isOnline() && after != null && !flies && view.anim != null && view.anim.exit(() -> release(view, after))) {
            leaving.put(player.getUniqueId(), new Leaving(view, after));
            return true;
        }
        riding.remove(player.getUniqueId());
        if (!player.isOnline()) { destroy(view); return false; }
        if (flies) {
            fly(view, shot, after);
            return true;
        }
        if (view.overlay && (shot == null || shot.owner != view)) { destroy(view); return false; }
        try { send(player, new WrapperPlayServerCamera(player.getEntityId())); }
        finally { destroy(view); }
        return false;
    }

    /** Whether a closed menu is still leaving the player's screen: a return flight or an exit motion. */
    boolean leaving(Player player) {
        return returning.containsKey(player.getUniqueId()) || leaving.containsKey(player.getUniqueId());
    }

    /** Ends a return flight at once (a new menu or calibration is about to begin for the player). */
    void settle(Player player) {
        Shot shot = returning.get(player.getUniqueId());
        if (shot != null) finish(shot);
        Leaving left = leaving.get(player.getUniqueId());
        if (left != null) left.view.anim.finish();
    }

    /** The exit motion is over: camera back to the player, displays gone, then the caller's client restore. */
    private void release(View view, Runnable after) {
        UUID id = view.player.getUniqueId();
        Leaving left = leaving.get(id);
        if (left != null && left.view == view) leaving.remove(id);
        riding.remove(id);
        try {
            if (view.player.isOnline() && (!view.overlay || view.shot != null && view.shot.owner == view))
                send(view.player, new WrapperPlayServerCamera(view.player.getEntityId()));
        }
        finally { destroy(view); }
        after.run();
    }

    /** Starts {@code bound} on the player's open menu; false when none is shown. */
    boolean animate(Player player, Animations.Bound bound) {
        View view = views.get(player.getUniqueId());
        if (view == null || view.player != player || view.anim == null) return false;
        view.anim.start(bound);
        return true;
    }
    boolean stopAnimation(Player player, String track) {
        View view = views.get(player.getUniqueId());
        return view != null && view.player == player && view.anim != null && view.anim.stop(track);
    }

    /** Ends every return flight at once (reload, plugin disable). */
    void settleAll() {
        for (Shot shot : List.copyOf(returning.values())) finish(shot);
        for (Leaving left : List.copyOf(leaving.values())) left.view.anim.finish();
    }

    /** A mod scene ends only once its displays are gone, so none of them ever reaches the world renderer. */
    private void destroy(View view) {
        if (view.anim != null) view.anim.cancel();
        Shot shot = view.shot;
        boolean ends = shot != null && shot.owner == view;
        if (ends && shot.task != null) shot.task.cancel();
        if (ends) unstage(shot);
        if (ends) standDown(shot);
        if (!view.player.isOnline()) return;
        send(view.player, new WrapperPlayServerDestroyEntities(view.all()));
        if (view.overlay) send(view.player, ClientMods.end(view.serial));
        if (ends) send(view.player, new WrapperPlayServerDestroyEntities(shot.camera, shot.stand, shot.backdrop, shot.veil));
        if (ends) pushable(shot);
    }

    /**
     * Mannequins are pushable living entities, and the client pushes its own player out of any it overlaps: the camera
     * leaving the eye and the stand-in at the feet used to shove the viewer 0.3–0.7 blocks per opening. A team with
     * collision rule NEVER, sent to the viewer only, turns that off for both.
     */
    private void unpushable(Shot shot) {
        shot.teamed = true;
        send(shot.player, new WrapperPlayServerTeams(shot.team, WrapperPlayServerTeams.TeamMode.CREATE,
            new WrapperPlayServerTeams.ScoreBoardTeamInfo(Component.empty(), Component.empty(), Component.empty(),
                WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.NEVER,
                NamedTextColor.WHITE, WrapperPlayServerTeams.OptionData.NONE),
            List.of(shot.cameraId.toString(), shot.standId.toString())));
    }
    private void pushable(Shot shot) {
        if (!shot.teamed || !shot.player.isOnline()) return;
        shot.teamed = false;
        send(shot.player, new WrapperPlayServerTeams(shot.team, WrapperPlayServerTeams.TeamMode.REMOVE,
            java.util.Optional.<WrapperPlayServerTeams.ScoreBoardTeamInfo>empty()));
    }

    /**
     * A {@code cinematic:} page: instead of the rig at the eye, a private invisible Mannequin carries the camera. Its eye height equals
     * the viewer's (same Avatar pose), so vanilla's camera eye-height easing never moves the view, and as a living
     * entity it plays teleports back through the client's buffered stepped interpolation and its head (the view yaw)
     * through head lerping, both tick-aligned. A Display would interpolate too, but its eye height is 0 and the camera
     * would sink 1.62 blocks on open and rise on close. It starts exactly at the eye, flies out in front of the player
     * and turns round to face them. A non-player camera never draws the local player, so a second client-only Mannequin
     * with the viewer's skin and equipment stands in. The menu displays ride the camera, spawn once it has arrived and
     * slide in from the right. Later cinematic pages of the session reuse the shot.
     */
    private void cinematic(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode,
                           Set<Integer> hidden, Layouts.Cinematic config, Calibration.Mapping mapping) {
        View previous = views.get(player.getUniqueId());
        View view = new View(player, prepared, mode, false, null);
        views.put(player.getUniqueId(), view);
        try {
            view.away = away(prepared, mapping, WIDEST_HALF_VIEW, config.slide());
            Shot shot = shot(player, previous, config);
            shot.owner = view;
            view.shot = shot;
            view.body = shot.body;
            view.anchor = Camera.of(new Look(shot.end.yaw, shot.end.pitch)).offset(shot.camBody.riderAboveEye());
            view.variables = variables;
            view.hiddenSet = Set.copyOf(hidden);
            if (shot.task == null) start(shot);
            else if (!shot.flying) arrive(view, shot);
            else view.pending = true;
        } catch (RuntimeException error) {
            close(player);
            if (previous != null && previous != view) destroy(previous);
            throw error;
        }
        if (previous != null) destroy(previous);
    }

    /** The shot a cinematic page continues (a page change, or the mod appearing or leaving), else a new one. */
    private Shot shot(Player player, View previous, Layouts.Cinematic config) {
        if (previous != null && previous.player == player && previous.shot != null) return previous.shot;
        Body pose = previous != null && previous.player == player ? previous.body : body.apply(player);
        if (!Double.isFinite(pose.height) || !Double.isFinite(pose.eye) || pose.height <= 0 || pose.eye <= 0)
            pose = Body.standing(1);
        return new Shot(player, config, pose);
    }

    /**
     * A {@code cinematic:} page for a viewer with the client mod: the same shot (camera flight, stand-in, return), but the
     * mod draws the menu. The scene is announced at once, so the mod hides the HUD and the hand during the flight; its
     * displays spawn when the camera arrives, riding the viewer like any mod scene, and the whole menu slides in from the
     * right through the animator ({@link #reveal}).
     */
    private void cinematicScene(Player player, List<Prepared> prepared, UnaryOperator<String> variables, RenderMode mode,
                                Set<Integer> hidden, Layouts.Cinematic config, ClientMods.Screen screen,
                                Calibration.Mapping mapping) {
        if (mode != RenderMode.ENHANCED) throw new IllegalArgumentException(Messages.tr("display-renderer.001"));
        View previous = views.get(player.getUniqueId());
        View view = new View(player, prepared, mode, true, null);
        views.put(player.getUniqueId(), view);
        try {
            Shot shot = shot(player, previous, config);
            shot.owner = view;
            view.shot = shot;
            view.body = shot.body;
            view.anchor = new org.joml.Vector3d();
            view.variables = variables;
            view.hiddenSet = Set.copyOf(hidden);
            view.screen = screen;
            view.mapping = mapping;
            send(player, ClientMods.show(view.serial, screen, view.ids));
            if (shot.task == null) start(shot);
            else if (!shot.flying) reveal(view);
            else view.pending = true;
        } catch (RuntimeException error) {
            close(player);
            if (previous != null && previous != view) destroy(previous);
            throw error;
        }
        if (previous != null) destroy(previous);
    }

    /** The camera of a mod scene has arrived: its displays spawn and the whole menu slides in from the right. */
    private void reveal(View view) {
        view.pending = false;
        Player player = view.player;
        var config = view.shot.config;
        var variables = view.variables;
        if (view.mapping != null) {
            double halfView = view.screen.width() / 2.0 / view.mapping.sx();
            double dx = away(view.prepared, view.mapping, halfView, config.slide()) * view.mapping.sx();
            view.anim = animator.begin(view, view.mapping, variables);
            view.anim.open(new Animations.Plan(new Animations.Transition("cinematic",
                new Animations.Phase(config.slideTicks(), Animations.Easing.EASE_OUT, dx, 0, 1, 1, 1),
                new Animations.Phase(Math.max(1, config.slideTicks() * 2 / 3), Animations.Easing.EASE_IN, dx, 0, 1, 1, 1)),
                List.of()), true);
        }
        var spawn = liveBody(player).attachment(player.getEyeLocation());
        for (int i = 0; i < view.prepared.size(); i++) {
            Prepared p = choose(view.base.get(i), variables);
            view.prepared.set(i, p);
            int id = view.ids[i];
            view.types[i] = type(p.visual);
            var data = metadata(p, variables, view.mode, view.anchor, images);
            if (view.hiddenSet.contains(i)) {
                view.hidden[i] = true;
                var blank = empty(p.visual);
                data.removeIf(d -> blank.stream().anyMatch(e -> e.getIndex() == d.getIndex()));
                data.addAll(blank);
            } else {
                view.texts[i] = changing(p.visual, variables);
                if (view.anim != null) data = view.anim.initial(i, data);
            }
            send(player, new WrapperPlayServerSpawnEntity(id, UUID.randomUUID(), view.types[i], spawn, 0, 0, new Vector3d(0, 0, 0)));
            merge(view.state[i] = new LinkedHashMap<>(), data);
            send(player, new WrapperPlayServerEntityMetadata(id, data));
        }
        int[] mounted = view.mounted();
        riding.put(player.getUniqueId(), new Riding(player.getEntityId(), mounted));
        selfMount.accept(player, mounted);
        if (view.anim != null) view.anim.launch();
    }

    private void start(Shot shot) {
        Player player = shot.player;
        shot.owner.pending = true;
        Pose first = shot.start;
        unpushable(shot);
        send(player, new WrapperPlayServerSpawnEntity(shot.camera, shot.cameraId, EntityTypes.MANNEQUIN,
            new Location(first.x, first.y, first.z, first.yaw, first.pitch), first.yaw, 0, new Vector3d(0, 0, 0)));
        List<EntityData<?>> data = new ArrayList<>(List.of(
            new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20),
            new EntityData<>(5, EntityDataTypes.BOOLEAN, true),
            new EntityData<>(18, EntityDataTypes.BOOLEAN, true),
            new EntityData<>(19, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.<Component>empty())));
        if (shot.crouching) data.add(new EntityData<>(6, EntityDataTypes.ENTITY_POSE,
            com.github.retrooper.packetevents.protocol.entity.pose.EntityPose.CROUCHING));
        send(player, new WrapperPlayServerEntityMetadata(shot.camera, data));
        send(player, new WrapperPlayServerEntityHeadLook(shot.camera, first.yaw));
        if (shot.config.fade() == 0) stage(shot);
        showBackdrop(shot);
        showVeil(shot);
        send(player, new WrapperPlayServerSetPassengers(shot.camera, riders(shot, new int[0])));
        send(player, new WrapperPlayServerCamera(shot.camera));
        var plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(DisplayRenderer.class);
        shot.task = org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, () -> step(shot), 1, 1);
    }

    private void place(Shot shot, Pose pose) {
        send(shot.player, new WrapperPlayServerEntityTeleport(shot.camera, new Vector3d(pose.x, pose.y, pose.z),
            pose.yaw, pose.pitch, false));
        send(shot.player, new WrapperPlayServerEntityHeadLook(shot.camera, pose.yaw));
        if (shot.standing && shot.config.lookAtCamera()) look(shot, pose);
    }

    private void step(Shot shot) {
        if (shot.returning) { stepBack(shot); return; }
        View view = shot.owner;
        if (!shot.player.isOnline() || view == null || views.get(shot.player.getUniqueId()) != view) {
            shot.task.cancel();
            return;
        }
        if (shot.config.fade() > 0 && !opening(shot)) return;
        shot.tick++;
        if (shot.flying) {
            Pose pose = shot.out(shot.tick);
            // The stand-in appears once the camera has left its head (skin faces are not culled from inside).
            if (!shot.standing && Shot.move(shot.tick / (double) shot.config.ticks()) > .3) spawnStand(shot);
            place(shot, pose);
            if (shot.tick >= shot.config.ticks()) {
                shot.flying = false;
                if (!shot.standing) spawnStand(shot);
                arrive(view, shot);
                if (shot.queued != null) {
                    shot.glideTo(shot.queued);
                    shot.queued = null;
                }
            }
        } else if (shot.gliding) {
            shot.glide++;
            place(shot, shot.now());
            if (shot.glide >= shot.glideTicks) shot.gliding = false;
        }
        if (view.slideAt == shot.tick) slide(view);
    }

    /** Camera eye: entity position plus the Avatar eye height. */
    private static double[] eye(Shot shot, Pose pose) {
        return new double[]{pose.x, pose.y + shot.camBody.eye, pose.z};
    }

    /**
     * The stand-in turns its head toward the camera, within what a neck allows; a camera going round behind it gets
     * the head back to the front, as nobody looks over their shoulder at it.
     */
    private void look(Shot shot, Pose camera) {
        double[] c = eye(shot, camera);
        double dx = c[0] - shot.standEye[0], dy = c[1] - shot.standEye[1], dz = c[2] - shot.standEye[2];
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        float turn = wrap(yaw - shot.standYaw);
        float away = Math.abs(turn);
        float reach = away <= 70 ? away : away >= 160 ? 0 : 70 * (160 - away) / 90;
        yaw = shot.standYaw + Math.signum(turn) * reach;
        pitch = Math.max(-60, Math.min(60, pitch)) * (away <= 70 ? 1 : reach / 70);
        send(shot.player, new WrapperPlayServerEntityHeadLook(shot.stand, yaw));
        send(shot.player, new WrapperPlayServerEntityRotation(shot.stand, shot.standYaw, pitch, true));
    }

    private static float wrap(float degrees) {
        float d = degrees % 360;
        if (d >= 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }

    private void spawnStand(Shot shot) {
        shot.standing = true;
        Player player = shot.player;
        var feet = player.getLocation();
        var eye = player.getEyeLocation();
        // A set's camera is square to it, and the viewer's own body was turned the same way while the view was black.
        shot.standYaw = shot.turned ? shot.facing : player.getBodyYaw();
        shot.standEye = new double[]{eye.getX(), eye.getY() + shot.lift, eye.getZ()};
        send(player, new WrapperPlayServerSpawnEntity(shot.stand, shot.standId, EntityTypes.MANNEQUIN,
            new Location(feet.getX(), feet.getY() + shot.lift, feet.getZ(), shot.standYaw, eye.getPitch()),
            eye.getYaw(), 0, new Vector3d(0, 0, 0)));
        List<EntityData<?>> data = new ArrayList<>(List.of(
            new EntityData<>(5, EntityDataTypes.BOOLEAN, true),
            new EntityData<>(16, EntityDataTypes.BYTE, (byte) 0x7F),
            new EntityData<>(18, EntityDataTypes.BOOLEAN, true),
            new EntityData<>(19, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.<Component>empty())));
        ItemProfile profile = heads.apply(player.getUniqueId().toString());
        if (profile != null) data.add(new EntityData<>(17, EntityDataTypes.RESOLVABLE_PROFILE, profile));
        send(player, new WrapperPlayServerEntityMetadata(shot.stand, data));
        send(player, new WrapperPlayServerEntityHeadLook(shot.stand, eye.getYaw()));
        dress(shot);
        stands.put(player.getUniqueId(), shot.stand);
        selfMount.accept(player, menuRiders(player.getUniqueId(), player.getEntityId()));
    }

    /** The stand-in is gone (or going): the viewer's own riders go back onto the viewer. */
    private void standDown(Shot shot) {
        Player player = shot.player;
        if (!stands.remove(player.getUniqueId(), shot.stand) || !player.isOnline()) return;
        selfMount.accept(player, menuRiders(player.getUniqueId(), player.getEntityId()));
    }

    /** The stand-in wears the player's equipment, as changed by {@link #dresser}; every slot is sent so a redress also clears. */
    private void dress(Shot shot) {
        Player player = shot.player;
        var gear = player.getEquipment();
        Map<org.bukkit.inventory.EquipmentSlot, org.bukkit.inventory.ItemStack> worn = new java.util.EnumMap<>(org.bukkit.inventory.EquipmentSlot.class);
        worn.put(org.bukkit.inventory.EquipmentSlot.HAND, gear.getItemInMainHand());
        worn.put(org.bukkit.inventory.EquipmentSlot.OFF_HAND, gear.getItemInOffHand());
        worn.put(org.bukkit.inventory.EquipmentSlot.HEAD, gear.getHelmet());
        worn.put(org.bukkit.inventory.EquipmentSlot.CHEST, gear.getChestplate());
        worn.put(org.bukkit.inventory.EquipmentSlot.LEGS, gear.getLeggings());
        worn.put(org.bukkit.inventory.EquipmentSlot.FEET, gear.getBoots());
        dresser.accept(player, worn);
        List<Equipment> equipment = new ArrayList<>();
        BiConsumer<EquipmentSlot, org.bukkit.inventory.EquipmentSlot> put = (slot, from) -> {
            org.bukkit.inventory.ItemStack item = worn.get(from);
            equipment.add(new Equipment(slot, item == null || item.getType().isAir()
                ? com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY
                : io.github.retrooper.packetevents.util.SpigotConversionUtil.fromBukkitItemStack(item)));
        };
        put.accept(EquipmentSlot.MAIN_HAND, org.bukkit.inventory.EquipmentSlot.HAND);
        put.accept(EquipmentSlot.OFF_HAND, org.bukkit.inventory.EquipmentSlot.OFF_HAND);
        put.accept(EquipmentSlot.HELMET, org.bukkit.inventory.EquipmentSlot.HEAD);
        put.accept(EquipmentSlot.CHEST_PLATE, org.bukkit.inventory.EquipmentSlot.CHEST);
        put.accept(EquipmentSlot.LEGGINGS, org.bukkit.inventory.EquipmentSlot.LEGS);
        put.accept(EquipmentSlot.BOOTS, org.bukkit.inventory.EquipmentSlot.FEET);
        send(player, new WrapperPlayServerEntityEquipment(shot.stand, equipment));
    }

    /** The camera stands still: spawn the menu off to the right, riding the camera, and slide it in. */
    private void arrive(View view, Shot shot) {
        if (view.overlay) { reveal(view); return; }
        view.pending = false;
        Player player = view.player;
        Pose end = shot.end;
        var spawn = new Location(end.x, end.y + shot.camBody.height, end.z, 0, 0);
        var variables = view.variables;
        var hidden = view.hiddenSet;
        for (int i = 0; i < view.prepared.size(); i++) {
            Prepared p = choose(view.base.get(i), variables);
            view.prepared.set(i, p);
            int id = view.ids[i];
            EntityType type = type(p.visual);
            send(player, new WrapperPlayServerSpawnEntity(id, UUID.randomUUID(), type, spawn, 0, 0, new Vector3d(0, 0, 0)));
            var data = metadata(p, variables, view.mode, view.anchor, images);
            if (hidden.contains(i)) {
                view.hidden[i] = true;
                var blank = empty(p.visual);
                data.removeIf(d -> blank.stream().anyMatch(e -> e.getIndex() == d.getIndex()));
                data.addAll(blank);
            } else view.texts[i] = changing(p.visual, variables);
            data.removeIf(d -> d.getIndex() == 11);
            data.add(new EntityData<>(11, EntityDataTypes.VECTOR3F, aside(view, p)));
            view.types[i] = type;
            merge(view.state[i] = new LinkedHashMap<>(), data);
            send(player, new WrapperPlayServerEntityMetadata(id, data));
        }
        send(player, new WrapperPlayServerSetPassengers(shot.camera, riders(shot, view.ids)));
        // The camera's buffered interpolation still finishes the last few ticks of the flight.
        view.slideAt = shot.tick + 4;
    }

    /** What rides the camera: the menu's displays, and the backdrop and the veil when the page has them. */
    private static int[] riders(Shot shot, int[] ids) {
        int[] riders = Arrays.copyOf(ids, ids.length + 2);
        int n = ids.length;
        if (shot.config.backdrop() != 0) riders[n++] = shot.backdrop;
        if (shot.config.fade() > 0) riders[n++] = shot.veil;
        return Arrays.copyOf(riders, n);
    }

    /** Half the backdrop per block of its depth: the widest view's, with room for FOV effects (sprinting). */
    static final double BACKDROP_HALF_WIDTH = WIDEST_HALF_VIEW * 1.2, BACKDROP_HALF_HEIGHT = Math.tan(Math.toRadians(55)) * 1.2;
    /** Blocks between the farthest subject and the backdrop. */
    static final double BACKDROP_GAP = .8;

    /**
     * Camera-forward depth of the backdrop: behind the subject of every framing (it stands {@code distance} ahead of
     * the camera whatever the orbit, and nearer during the flights and glides), so it never moves.
     */
    static double backdropDepth(Layouts.Cinematic config) {
        double depth = config.distance() + config.subjectRadius();
        for (Layouts.Framing f : config.shots().values()) depth = Math.max(depth, f.distance() + f.subjectRadius());
        return depth + BACKDROP_GAP;
    }

    /**
     * Translation and scale of the backdrop riding the camera ({@code anchor}: its passenger point, billboard frame),
     * centred {@code depth} ahead of the eye. A plane is 1x10 text pixels from its origin.
     */
    static Vector3f[] backdrop(double depth, org.joml.Vector3d anchor) { return backdrop(depth, 1, anchor); }
    /** {@link #backdrop}, {@code grow} times as wide and high. */
    static Vector3f[] backdrop(double depth, double grow, org.joml.Vector3d anchor) {
        double w = depth * BACKDROP_HALF_WIDTH * grow, h = depth * BACKDROP_HALF_HEIGHT * grow;
        return new Vector3f[]{new Vector3f((float) (-w - anchor.x), (float) (-h - anchor.y), (float) (-depth - anchor.z)),
            new Vector3f((float) (w / (Transforms.TEXT_PIXEL / 2)), (float) (h / .125), 1)};
    }

    /**
     * The backdrop goes up as the camera leaves the eye, riding it whole: the world past it never shows, whichever way
     * the camera turns. Placed for the page's pitch; the flight's other pitches shift it by a few hundredths of a block.
     */
    private void showBackdrop(Shot shot) {
        if (shot.config.backdrop() == 0) return;
        Player player = shot.player;
        Pose first = shot.start;
        send(player, new WrapperPlayServerSpawnEntity(shot.backdrop, UUID.randomUUID(), EntityTypes.TEXT_DISPLAY,
            new Location(first.x, first.y + shot.camBody.height, first.z, 0, 0), 0, 0, new Vector3d(0, 0, 0)));
        var anchor = Camera.of(new Look(shot.end.yaw, shot.end.pitch)).offset(shot.camBody.riderAboveEye());
        var at = backdrop(backdropDepth(shot.config), anchor);
        send(player, new WrapperPlayServerEntityMetadata(shot.backdrop, List.of(
            new EntityData<>(11, EntityDataTypes.VECTOR3F, at[0]),
            new EntityData<>(12, EntityDataTypes.VECTOR3F, at[1]),
            new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
            new EntityData<>(16, EntityDataTypes.INT, FULL_LIGHT),
            new EntityData<>(18, EntityDataTypes.FLOAT, 0f),
            new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, PANEL),
            new EntityData<>(24, EntityDataTypes.INT, 8192),
            new EntityData<>(25, EntityDataTypes.INT, shot.config.backdrop()))));
    }

    /** Camera-forward depth of the veil: nearer than anything the camera frames, well past the near plane. */
    static final double VEIL_DEPTH = .25;
    /** How much wider and higher than the widest view the veil is: the rider point moves a little with the pitch. */
    static final double VEIL_GROW = 3;
    /** Ticks between the veil spawning and its first fade, so the client interpolates it. */
    static final int VEIL_DELAY = 2;
    static final int BLACK = 0xFF000000;

    /** Translation and scale of the veil riding the camera at {@code pitch}. */
    private static Vector3f[] veilAt(Shot shot, float pitch) {
        var anchor = Camera.of(new Look(0, pitch)).offset(shot.camBody.riderAboveEye());
        return backdrop(VEIL_DEPTH, VEIL_GROW, anchor);
    }

    /** {@code fade}: a clear black wall right in front of the camera, for the blackouts. */
    private void showVeil(Shot shot) {
        if (shot.config.fade() == 0) return;
        Pose first = shot.start;
        send(shot.player, new WrapperPlayServerSpawnEntity(shot.veil, UUID.randomUUID(), EntityTypes.TEXT_DISPLAY,
            new Location(first.x, first.y + shot.camBody.height, first.z, 0, 0), 0, 0, new Vector3d(0, 0, 0)));
        var at = veilAt(shot, first.pitch);
        send(shot.player, new WrapperPlayServerEntityMetadata(shot.veil, List.of(
            new EntityData<>(11, EntityDataTypes.VECTOR3F, at[0]),
            new EntityData<>(12, EntityDataTypes.VECTOR3F, at[1]),
            new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
            new EntityData<>(16, EntityDataTypes.INT, FULL_LIGHT),
            new EntityData<>(18, EntityDataTypes.FLOAT, 0f),
            new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, PANEL),
            new EntityData<>(24, EntityDataTypes.INT, 8192),
            new EntityData<>(25, EntityDataTypes.INT, 0))));
    }

    /** The veil fades to {@code color} over the page's {@code fade} ticks (client interpolation). */
    private void veil(Shot shot, int color) {
        send(shot.player, new WrapperPlayServerEntityMetadata(shot.veil, List.of(
            new EntityData<>(8, EntityDataTypes.INT, 0),
            new EntityData<>(9, EntityDataTypes.INT, shot.config.fade()),
            new EntityData<>(25, EntityDataTypes.INT, color))));
    }

    /**
     * The blackout before the opening flight: the veil darkens, the set goes up while it is black, then it clears as
     * the camera leaves. False until the flight may start.
     */
    private boolean opening(Shot shot) {
        int black = VEIL_DELAY + shot.config.fade() + 1;
        if (shot.dawn > black + TURN_TICKS) return true;
        shot.dawn++;
        if (shot.dawn == VEIL_DELAY) veil(shot, BLACK);
        else if (shot.dawn == black) {
            stage(shot);
            if (shot.config.set() != null) {
                shot.turned = true;
                turnBody(shot, shot.bodyYaw, shot.facing, shot.start.pitch);
            }
        } else if (shot.dawn == black + TURN_TICKS) {
            if (shot.turned) rotate(shot, shot.facing, shot.start.pitch);
            veil(shot, 0);
            return true;
        }
        return false;
    }

    /** Client ticks the body needs between the two turns of {@link #turnBody}; the camera's interpolation after a jump. */
    static final int TURN_TICKS = 2, SETTLE_TICKS = 3;

    /**
     * Turns the viewer's own client body from {@code from} to exactly {@code to}, for riders that follow it (a
     * backpack): standing still, vanilla keeps the body where it is until the view turns past the body's limit, then
     * holds it at that limit behind the view. So the view first turns the limit past {@code to}, which pulls the body
     * onto it; {@link #rotate} afterwards (a tick or more later) turns the view back within the limit.
     */
    private void turnBody(Shot shot, float from, float to, float pitch) {
        float off = wrap(to - from);
        if (off == 0) return;
        float limit = shot.player.isBlocking() ? 15 : 50;
        rotate(shot, to + Math.signum(off) * limit, pitch);
    }

    private void rotate(Shot shot, float yaw, float pitch) {
        send(shot.player, new WrapperPlayServerPlayerRotation(yaw, pitch));
    }

    /**
     * The blackout once the camera is back at the eye: the veil darkens, the world comes back while it is black, then
     * it clears. True when the camera may go back to the player.
     */
    private boolean dusk(Shot shot) {
        int fade = shot.config.fade();
        int black = fade + 2, back = shot.turned ? black + TURN_TICKS + SETTLE_TICKS : black;
        shot.dusk++;
        if (shot.dusk == 1) veil(shot, BLACK);
        else if (shot.dusk == black) {
            unstage(shot);
            if (shot.turned) turnBody(shot, shot.facing, shot.bodyYaw, shot.start.pitch);
        } else if (shot.dusk == black + TURN_TICKS && shot.turned) {
            // The viewer faces the way they did before the shot again, and the camera, still at their eye, with them.
            shot.turned = false;
            rotate(shot, shot.start.yaw, shot.start.pitch);
            Pose eye = shot.home();
            place(shot, new Pose(eye.x, eye.y, eye.z, shot.start.yaw, shot.start.pitch));
        }
        if (shot.dusk == back + 1) veil(shot, 0);
        return shot.dusk >= back + fade + 2;
    }

    /** Translation that puts the visual {@link View#away} camera-plane units to the right of its place. */
    private static Vector3f aside(View view, Prepared p) {
        var target = translation(p, view.mode, view.anchor);
        float scale = view.mode == RenderMode.ENHANCED ? MENU_GAIN : 1;
        double shift = view.away * (view.mode == RenderMode.ENHANCED ? 1 : p.depth);
        return new Vector3f((float) (target.x + scale * shift), target.y, target.z);
    }

    /**
     * Camera-plane units the menu moves right to wait wholly off a view {@code halfView} plane units wide (its left
     * edge past the right edge of the screen), never less than {@code slide}.
     */
    static double away(List<Prepared> prepared, Calibration.Mapping mapping, double halfView, double slide) {
        double left = Double.POSITIVE_INFINITY;
        for (Prepared p : prepared) left = Math.min(left, p.visual.x() - p.visual.width() / 2);
        if (left == Double.POSITIVE_INFINITY) return slide;
        return Math.max(slide, halfView + (mapping.ox() - left + OFFSCREEN_MARGIN) / mapping.sx());
    }

    /** Top-level nodes enter top to bottom, {@code stagger} ticks apart. */
    private void slide(View view) {
        var config = view.shot.config;
        Map<String, Double> tops = new HashMap<>();
        for (Prepared p : view.prepared)
            tops.merge(group(p.visual), p.visual.y() - p.visual.height() / 2, Math::min);
        List<String> order = tops.entrySet().stream().sorted(Map.Entry.comparingByValue()).map(Map.Entry::getKey).toList();
        for (int i = 0; i < view.prepared.size(); i++) {
            Prepared p = view.prepared.get(i);
            int delay = config.stagger() * order.indexOf(group(p.visual));
            var data = List.<EntityData<?>>of(
                new EntityData<>(8, EntityDataTypes.INT, delay),
                new EntityData<>(9, EntityDataTypes.INT, config.slideTicks()),
                new EntityData<>(11, EntityDataTypes.VECTOR3F, translation(p, view.mode, view.anchor)));
            merge(view.state[i], data);
            send(view.player, new WrapperPlayServerEntityMetadata(view.ids[i], data));
        }
    }

    private static String group(Layouts.Visual v) {
        int slash = v.id().indexOf('/');
        return slash < 0 ? v.id() : v.id().substring(0, slash);
    }

    /** Menu slides out to the right while the camera flies back to the eye (the reverse turn). */
    private void fly(View view, Shot shot, Runnable after) {
        shot.owner = null;
        shot.after = after;
        shot.leftovers = view.all();
        shot.scene = view.overlay ? view : null;
        shot.from = shot.now();
        shot.flying = false;
        shot.gliding = false;
        shot.queued = null;
        shot.returning = true;
        shot.back = 0;
        Pose target = shot.home();
        float turn = wrap(target.yaw - shot.from.yaw);
        // Facing the viewer, back the way it came: the outward turn was +180, so return through negative yaw. A camera
        // behind the viewer already faces their way and only moves in.
        if (turn > 170) turn -= 360;
        shot.turnBack = turn;
        if (view.overlay) { if (!view.pending && view.anim != null) view.anim.exit(() -> {}); }
        else if (!view.pending) for (int i = 0; i < view.prepared.size(); i++) {
            var data = List.<EntityData<?>>of(
                new EntityData<>(8, EntityDataTypes.INT, 0),
                new EntityData<>(9, EntityDataTypes.INT, Math.max(1, shot.config.slideTicks() * 2 / 3)),
                new EntityData<>(11, EntityDataTypes.VECTOR3F, aside(view, view.prepared.get(i))));
            merge(view.state[i], data);
            send(view.player, new WrapperPlayServerEntityMetadata(view.ids[i], data));
        }
        returning.put(view.player.getUniqueId(), shot);
    }

    private void stepBack(Shot shot) {
        if (!shot.player.isOnline() || shot.player.getWorld() != shot.world) { finish(shot); return; }
        shot.back++;
        int ticks = shot.config.returnTicks();
        double t = Math.min(1, shot.back / (double) ticks);
        Pose pose = Shot.between(shot.from, shot.home(), t, shot.turnBack);
        // The stand-in leaves before the camera reaches its head.
        if (shot.standing && Shot.move(t) > .75) {
            shot.standing = false;
            send(shot.player, new WrapperPlayServerDestroyEntities(shot.stand));
            standDown(shot);
        }
        // The veil, still clear, moves to the pitch the camera lands at; moving it while it fades would sweep it.
        if (shot.back == ticks + 1 && shot.config.fade() > 0) {
            var at = veilAt(shot, shot.home().pitch);
            send(shot.player, new WrapperPlayServerEntityMetadata(shot.veil, List.of(
                new EntityData<>(8, EntityDataTypes.INT, 0), new EntityData<>(9, EntityDataTypes.INT, 0),
                new EntityData<>(11, EntityDataTypes.VECTOR3F, at[0]), new EntityData<>(12, EntityDataTypes.VECTOR3F, at[1]))));
        }
        // A few more ticks of the final pose let the buffered interpolation land before the camera switches back.
        if (shot.back > ticks + 4 && shot.config.fade() > 0) { if (dusk(shot)) finish(shot); return; }
        place(shot, pose);
        if (shot.back >= ticks + 4 && shot.config.fade() == 0) finish(shot);
    }

    private void finish(Shot shot) {
        if (shot.task != null) shot.task.cancel();
        returning.remove(shot.player.getUniqueId(), shot);
        Runnable after = shot.after;
        shot.after = null;
        View scene = shot.scene;
        shot.scene = null;
        if (scene != null && scene.anim != null) scene.anim.cancel();
        try {
            unstage(shot);
            standDown(shot);
            if (shot.player.isOnline()) {
                send(shot.player, new WrapperPlayServerCamera(shot.player.getEntityId()));
                int[] leftovers = shot.leftovers == null ? new int[0] : shot.leftovers;
                int[] all = Arrays.copyOf(leftovers, leftovers.length + 4);
                all[leftovers.length] = shot.camera;
                all[leftovers.length + 1] = shot.stand;
                all[leftovers.length + 2] = shot.backdrop;
                all[leftovers.length + 3] = shot.veil;
                send(shot.player, new WrapperPlayServerDestroyEntities(all));
                pushable(shot);
                if (scene != null) send(shot.player, ClientMods.end(scene.serial));
            }
        } finally {
            if (after != null) after.run();
        }
    }

    /** Camera entity position (feet) and view angles. */
    record Pose(double x, double y, double z, float yaw, float pitch) {}

    private static final class Shot {
        final Player player;
        final org.bukkit.World world;
        final Layouts.Cinematic config;
        final Body body;
        /** The camera Mannequin's Avatar pose: standing, or crouching when the viewer opened crouched. */
        final boolean crouching;
        final Body camBody;
        final int camera = IDS.decrementAndGet(), stand = IDS.decrementAndGet(), backdrop = IDS.decrementAndGet(),
            veil = IDS.decrementAndGet();
        final UUID cameraId = UUID.randomUUID(), standId = UUID.randomUUID();
        /** The viewer-only team that keeps both Mannequins from pushing the viewer (see {@link #unpushable}). */
        final String team = "lumamenu" + (-camera);
        boolean teamed;
        /** Ticks into the blackout before the opening flight ({@link #opening}) and after the return ({@link #dusk}). */
        int dawn, dusk;
        final Pose start;
        /** The way the framings face from: the opening yaw, or with a set the nearest quarter turn, square to its walls. */
        final float facing;
        /** The viewer's body yaw when the shot began, and whether it is turned to {@link #facing} meanwhile. */
        final float bodyYaw;
        boolean turned;
        /** Where the camera frames the subject from ({@link #framing}); a new shot glides there round the viewer from {@link #glideFrom}. */
        Pose end;
        Layouts.Framing framing, glideFrom, queued;
        /** The viewer's feet when the shot began: where the stand-in stands. */
        final double[] feet;
        /** How far the stand-in and every framing stand above the feet: onto the floor of a set ({@link #standLift}). */
        final double lift;
        int glide, glideTicks;
        boolean gliding, staged;
        View owner;
        /** The mod scene still drawn while the camera flies back; it ends with the shot. */
        View scene;
        org.bukkit.scheduler.BukkitTask task;
        int tick, back;
        boolean flying = true, standing, returning;
        float standYaw, turnBack;
        double[] standEye;
        Pose from;
        int[] leftovers;
        Runnable after;

        Shot(Player player, Layouts.Cinematic config, Body body) {
            this.player = player;
            this.config = config;
            this.body = body;
            world = player.getWorld();
            crouching = body.height < 1.65;
            camBody = crouching ? new Body(1.5f, 1.27f) : Body.standing(1);
            var eye = player.getEyeLocation();
            var at = player.getLocation();
            feet = new double[]{at.getX(), at.getY(), at.getZ()};
            lift = config.set() == null ? 0 : standLift(feet[1]);
            start = new Pose(eye.getX(), eye.getY() - camBody.eye, eye.getZ(), eye.getYaw(), eye.getPitch());
            facing = config.set() == null ? start.yaw : square(start.yaw);
            bodyYaw = player.getBodyYaw();
            framing = config.framing(null);
            end = aim(framing);
        }

        /**
         * The camera pose for {@code f}: ahead of the opening eye turned {@code orbit} degrees round it, facing it, at
         * the page's pitch, raised by {@link #lift}. The yaw is not wrapped, so a glide and the return flight know which way round it went.
         */
        Pose aim(Layouts.Framing f) {
            float facing = (float) (this.facing + f.orbit());
            double yaw = Math.toRadians(facing);
            double fx = -Math.sin(yaw), fz = Math.cos(yaw);
            // Facing back, the camera's right is the player's left.
            double rx = Math.cos(yaw), rz = Math.sin(yaw);
            return new Pose(start.x + fx * f.distance() + rx * f.side(), start.y + lift + f.height(),
                start.z + fz * f.distance() + rz * f.side(), facing + 180,
                (float) Math.max(-90, Math.min(90, config.pitch())));
        }

        /** Starts gliding from where the camera is to {@code f}: half a turn round the viewer takes twice as long. */
        void glideTo(Layouts.Framing f) {
            glideFrom = gliding ? current() : framing;
            framing = f;
            end = aim(f);
            glide = 0;
            glideTicks = 12 + (int) Math.round(12 * Math.min(1, Math.abs(f.orbit() - glideFrom.orbit()) / 180));
            gliding = true;
        }

        /** The framing the camera is at mid-glide. */
        private Layouts.Framing current() {
            return framing.from(glideFrom, move(Math.min(1, glide / (double) glideTicks)));
        }

        /** The camera {@code k} ticks into the glide: the framing eases over, so the camera arcs round the viewer. */
        Pose gliding(int k) {
            return aim(framing.from(glideFrom, move(Math.min(1, k / (double) glideTicks))));
        }

        /** Where the camera is this tick. */
        Pose now() {
            if (flying) return out(tick);
            if (gliding) return gliding(glide);
            return end;
        }

        /** Where the camera hands back to the viewer: their eye now. */
        Pose home() {
            var eye = player.getEyeLocation();
            return new Pose(eye.getX(), eye.getY() - camBody.eye, eye.getZ(), eye.getYaw(), eye.getPitch());
        }

        /** The opening flight to the page's own framing; it turns 180 degrees plus the page's orbit. */
        Pose out(int tick) {
            Pose to = aim(config.framing(null));
            return between(start, to, Math.min(1, tick / (double) config.ticks()), to.yaw - start.yaw);
        }

        static double move(double t) { return -(Math.cos(Math.PI * t) - 1) / 2; }

        /** Eased path with a small rise mid-flight; the turn starts slower than the move. */
        static Pose between(Pose a, Pose b, double t, float turnDegrees) {
            double move = move(t);
            double turn = t < .5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
            double rise = .35 * Math.sin(Math.PI * t);
            return new Pose(a.x + (b.x - a.x) * move, a.y + (b.y - a.y) * move + rise, a.z + (b.z - a.z) * move,
                (float) (a.yaw + turnDegrees * turn), (float) (a.pitch + (b.pitch - a.pitch) * turn));
        }
    }
    boolean active(UUID player) { return views.containsKey(player); }
    private void send(Player player, PacketWrapper<?> packet) { sender.accept(player, packet); }

    /**
     * Every display rides the viewer, so it sits at the shared passenger point {@code anchor} (billboard frame).
     * The billboard offset of the former per-display view-ray anchor moves into the translation; enhanced mode carries
     * the offset in the {@link #MENU_GAIN}/{@link #MENU_LIFT} band.
     */
    static Vector3f translation(Prepared p, RenderMode mode, org.joml.Vector3d anchor) {
        boolean enhanced = mode == RenderMode.ENHANCED;
        double gain = enhanced ? MENU_GAIN : 1, lift = enhanced ? MENU_LIFT : 0;
        return new Vector3f((float) (gain * (p.side + p.tx) - anchor.x),
            (float) (gain * (p.up + p.ty) - anchor.y), (float) (gain * (p.tz - p.depth) - lift - anchor.z));
    }

    /** A variable-built image: the named catalog image fitted into the authored box, or nothing when unknown. */
    record Dynamic(Vector3f scale, ItemStack stack) {}
    static Dynamic image(Prepared p, UnaryOperator<String> variables, RenderMode mode, ImageCatalog catalog) {
        float scale = mode == RenderMode.ENHANCED ? MENU_GAIN : 1;
        var v = p.visual;
        var image = catalog.find(variables.apply(v.source()));
        if (image == null || image.glyph()) return new Dynamic(new Vector3f(p.sx * scale, p.sy * scale, p.sz * scale), ItemStack.EMPTY);
        double fx = 1, fy = 1;
        if (v.width() / v.height() > image.aspect()) fx = v.height() * image.aspect() / v.width();
        else fy = v.width() / image.aspect() / v.height();
        return new Dynamic(new Vector3f((float) (p.sx * fx) * scale, (float) (p.sy * fy) * scale, p.sz * scale),
            planeStack(image.model(), color(v, variables)));
    }
    /**
     * A variable glyph image: compiled as {@link ImageCatalog#UNIT}, its glyph (centred like the unit, see
     * {@link ImageCatalog#FONT}) is scaled down to that rectangle and fitted into the box; unknown names show nothing.
     */
    record DynamicGlyph(Vector3f scale, Component text) {}
    static DynamicGlyph glyph(Prepared p, UnaryOperator<String> variables, RenderMode mode, ImageCatalog catalog) {
        float scale = mode == RenderMode.ENHANCED ? MENU_GAIN : 1;
        var v = p.visual;
        var image = picture(v, variables, catalog);
        if (image == null)
            return new DynamicGlyph(new Vector3f(p.sx * scale, p.sy * scale, p.sz * scale), Component.empty());
        double fx = 1, fy = 1;
        if (v.width() / v.height() > image.aspect()) fx = v.height() * image.aspect() / v.width();
        else fy = v.width() / image.aspect() / v.height();
        var unit = ImageCatalog.UNIT;
        fx *= (unit.right() - unit.left()) / (2.0 * image.width());
        fy *= (unit.top() - unit.bottom()) / (2.0 * image.height());
        int color = color(v, variables);
        return new DynamicGlyph(new Vector3f((float) (p.sx * fx) * scale, (float) (p.sy * fy) * scale, p.sz * scale),
            Component.text(image.characters()).font(ImageCatalog.FONT).color(TextColor.color(color)));
    }
    static ItemStack planeStack(String model, int color) {
        return ItemStack.builder().type(ItemTypes.PAPER).amount(1)
            .component(ComponentTypes.ITEM_MODEL, new ItemModel(new ResourceLocation(model)))
            .component(ComponentTypes.CUSTOM_MODEL_DATA_LISTS,
                new ItemCustomModelData(List.of(), List.of(), List.of(), List.of(new Color(color))))
            .build();
    }

    private List<EntityData<?>> metadata(Prepared p, UnaryOperator<String> variables, RenderMode mode,
                                                org.joml.Vector3d anchor, ImageCatalog catalog) {
        boolean enhanced = mode == RenderMode.ENHANCED;
        float scale = enhanced ? MENU_GAIN : 1;
        CraftEngineImages.Glyph glyph = p.visual.glyph();
        Vector3f translation = translation(p, mode, anchor);
        Dynamic dynamic = dynamicImage(p.visual) ? image(p, variables, mode, catalog) : null;
        DynamicGlyph live = dynamicGlyph(p.visual) ? glyph(p, variables, mode, catalog) : null;
        // A plane spans its local x from 0, so narrowing it keeps the left edge where it was.
        // Display teleport duration and culling width/height stay at vanilla zero for the entire entity lifetime.
        double share = fill(p.visual, variables);
        List<EntityData<?>> data = new ArrayList<>(List.of(
            new EntityData<>(11, EntityDataTypes.VECTOR3F, translation),
            new EntityData<>(12, EntityDataTypes.VECTOR3F, dynamic != null ? dynamic.scale()
                : live != null ? live.scale() : new Vector3f((float) (p.sx * scale * Math.max(share, 1e-4)), p.sy * scale, p.sz * scale)),
            new EntityData<>(13, EntityDataTypes.QUATERNION, new Quaternion4f(p.qx, p.qy, p.qz, p.qw)),
            new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
            new EntityData<>(16, EntityDataTypes.INT, brightness(p, mode)),
            new EntityData<>(18, EntityDataTypes.FLOAT, 0f)));
        Layouts.Visual v = p.visual;
        if (v.inventoryPose()) {
            // ItemDisplay turns the item 180 degrees about Y after our transformation; undo it so the GUI pose faces us.
            var right = new Quaternionf(p.rqx, p.rqy, p.rqz, p.rqw).rotateY((float) Math.PI);
            data.add(new EntityData<>(14, EntityDataTypes.QUATERNION, new Quaternion4f(right.x, right.y, right.z, right.w)));
        } else if (p.rqx != 0 || p.rqy != 0 || p.rqz != 0 || p.rqw != 1)
            data.add(new EntityData<>(14, EntityDataTypes.QUATERNION, new Quaternion4f(p.rqx, p.rqy, p.rqz, p.rqw)));
        switch (v.kind()) {
            case "text" -> {
                data.add(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, content(v, variables)));
                data.add(new EntityData<>(24, EntityDataTypes.INT, p.lineWidth));
                data.add(new EntityData<>(25, EntityDataTypes.INT, 0));
                data.add(new EntityData<>(26, EntityDataTypes.BYTE, (byte) v.text().opacity()));
                data.add(new EntityData<>(27, EntityDataTypes.BYTE, v.text().flags()));
            }
            // One zero-advance character whose opaque background is the whole visual (1x10 text pixels).
            case "plane" -> {
                data.add(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, PANEL));
                data.add(new EntityData<>(24, EntityDataTypes.INT, p.lineWidth));
                data.add(new EntityData<>(25, EntityDataTypes.INT, share <= 0 ? 0 : 0xFF000000 | color(v, variables)));
            }
            case "glyph" -> {
                data.add(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, live != null ? live.text()
                    : glyph == null ? Component.empty() : Component.text(v.content())
                        .font(net.kyori.adventure.key.Key.key(glyph.font())).color(TextColor.color(color(v, variables)))));
                data.add(new EntityData<>(24, EntityDataTypes.INT, p.lineWidth));
                data.add(new EntityData<>(25, EntityDataTypes.INT, 0));
            }
            default -> {
                ItemStack item;
                if (dynamic != null) item = dynamic.stack();
                else if (v.kind().equals("image")) item = planeStack(v.itemModel(), color(v, variables));
                else if (dynamicItem(v)) {
                    String model = catalog.model(variables.apply(v.itemModel()));
                    item = !validItem(model) ? ItemStack.EMPTY
                        : ItemStack.builder().type(ItemTypes.PAPER).amount(1)
                        .component(ComponentTypes.ITEM_MODEL, new ItemModel(new ResourceLocation(model))).build();
                } else {
                    var type = !v.source().startsWith("minecraft:") && !v.itemModel().isEmpty()
                        ? ItemTypes.PAPER : ItemTypes.getByName(v.source());
                    var stack = ItemStack.builder().type(type).amount(1);
                    if (!v.itemModel().isEmpty())
                        stack.component(ComponentTypes.ITEM_MODEL, new ItemModel(new ResourceLocation(v.itemModel())));
                    ItemProfile profile = v.kind().equals("item") && !v.content().isEmpty()
                        ? heads.apply(variables.apply(v.content())) : null;
                    if (profile != null) stack.component(ComponentTypes.PROFILE, profile);
                    item = stack.build();
                }
                if (v.kind().equals("item")) item = tinted(item, tints(v, variables));
                data.add(new EntityData<>(23, EntityDataTypes.ITEMSTACK, item));
                data.add(new EntityData<>(24, EntityDataTypes.BYTE, v.inventoryPose() ? GUI_CONTEXT : NONE_CONTEXT));
            }
        }
        return data;
    }

    /** What a hidden visual shows: no text, no background, no item. */
    private static List<EntityData<?>> empty(Layouts.Visual v) {
        if (!textDisplay(v)) return List.of(new EntityData<>(23, EntityDataTypes.ITEMSTACK, ItemStack.EMPTY));
        return List.of(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, Component.empty()),
            new EntityData<>(25, EntityDataTypes.INT, 0));
    }

    static String expand(String text, Map<String, String> variables) {
        for (var entry : variables.entrySet()) text = text.replace("{" + entry.getKey() + "}", entry.getValue());
        return text;
    }
    private final TextLayout.Cache layouts = new TextLayout.Cache();

    private Component content(Layouts.Visual v, UnaryOperator<String> variables) {
        return layouts.component(variables.apply(v.content()), color(v, variables), v.text(), v.source());
    }

    static final class View {
        final Player player;
        /** Replaced in place by {@link #move}: same visuals in the same order, possibly at new positions. */
        List<Prepared> base;
        /** What each display shows now: {@link #base}, or a twinned visual's glyph (see {@link #choose}). */
        final List<Prepared> prepared;
        final int[] ids;
        final String[] texts;
        final EntityType[] types;
        /** Metadata the client holds for each display, by index: what reconciliation and refreshes diff against. */
        final Map<Integer, EntityData<?>>[] state;
        double drift;
        /** Camera rig: {@code foot} rides the viewer, {@code camera} rides {@code foot}; unused by mod scenes. */
        final int foot, camera;
        final RenderMode mode;
        final boolean[] hidden;
        /** Drawn by the client mod in its GUI pass (see {@link ClientMods}); {@link #serial} names the scene. */
        final boolean overlay;
        final int serial = SERIALS.incrementAndGet();
        org.joml.Vector3d anchor;
        /** Direction the rig was spawned with; a page needing another one gets a new rig. */
        Look look;
        /** Pose the rig was built for; later pages of the session reuse it. */
        Body body;
        /** Playing animations; null for cinematic pages drawn by the rig. */
        Animator.Run anim;
        /** Cinematic pages: the shared shot, and what to spawn once its camera arrives. */
        Shot shot;
        boolean pending;
        UnaryOperator<String> variables;
        Set<Integer> hiddenSet = Set.of();
        int slideAt = -1;
        /** Cinematic mod scenes: the viewer's screen and mapping, kept until the camera arrives. */
        ClientMods.Screen screen;
        Calibration.Mapping mapping;
        /** Cinematic pages without the mod: camera-plane units the menu waits to the right, off any screen. */
        double away;
        /** {@code rig}: the shown view whose camera rig this page keeps, or null for a new rig. */
        @SuppressWarnings("unchecked")
        View(Player player, List<Prepared> prepared, RenderMode mode, boolean overlay, View rig) {
            this.player = player;
            this.base = prepared;
            this.prepared = new ArrayList<>(prepared);
            this.mode = mode;
            this.overlay = overlay;
            foot = rig != null ? rig.foot : IDS.decrementAndGet();
            camera = rig != null ? rig.camera : IDS.decrementAndGet();
            ids = new int[prepared.size()];
            texts = new String[prepared.size()];
            hidden = new boolean[prepared.size()];
            types = new EntityType[prepared.size()];
            state = new Map[prepared.size()];
            for (int i = 0; i < ids.length; i++) ids[i] = IDS.decrementAndGet();
        }
        int[] spawned() {
            if (overlay || shot != null) return ids;
            int[] result = ids;
            int n = 0;
            for (int i = 0; i < ids.length; i++) {
                if (state[i] == null && hidden[i]) {
                    if (result == ids) result = ids.clone();
                } else if (result != ids) result[n++] = ids[i];
                else n++;
            }
            return result == ids ? ids : Arrays.copyOf(result, n);
        }
        int[] mounted() {
            if (overlay) return ids.clone();
            int[] active = spawned();
            int[] result = new int[active.length + 1];
            result[0] = foot;
            System.arraycopy(active, 0, result, 1, active.length);
            return result;
        }
        int[] all() {
            if (overlay) return ids.clone();
            int[] active = spawned();
            int[] result = Arrays.copyOf(active, active.length + 2);
            result[active.length] = foot;
            result[active.length + 1] = camera;
            return result;
        }
    }

    /**
     * The pitch the client gives the spawned camera link: spawn packets carry angles in 1/256 turns, rounded down
     * (PacketEvents {@code writeRotation}, vanilla {@code Mth.unpackDegrees}). The rider point sits 0.18 above the
     * eye, so assuming the unrounded pitch (up to 1.4° off) would misplace every display by up to 4 mm along the view
     * axis, scaling the whole menu by several percent.
     */
    static float sentPitch(float degrees) {
        int packed = (byte) (int) Math.floor(degrees * 256.0f / 360.0f);
        return (float) (packed * 360) / 256.0f;
    }

    /**
     * Direction of the camera rig. Looked-down pages turn it so the screen-parallel sheets face the level light: straight
     * down where both 26.3 level lights come from above; in the Nether, whose two lights are opposite
     * ({@code Lighting.NETHER_DIFFUSE_LIGHT_0/1}), along the first one, the only full-brightness direction. Angles are
     * multiples of the spawn packet's 1/256 turn. The player's own view is never touched.
     */
    record Look(float yaw, float pitch) {
        static final Look NETHER = new Look(11 * 360 / 256f, 38 * 360 / 256f);
        static Look of(org.bukkit.Location eye, boolean down) {
            if (!down) return new Look(eye.getYaw(), sentPitch(eye.getPitch()));
            var world = eye.getWorld();
            if (world != null && world.getEnvironment() == org.bukkit.World.Environment.NETHER) return NETHER;
            return new Look(eye.getYaw(), DOWN);
        }
    }

    record Camera(double sp, double cp) {
        static Camera of(org.bukkit.Location eye, boolean down) { return of(Look.of(eye, down)); }
        static Camera of(Look look) {
            double pitch = Math.toRadians(look.pitch());
            return new Camera(Math.sin(pitch), Math.cos(pitch));
        }
        /** Passenger point {@code above} the eye, in the camera-centered billboard frame (right, up, toward the eye). */
        org.joml.Vector3d offset(double above) { return new org.joml.Vector3d(0, above * cp, above * sp); }
        /** Standing passenger point of a player with the given SCALE. */
        org.joml.Vector3d rider(double scale) { return offset(RIDER_ABOVE_EYE * scale); }
    }
}
