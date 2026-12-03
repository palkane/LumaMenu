package dev.lumamenu;

import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.Property;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Holds the player's own body still on their client while the camera is off the player (rig or cinematic camera).
 * A vanilla client sends no movement while it is not its own camera, yet keeps simulating the body: it would sink into
 * water, fall or drift there unseen by the server, so the server could not close the menu when the eyes go under
 * water. The client alone is told its velocity is zero and its gravity attribute is 0; closing sends the server's
 * gravity (base and modifiers) again. Only packets: the server's attributes are never touched.
 */
final class ClientBody {
    private final BiConsumer<Player, PacketWrapper<?>> sender;
    /** The server's gravity of a player as the client should see it again; null when the player has none. */
    private final Function<Player, Property> gravity;
    private final Set<UUID> held = ConcurrentHashMap.newKeySet();

    ClientBody(BiConsumer<Player, PacketWrapper<?>> sender, Function<Player, Property> gravity) {
        this.sender = sender;
        this.gravity = gravity;
    }

    void begin(Player player) {
        UUID id = player.getUniqueId();
        held.add(id);
        try {
            sender.accept(player, new WrapperPlayServerEntityVelocity(player.getEntityId(), Vector3d.zero()));
            sender.accept(player, attributes(player.getEntityId(), new Property(Attributes.GRAVITY, 0, List.of())));
        } catch (RuntimeException error) {
            held.remove(id);
            throw error;
        }
    }

    void end(Player player) {
        if (!held.remove(player.getUniqueId()) || !player.isOnline()) return;
        Property real = gravity.apply(player);
        if (real != null) sender.accept(player, attributes(player.getEntityId(), real));
    }

    void forget(UUID player) { held.remove(player); }

    boolean held(UUID player) { return held.contains(player); }

    static WrapperPlayServerUpdateAttributes attributes(int entity, Property property) {
        return new WrapperPlayServerUpdateAttributes(entity, List.of(property));
    }

    /** The server's own gravity attribute of the player: base value and every modifier. */
    static Property serverGravity(Player player) {
        AttributeInstance real = player.getAttribute(Attribute.GRAVITY);
        if (real == null) return null;
        List<PropertyModifier> modifiers = new ArrayList<>();
        for (AttributeModifier modifier : real.getModifiers())
            modifiers.add(new PropertyModifier(new ResourceLocation(modifier.getKey().getNamespace(), modifier.getKey().getKey()),
                modifier.getAmount(), operation(modifier.getOperation())));
        return new Property(Attributes.GRAVITY, real.getBaseValue(), modifiers);
    }

    static PropertyModifier.Operation operation(AttributeModifier.Operation operation) {
        return switch (operation) {
            case ADD_NUMBER -> PropertyModifier.Operation.ADDITION;
            case ADD_SCALAR -> PropertyModifier.Operation.MULTIPLY_BASE;
            case MULTIPLY_SCALAR_1 -> PropertyModifier.Operation.MULTIPLY_TOTAL;
        };
    }
}
