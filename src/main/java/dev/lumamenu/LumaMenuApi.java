package dev.lumamenu;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Obtain through Bukkit's ServicesManager. All calls and callbacks run on the server thread. */
public interface LumaMenuApi {
    /** Loaded page ids, read-only; the same set until the next reload, so it is cheap to call every tick. */
    Set<String> pages();
    /** Current menu page of the player, or null when no menu (or only the calibration) is open. */
    String page(Player player);
    /** Re-presents the open page with fresh displays, variables and permissions; false when nothing is open. */
    boolean refresh(Player player);
    boolean calibrated(Player player);
    Handle open(Plugin owner, Player player, String page, Map<String, String> values,
                Consumer<Action> callback, Consumer<Closed> closed);
    /**
     * Opens a page owned by LumaMenu itself, for scripts: YAML actions only, {@code callback:} goes nowhere. An
     * uncalibrated player is calibrated first and then sees the page. False (and a message) when it cannot open.
     */
    boolean openPage(Player player, String page);
    /** The player's open page session, as {@link Handle#id}, or null (none, or only the calibration). */
    UUID session(Player player);
    /**
     * Starts the loop {@code loop} of the open page's {@code motion:}; false when no menu is open, the page has no such
     * loop, or the menu cannot animate (client-mod scenes, cinematic pages).
     */
    boolean play(Player player, String loop);
    /** Stops the loop; its elements glide back to their places. False when it was not running. */
    boolean stop(Player player, String loop);
    /**
     * Plays the timeline {@code id} of timelines/*.yml: its page opens like a menu and its channels run; the menu
     * closes when it ends, unless it repeats or has {@code after: stay}. Moving to another page ends the timeline.
     * Throws when the timeline is unknown or the player may not play it.
     */
    boolean timeline(Player player, String id);
    /** Ends the player's running timeline early; false when none is playing. */
    boolean stopTimeline(Player player);
    /**
     * The icon of {@code item} (a vanilla item like {@code minecraft:stone}, a CraftEngine block item ID or a client item
     * model) as GUI text built from the faces of its model with the textures players have: {@code size} pixels square
     * (1–128), its top {@code y} pixels below a sprite glyph's top (-512–511), advancing {@code size + 2}; it fades with
     * the text (chat lines). It shows only where GUI text is drawn (item lore, chat, Dialog text), not in text displays.
     * Null when that item has no icon (no model faces, such as a shield, or the icons are not built yet).
     */
    default net.kyori.adventure.text.Component itemIcon(String item, int size, int y) {
        BlockIcons.Icon icon = BlockIcons.icon(item);
        return icon == null ? null : icon.component(size, y);
    }
    /**
     * Sends the cinematic stand-in's equipment again, firing {@link LumaMenuStandInEvent}; false when the player's
     * stand-in is not shown (no cinematic page, or the camera is still flying).
     */
    default boolean redressStandIn(Player player) { return false; }
    /**
     * Glides the cinematic camera of the player's open page to the shot {@code cinematic.shots.<shot>} (null: back to
     * the page's own framing); with {@code clear-view} the cleared blocks follow. False when no cinematic camera is out;
     * throws when the page has no such shot.
     */
    default boolean shot(Player player, String shot) { return false; }
    /**
     * Runs {@code then} once the player's closed menu has left the screen: a cinematic camera flown home (its blackout
     * included) or an exit motion played; right away when nothing is leaving. Opening a menu meanwhile cuts the leaving
     * one short (then {@code then} runs at that point), so open the next menu of a close from here.
     */
    default void afterClose(Player player, Runnable then) { then.run(); }
    void calibrate(Player player);
    void close(Player player);
    RenderMode mode(Player player);
    void mode(Player player, RenderMode mode) throws java.io.IOException;

    interface Handle {
        UUID id();
        Player player();
        String page();
        boolean active();
        void open(String page);
        /**
         * Switches to {@code page} with {@code values} already applied, in one presentation. Calling {@link #update}
         * and then {@link #open(String)} shows the old page with the new values first, which flashes on the client.
         */
        void open(String page, Map<String, String> values);
        boolean back();
        void update(Map<String, String> values);
        /**
         * Shows the layout's {@code forms.<form>} as a native Dialog with text inputs in place of the menu's Dialog;
         * the displays stay. {@code submitted} gets every field, then the menu's Dialog returns unless the callback
         * closed the menu or opened another one. Cancel or Esc returns to the menu without calling it.
         */
        void openForm(String form, Consumer<Map<String, String>> submitted);
        /**
         * Lets the owner show its own Dialog without the menu closing: clicks stop, the displays stay. {@link #resume}
         * brings the menu's Dialog back with whatever changed meanwhile.
         */
        void suspend();
        void resume();
        void close();
    }
    record Action(Handle handle, String page, String control, String value) {}
    record Closed(UUID session, Player player, Reason reason) {}
    enum Reason {
        CLOSED, REPLACED, RELOAD, PLAYER_QUIT, WORLD_CHANGED, TELEPORT, INVENTORY_OPENED,
        PLAYER_DIED, RESOURCE_PACK_CHANGED, OWNER_DISABLED, PERMISSION_LOST, PLUGIN_DISABLED, ERROR, DAMAGED,
        /** The player's eyes are in water or lava, where the client narrows the view and the menu no longer lines up. */
        SUBMERGED
    }
}
