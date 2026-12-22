package com.renderingportal.api;

import net.minecraft.world.phys.Vec3;

/**
 * A segment-through-portal hit returned by {@link PortalApi#findCrossing}.
 *
 * @param portal the portal that was crossed
 * @param t      where along the segment {@code p0 -> p1} the plate was hit, in {@code [0, 1]}
 * @param point  the hit point on the plate
 */
public record PortalCrossing(PortalInfo portal, double t, Vec3 point) {
	/** True when the portal has an exit, so an entity can really pass through it. */
	public boolean isLinked() {
		return portal.link().isPresent();
	}
}
