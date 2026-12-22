package com.renderingportal.portal;

import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import net.minecraft.world.phys.Vec3;

/**
 * Static helpers that carry points and vectors from one portal to its exit.
 *
 * <p>The mapping is a complete 3D rotation (see {@link PortalTransformation}): the entrance's local
 * {@code (right, up, normal)} frame is mapped to the exit's frame with {@code (x, y, z) -> (-x, y, -z)}.
 * It works for every pair of orientations (wall, floor, ceiling). Use
 * {@link PortalTransformation#between} when many values go through the same pair.
 */
public final class PortalTransform {
	private PortalTransform() {
	}

	public static Vec3 worldToLocal(PortalPlane portal, Vec3 worldPos) {
		Vec3 relative = worldPos.subtract(portal.center());
		return new Vec3(
				relative.dot(portal.right()),
				relative.dot(portal.up()),
				relative.dot(portal.normal()));
	}

	public static Vec3 localToWorld(PortalPlane portal, Vec3 localPos) {
		return portal.center()
				.add(portal.right().scale(localPos.x))
				.add(portal.up().scale(localPos.y))
				.add(portal.normal().scale(localPos.z));
	}

	/** Carries a point from the entrance {@code from} to the exit {@code to}. */
	public static Vec3 transformPoint(PortalPlane from, PortalPlane to, Vec3 point) {
		return PortalTransformation.between(from, to).point(point);
	}

	/** Carries a direction or velocity from the entrance {@code from} to the exit {@code to}. */
	public static Vec3 transformVector(PortalPlane from, PortalPlane to, Vec3 vector) {
		return PortalTransformation.between(from, to).vector(vector);
	}

	/**
	 * Yaw in degrees after going through. Computed from the full rotation; it is only exact for the
	 * horizontal look direction when the pitch is 0, use {@link PortalTransformation#look} for both angles.
	 */
	public static float transformYaw(PortalPlane from, PortalPlane to, float yaw) {
		return PortalTransformation.between(from, to).look(yaw, 0.0f).yaw();
	}
}
