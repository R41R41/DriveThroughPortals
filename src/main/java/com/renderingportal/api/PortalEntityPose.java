package com.renderingportal.api;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;

/**
 * For mods that draw an entity with an orientation or an offset of their own (client, render thread).
 *
 * <p>While a portal view is drawn, the player's own vehicle and its riders may be put behind the portal for the duration of that
 * view: their position and yaw/pitch are already the ones of the other side. An orientation another mod keeps for them (a road, a
 * rope, a rig) still belongs to the entrance's side: turn it by {@link #rotation}. A correction of the drawn place that is meant for
 * the player's own view must be left out while {@link #isPosed} is true.
 */
public final class PortalEntityPose {
	private static final Map<Entity, Quaterniond> POSED = new IdentityHashMap<>();

	private PortalEntityPose() {
	}

	/** True while any entity is posed behind a portal. */
	public static boolean active() {
		return !POSED.isEmpty();
	}

	/** True while this entity is posed behind a portal for the view that is being drawn. */
	public static boolean isPosed(Entity entity) {
		return !POSED.isEmpty() && POSED.containsKey(entity);
	}

	/**
	 * The rotation from the space the entity itself is in to the exit's space, or {@code null} when it is not posed. The identity for an
	 * entity that is already in the exit's world. A rider and its vehicle can differ: use the one whose orientation you turn.
	 */
	public static Quaterniondc rotation(Entity entity) {
		return POSED.isEmpty() ? null : POSED.get(entity);
	}

	/** Internal: the portal renderer poses the entity. */
	public static void pose(Entity entity, Quaterniond rotation) {
		POSED.put(entity, rotation);
	}

	/** Internal: everybody is back in place. */
	public static void clear() {
		POSED.clear();
	}
}
