package com.renderingportal.portal;

import com.renderingportal.api.PortalPlane;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Plates with a wall, a floor or a ceiling right behind them. A body goes through a portal when its center passes the plate, and the
 * plate lies half a block in front of what it was placed on: a player that stands on a floor plate (center 0.9 above the ground) or a
 * boat against a wall (half as wide as 0.7) never gets that far. Such a body goes through as soon as it touches what is behind the plate.
 *
 * <p>Works from shapes alone; whether there is something behind the plate is asked by {@link PortalCrossings}.
 */
public final class PortalTouch {
	/** From the plate to what it was placed on. */
	private static final double BEHIND = 0.5;
	/** A body this close to it touches it. */
	private static final double NEAR = 0.0625;
	/** How deep to look for something solid (a dirt path is a little lower than a full block). */
	private static final double DEPTH = 0.1;
	/** The step that stands for the way through the plate ends this far behind it. */
	static final double STEP = 1.0 / 1024.0;
	/** Above a floor plate somebody came out of: this far up counts as still being on it. */
	private static final double COLUMN = 4.0;

	private PortalTouch() {
	}

	/** Half the size of a box along the plate's normal. */
	static double reach(PortalPlane plate, Vec3 size) {
		Vec3 n = plate.normal();
		return 0.5 * (Math.abs(n.x) * size.x + Math.abs(n.y) * size.y + Math.abs(n.z) * size.z);
	}

	/** How far the center is in front of the plate. */
	static double distance(PortalPlane plate, Vec3 center) {
		return center.subtract(plate.center()).dot(plate.normal());
	}

	/** True when a box around {@code center} is in front of the plate and touches the surface the plate was placed on. */
	public static boolean touches(PortalPlane plate, Vec3 center, Vec3 size) {
		double d = distance(plate, center);
		return d >= -BEHIND - DEPTH && d - reach(plate, size) <= -BEHIND + NEAR && PortalMath.isPointInside(plate, center);
	}

	/** The thin layer behind the plate that holds the body up when something solid is in it. */
	public static AABB behind(PortalPlane plate, Vec3 center, Vec3 size) {
		Vec3 n = plate.normal();
		Vec3 at = center.subtract(n.scale(distance(plate, center) + BEHIND + DEPTH * 0.5));
		double x = thickness(n.x, size.x);
		double y = thickness(n.y, size.y);
		double z = thickness(n.z, size.z);
		return new AABB(at.x - x, at.y - y, at.z - z, at.x + x, at.y + y, at.z + z);
	}

	private static double thickness(double normal, double size) {
		return Math.abs(normal) > 0.5 ? DEPTH * 0.5 - 1.0e-3 : Math.max(0.01, size * 0.5 - 0.01);
	}

	/** Where the center would be right before and right after the plate. */
	static Vec3 before(PortalPlane plate, Vec3 center) {
		return center.add(plate.normal().scale(STEP - distance(plate, center)));
	}

	static Vec3 after(PortalPlane plate, Vec3 center) {
		return center.add(plate.normal().scale(-STEP - distance(plate, center)));
	}

	/** True when {@code from} and {@code to} were made by this class (the server learns of a touch only through them). */
	public static boolean isTouch(PortalPlane plate, Vec3 from, Vec3 to) {
		return Math.abs(distance(plate, from) - STEP) < 1.0e-7 && Math.abs(distance(plate, to) + STEP) < 1.0e-7;
	}

	/**
	 * What the body touched has stopped it already: the speed towards the plate is the one it had before.
	 *
	 * @param before the speed at the end of the tick before
	 */
	public static Vec3 velocity(PortalPlane plate, Vec3 now, Vec3 before) {
		Vec3 n = plate.normal();
		double lost = before.dot(n) - now.dot(n);
		return lost < 0.0 ? now.add(n.scale(lost)) : now;
	}

	/** True for a plate that lies on the ground: what comes out of it falls back onto it. */
	static boolean facesUp(PortalPlane plate) {
		return plate.normal().y > 0.5;
	}

	/** True while a body is still over the floor plate it came out of. */
	static boolean over(PortalPlane plate, Vec3 center) {
		return PortalMath.isPointInside(plate, center) && distance(plate, center) < COLUMN;
	}
}
