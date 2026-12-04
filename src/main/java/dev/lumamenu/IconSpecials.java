package dev.lumamenu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Special item renderers (chest, shulker box, banner, heads, decorated pot, conduit, copper golem statue) for block
 * icons. Their geometry, as each renderer submits it for an item in its default state, is read from
 * {@code block-icons/specials.json}, dumped once from the 26.3 client's model layers; textures and tints come from the
 * item model's special model fields like the client.
 */
final class IconSpecials {
    private static JsonObject data;
    private final IconAssets assets;

    IconSpecials(IconAssets assets) { this.assets = assets; }

    private static synchronized JsonObject data() {
        if (data == null) {
            try (var input = IconSpecials.class.getResourceAsStream("/block-icons/specials.json")) {
                if (input == null) throw new IllegalStateException("block-icons/specials.json");
                try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    data = JsonParser.parseReader(reader).getAsJsonObject();
                }
            } catch (IOException error) { throw new IllegalStateException(error); }
        }
        return data;
    }

    /** A special model's quads and the tints their tint index 0 takes (a banner's base colour). */
    record Special(List<IconModels.Quad> quads, int[] tints) {}
    static final Special NONE = new Special(List.of(), new int[0]);

    /** The quads of special model {@code special} ({@code "type"} and its fields); none when unsupported. */
    Special quads(JsonObject special) {
        String type = IconAssets.key(IconModels.string(special, "type", ""));
        String key, texture = null;
        int color = -1;
        switch (type) {
            case "minecraft:chest" -> {
                key = "chest";
                texture = under("entity/chest/", IconModels.string(special, "texture", "minecraft:normal"));
            }
            case "minecraft:shulker_box" -> {
                key = "shulker_box";
                texture = under("entity/shulker/", IconModels.string(special, "texture", "minecraft:shulker"));
            }
            case "minecraft:banner" -> {
                key = "banner";
                JsonElement dye = data().getAsJsonObject("dyes").get(IconModels.string(special, "color", "white").toLowerCase(Locale.ROOT));
                color = dye == null ? -1 : dye.getAsInt();
            }
            case "minecraft:head" -> {
                key = "head/" + IconModels.string(special, "kind", "skeleton");
                if (special.has("texture")) texture = under("entity/", IconModels.string(special, "texture", ""));
            }
            case "minecraft:player_head" -> key = "head/player";
            case "minecraft:decorated_pot" -> key = "decorated_pot";
            case "minecraft:conduit" -> key = "conduit";
            case "minecraft:copper_golem_statue" -> {
                key = "copper_golem_statue/" + IconModels.string(special, "pose", "standing");
                String path = IconAssets.key(IconModels.string(special, "texture", "minecraft:textures/entity/copper_golem/copper_golem.png"));
                int colon = path.indexOf(':');
                String rest = path.substring(colon + 1);
                if (rest.startsWith("textures/")) rest = rest.substring("textures/".length());
                if (rest.endsWith(".png")) rest = rest.substring(0, rest.length() - 4);
                texture = path.substring(0, colon + 1) + rest;
            }
            default -> { return NONE; }
        }
        if (!(data().get(key) instanceof JsonArray parts)) return NONE;
        List<IconModels.Quad> quads = new ArrayList<>();
        for (JsonElement element : parts) {
            JsonObject part = element.getAsJsonObject();
            String name = part.get("texture").getAsString();
            if (name.equals("$texture")) name = texture;
            if (name == null) continue;
            IconAssets.Texture picture = assets.texture(name);
            if (picture == null) picture = IconModels.missing();
            boolean cull = part.get("cull").getAsBoolean(), translucent = part.get("translucent").getAsBoolean();
            boolean tinted = part.has("tint");
            for (JsonElement polygon : part.getAsJsonArray("polygons")) {
                JsonArray corners = polygon.getAsJsonObject().getAsJsonArray("v");
                JsonArray normal = polygon.getAsJsonObject().getAsJsonArray("n");
                Vector3f[] positions = new Vector3f[4];
                double[] u = new double[4], v = new double[4];
                for (int i = 0; i < 4; i++) {
                    JsonArray corner = corners.get(i).getAsJsonArray();
                    positions[i] = new Vector3f(corner.get(0).getAsFloat(), corner.get(1).getAsFloat(), corner.get(2).getAsFloat());
                    u[i] = corner.get(3).getAsDouble();
                    v[i] = corner.get(4).getAsDouble();
                }
                quads.add(new IconModels.Quad(positions, u, v,
                    new Vector3f(normal.get(0).getAsFloat(), normal.get(1).getAsFloat(), normal.get(2).getAsFloat()),
                    picture, tinted ? 0 : -1, translucent, !cull));
            }
        }
        return new Special(quads, new int[]{color | 0xFF000000});
    }

    private static String under(String folder, String id) {
        String key = IconAssets.key(id);
        int colon = key.indexOf(':');
        return key.substring(0, colon + 1) + folder + key.substring(colon + 1);
    }
}
