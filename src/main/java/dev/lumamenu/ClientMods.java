package dev.lumamenu;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPluginMessage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Players running the LumaMenu client mod. The mod reports its GUI size; their menus skip calibration and the camera
 * rig: the displays are sent in enhanced mode and the mod draws them in its GUI pass, after the world and any shader
 * pack, where canvas units are GUI pixels again.
 *
 * <p>Wire format (big-endian, {@link DataOutputStream}). Client to server {@link #CLIENT}: protocol, GUI width, GUI
 * height. Server to client {@link #SCENE}: protocol, kind; {@link #SHOW} adds serial, calibration-box top (GUI y),
 * {@link #UNIT}, {@link #ORIGIN_X}, {@link #ORIGIN_Y}, {@link DisplayRenderer#MENU_GAIN}, {@link DisplayRenderer#MENU_LIFT}
 * and the display ids;
 * {@link #END} adds the serial of the scene that is over.
 */
final class ClientMods {
    static final String CLIENT = "lumamenu:client", SCENE = "lumamenu:scene";
    static final int PROTOCOL = 2;
    static final byte END = 0, SHOW = 1;
    /** GUI pixels per camera-plane unit the mod draws with; any value works, this one keeps layouts' depth limits. */
    static final double UNIT = 200;
    /** Canvas point the mod puts on the camera axis (the canvas centre). */
    static final double ORIGIN_X = Calibration.WIDTH / 2.0, ORIGIN_Y = Calibration.HEIGHT / 2.0;
    /** Every mod player shares this mapping: the mod projects it back onto the Dialog body exactly. */
    static final Calibration.Mapping MAPPING = new Calibration.Mapping(UNIT, UNIT, ORIGIN_X, ORIGIN_Y);
    /** Lowest GUI height whose 20-row body fits under the Dialog header without scrolling (9·20+18 ≤ H−40). */
    static final int MIN_HEIGHT = 238, MAX_HEIGHT = 4000, MAX_WIDTH = 8000;

    /** A usable report: the Dialog body frame follows the GUI height. */
    record Screen(int width, int height) {
        Screen {
            if (width < 1 || width > MAX_WIDTH || height < MIN_HEIGHT || height > MAX_HEIGHT)
                throw new IllegalArgumentException(Messages.tr("client-mods.002"));
        }
        Calibration.Frame frame() { return Calibration.Frame.of(height); }
    }

    private final Map<UUID, Screen> screens = new ConcurrentHashMap<>();

    /** The player's mod screen, or null without the mod (or with a GUI too small for any menu). */
    Screen screen(UUID player) { return screens.get(player); }

    /**
     * Records a report; returns the previous screen (null when there was none). A report that is not usable (another
     * protocol, a GUI too small) removes the player, who then calibrates as without the mod.
     */
    Screen update(UUID player, byte[] message) {
        Screen next = decode(message);
        return next == null ? screens.remove(player) : screens.put(player, next);
    }

    void forget(UUID player) { screens.remove(player); }

    /** Null for another protocol or a size no menu fits; malformed data throws. */
    static Screen decode(byte[] message) {
        try (var in = new DataInputStream(new ByteArrayInputStream(message))) {
            int protocol = in.readInt(), width = in.readInt(), height = in.readInt();
            if (in.available() != 0) throw new IllegalArgumentException(Messages.tr("client-mods.001"));
            if (protocol != PROTOCOL || width < 1 || width > MAX_WIDTH || height < MIN_HEIGHT || height > MAX_HEIGHT)
                return null;
            return new Screen(width, height);
        } catch (IOException error) {
            throw new IllegalArgumentException(Messages.tr("client-mods.001"), error);
        }
    }

    static byte[] report(int width, int height) {
        return write(out -> { out.writeInt(PROTOCOL); out.writeInt(width); out.writeInt(height); });
    }

    /** Sent before the scene's displays spawn, so the mod never lets them reach the world renderer. */
    static WrapperPlayServerPluginMessage show(int serial, Screen screen, int[] ids) {
        return new WrapperPlayServerPluginMessage(SCENE, write(out -> {
            out.writeInt(PROTOCOL);
            out.writeByte(SHOW);
            out.writeInt(serial);
            out.writeInt(screen.frame().top());
            out.writeDouble(UNIT);
            out.writeDouble(ORIGIN_X);
            out.writeDouble(ORIGIN_Y);
            out.writeFloat(DisplayRenderer.MENU_GAIN);
            out.writeFloat(DisplayRenderer.MENU_LIFT);
            out.writeInt(ids.length);
            for (int id : ids) out.writeInt(id);
        }));
    }

    /** Sent after the scene's displays are destroyed. */
    static WrapperPlayServerPluginMessage end(int serial) {
        return new WrapperPlayServerPluginMessage(SCENE, write(out -> {
            out.writeInt(PROTOCOL);
            out.writeByte(END);
            out.writeInt(serial);
        }));
    }

    private interface Writer { void write(DataOutputStream out) throws IOException; }
    private static byte[] write(Writer writer) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) { writer.write(out); }
        catch (IOException impossible) { throw new IllegalStateException(impossible); }
        return bytes.toByteArray();
    }
}
