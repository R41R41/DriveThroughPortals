package com.renderingportal.api;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Describes one entity passing through one portal. Passed to {@link PortalEvents}.
 *
 * <p>When an entity rides something, the event is fired for the <em>root vehicle</em> only (the entity
 * that is moved); its riders come along. {@link #entity()} is the root vehicle, or the entity itself when it
 * does not ride anything.
 *
 * @param entity         the entity that moves through (the root vehicle). In the "after" event this is the
 *                       entity as it is after the move (for a move to another dimension it is the new
 *                       instance in the destination level).
 * @param entrance       the portal that was crossed
 * @param exit           where it comes out
 * @param transformation maps entrance space to exit space
 * @param crossingPoint  the point on the entrance plate that the movement went through
 * @param velocityBefore the entity's velocity (blocks per tick) just before the crossing, entrance space
 * @param velocityAfter  the velocity after the crossing, exit space ({@code transformation.vector(velocityBefore)})
 * @param clientSide     true when the event runs on the client that controls the entity,
 *                       false when it runs on the server
 */
public record PortalCrossEvent(
		Entity entity,
		PortalInfo entrance,
		PortalLink exit,
		PortalTransformation transformation,
		Vec3 crossingPoint,
		Vec3 velocityBefore,
		Vec3 velocityAfter,
		boolean clientSide
) {
}
