package dev.lumamenu;

import com.github.retrooper.packetevents.protocol.chat.clickevent.CustomClickEvent;
import com.github.retrooper.packetevents.protocol.dialog.CommonDialogData;
import com.github.retrooper.packetevents.protocol.dialog.Dialog;
import com.github.retrooper.packetevents.protocol.dialog.DialogAction;
import com.github.retrooper.packetevents.protocol.dialog.DialogListDialog;
import com.github.retrooper.packetevents.protocol.dialog.MultiActionDialog;
import com.github.retrooper.packetevents.protocol.dialog.NoticeDialog;
import com.github.retrooper.packetevents.protocol.dialog.action.Action;
import com.github.retrooper.packetevents.protocol.dialog.action.DynamicCustomAction;
import com.github.retrooper.packetevents.protocol.dialog.action.StaticAction;
import com.github.retrooper.packetevents.protocol.dialog.body.PlainMessage;
import com.github.retrooper.packetevents.protocol.dialog.body.PlainMessageDialogBody;
import com.github.retrooper.packetevents.protocol.dialog.button.ActionButton;
import com.github.retrooper.packetevents.protocol.dialog.button.CommonButtonData;
import com.github.retrooper.packetevents.protocol.dialog.input.Input;
import com.github.retrooper.packetevents.protocol.dialog.input.TextInputControl;
import com.github.retrooper.packetevents.protocol.mapper.MappedEntityRefSet;
import com.github.retrooper.packetevents.protocol.mapper.MappedEntitySet;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearDialog;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Every Dialog LumaMenu shows, sent with PacketEvents: Paper's Dialog API only exists from 1.21.7, and PacketEvents
 * writes each Dialog in the receiving client's own format. Buttons of forms and preset lists carry
 * {@code lumamenu:dialog/<id>/<choice>}; the first click of a shown Dialog consumes all of its choices.
 */
final class PacketDialogs {
    private static final String PREFIX = "dialog/";
    private final BiConsumer<UUID, PacketWrapper<?>> sender;
    private final Map<UUID, Pending> pending = new HashMap<>();

    private record Pending(String id, Map<String, Consumer<NBT>> choices) {}

    PacketDialogs(BiConsumer<UUID, PacketWrapper<?>> sender) { this.sender = sender; }

    /** The menu's Dialog: see {@link MenuEngine.Host#show}. */
    static Dialog menu(Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close, boolean escape) {
        return menu(body, exit, bodyWidth, close, escape, Component.text(" "));
    }
    /** {@code title}: one line in the fixed 33-high header, so the body sits where it does without it. */
    static Dialog menu(Component body, ClickEvent exit, int bodyWidth, MenuEngine.Close close, boolean escape,
                       Component title) {
        var payload = (ClickEvent.Payload.Custom) exit.payload();
        Action action = new StaticAction(new CustomClickEvent(new ResourceLocation(payload.key()), new NBTCompound()));
        var common = new CommonDialogData(title, null, close.footer() || escape, false, DialogAction.NONE,
            List.of(new PlainMessageDialogBody(new PlainMessage(body, bodyWidth))), List.of());
        // A notice adds a 33-high footer but drops the list's empty grid and its 10 spacing, so with two fewer body
        // rows its footer+content height equals the corner list's and the body sits at the same Y. The hidden
        // footer's button is blank and 1 wide: it only carries Esc.
        return switch (close) {
            case CORNER -> new DialogListDialog(common, noDialogs(), null, 2, 150);
            case NATIVE -> new NoticeDialog(common, button(Component.text(Messages.tr("hit-surface.001")), null, 60, action));
            case HIDDEN -> new NoticeDialog(common, button(Component.empty(), null, 1, action));
        };
    }

    /**
     * An empty dialog list for the corner Dialog. {@code MappedEntitySet.createEmpty()} cannot be used: PacketEvents
     * 2.14.0 encodes that form by calling itself forever ({@code encode}/{@code encodeRefSet}, a StackOverflowError
     * whenever a corner menu is shown). A name reference set — what a decoded empty string list is — encodes as the
     * empty list the client expects.
     */
    private static MappedEntityRefSet<Dialog> noDialogs() {
        return MappedEntitySet.decodeRefSet(NBTList.createStringList(),
            PacketWrapper.createDummyWrapper(ClientVersion.V_1_21_6));
    }

    void show(UUID player, Dialog dialog) {
        pending.remove(player);
        sender.accept(player, new MenuDialogPacket(dialog));
    }
    void hide(UUID player) {
        pending.remove(player);
        sender.accept(player, new WrapperPlayServerClearDialog());
    }
    void forget(UUID player) { pending.remove(player); }

    /** Native multi-action Dialog with text inputs; submit sends every input back in the click payload. */
    void form(UUID player, MenuEngine.FormView form, Consumer<Map<String, String>> submitted, Runnable cancelled) {
        String id = UUID.randomUUID().toString();
        // Layout field keys may hold '-', which vanilla input names (letters, digits, '_') refuse.
        List<Input> inputs = new ArrayList<>();
        for (int index = 0; index < form.inputs().size(); index++) {
            var input = form.inputs().get(index);
            inputs.add(new Input(MenuEngine.inputName(index), new TextInputControl(input.width(),
                Component.text(input.label()), true, input.initial(), input.maxLength(),
                input.multiline() ? new TextInputControl.MultilineOptions(null, input.height()) : null)));
        }
        Map<String, Consumer<NBT>> choices = new HashMap<>();
        choices.put("submit", payload -> {
            Map<String, String> values = new LinkedHashMap<>();
            for (int i = 0; i < form.inputs().size(); i++) {
                String text = payload instanceof NBTCompound compound
                    ? compound.getStringTagValueOrNull(MenuEngine.inputName(i)) : null;
                if (text != null) values.put(form.inputs().get(i).key(), text);
            }
            submitted.accept(values);
        });
        choices.put("cancel", payload -> cancelled.run());
        var submit = button(Component.text(form.submit()), null, 150,
            new DynamicCustomAction(choice(id, "submit"), new NBTCompound()));
        var cancel = button(Component.text(form.cancel()), null, 150, fixed(id, "cancel"));
        var common = new CommonDialogData(Component.text(form.title()), null, true, false, DialogAction.NONE,
            List.of(), inputs);
        open(player, id, choices, new MultiActionDialog(common, List.of(submit), cancel, 2));
    }

    /** Native list of calibration presets; see {@link MenuEngine.Host#presets}. */
    void presets(UUID player, MenuEngine.PresetView view, Consumer<MenuEngine.PresetChoice> chosen) {
        String id = UUID.randomUUID().toString();
        Map<String, Consumer<NBT>> choices = new HashMap<>();
        List<ActionButton> buttons = new ArrayList<>();
        boolean adjust = view.adjust() != null;
        if (adjust && !view.adjust().isEmpty()) {
            choices.put("quick", payload -> chosen.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.QUICK, -1)));
            buttons.add(button(Component.text(Messages.tr("calibration.quick.direct", view.adjust()), NamedTextColor.GOLD),
                Component.text(Messages.tr("calibration.quick.hint")), 260, fixed(id, "quick")));
        }
        for (int i = 0; i < view.labels().size(); i++) {
            int index = i;
            choices.put("use-" + i, payload -> chosen.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.USE, index)));
            buttons.add(button(Component.text(view.labels().get(i)), Component.text(Messages.tr("luma-menu-plugin.019")),
                adjust ? 260 : 200, fixed(id, "use-" + i)));
            if (adjust) continue;
            choices.put("rename-" + i, payload -> chosen.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.RENAME, index)));
            choices.put("delete-" + i, payload -> chosen.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.DELETE, index)));
            buttons.add(button(Component.text(Messages.tr("luma-menu-plugin.068")), null, 50, fixed(id, "rename-" + i)));
            buttons.add(button(Component.text(Messages.tr("luma-menu-plugin.018"), NamedTextColor.RED), null, 50,
                fixed(id, "delete-" + i)));
        }
        if (view.canAdd()) {
            choices.put("add", payload -> chosen.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.ADD, -1)));
            buttons.add(button(Component.text(Messages.tr("luma-menu-plugin.017")),
                Component.text(Messages.tr("luma-menu-plugin.016")), 200, fixed(id, "add")));
        }
        choices.put("cancel", payload -> chosen.accept(new MenuEngine.PresetChoice(MenuEngine.PresetAction.CANCEL, -1)));
        var cancel = button(Component.text(Messages.tr("hit-surface.001")), null, 100, fixed(id, "cancel"));
        String note = adjust ? Messages.tr("calibration.quick.prompt") : view.labels().isEmpty() ? Messages.tr("luma-menu-plugin.015")
            : Messages.tr("luma-menu-plugin.014", CalibrationPresets.MAX,
                view.canAdd() ? Messages.tr("luma-menu-plugin.063") : Messages.tr("luma-menu-plugin.062"));
        var common = new CommonDialogData(Component.text(Messages.tr(adjust ? "calibration.quick.title" : "luma-menu-plugin.013")), null, true, false,
            DialogAction.CLOSE, List.of(new PlainMessageDialogBody(new PlainMessage(Component.text(note), 260))), List.of());
        open(player, id, choices, new MultiActionDialog(common, buttons, cancel, adjust ? 1 : 3));
    }

    /**
     * A click with {@code identifier} (the path after {@code lumamenu:}): runs the matching choice of the player's
     * shown form or preset list and returns true; false for anything else (menu actions).
     */
    boolean click(UUID player, String identifier, NBT payload) {
        if (!identifier.startsWith(PREFIX)) return false;
        String[] parts = identifier.substring(PREFIX.length()).split("/", 2);
        Pending shown = pending.get(player);
        if (parts.length != 2 || shown == null || !shown.id.equals(parts[0])) return true;
        Consumer<NBT> choice = shown.choices.get(parts[1]);
        if (choice == null) return true;
        pending.remove(player);
        choice.accept(payload);
        return true;
    }

    private void open(UUID player, String id, Map<String, Consumer<NBT>> choices, Dialog dialog) {
        sender.accept(player, new MenuDialogPacket(dialog));
        pending.put(player, new Pending(id, Map.copyOf(choices)));
    }
    private static ResourceLocation choice(String id, String choice) {
        return new ResourceLocation("lumamenu", PREFIX + id + "/" + choice);
    }
    private static Action fixed(String id, String choice) {
        return new StaticAction(new CustomClickEvent(choice(id, choice), new NBTCompound()));
    }
    private static ActionButton button(Component label, Component tooltip, int width, Action action) {
        return new ActionButton(new CommonButtonData(label, tooltip, width), action);
    }
}
