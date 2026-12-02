package dev.lumamenu;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Map;

/**
 * Fired on the server thread whenever a cinematic page dresses the stand-in that shows the viewer to themselves: when
 * it appears, and on {@link LumaMenuApi#redressStandIn}. The map starts with the player's real equipment for the hand,
 * off hand and armor slots; put, replace or remove items to change what only the stand-in wears.
 */
public final class LumaMenuStandInEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final Map<EquipmentSlot, ItemStack> equipment;

    LumaMenuStandInEvent(Player player, Map<EquipmentSlot, ItemStack> equipment) {
        this.player = player;
        this.equipment = equipment;
    }
    public Player getPlayer() { return player; }
    /** Mutable; slots other than HAND, OFF_HAND, HEAD, CHEST, LEGS and FEET are ignored. */
    public Map<EquipmentSlot, ItemStack> getEquipment() { return equipment; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
