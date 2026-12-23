package com.renderingportal.portal;

import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import net.minecraft.world.phys.Vec3;

/**
 * Where a body stands after it went through a portal. A body in this game never tilts: a player that falls through a floor plate
 * comes out of a wall upright. Turning only the center of its box would leave the feet below the lower edge of the wall plate, in the
 * ground, and a box that starts inside a block falls through it. So the box is moved to where it fits the exit plate.
 *
 * <p>Works from the shapes of the two plates and the size of the box alone, so the client and the server get the same answer (the
 * client may not have the blocks around the exit).
 */
public final class PortalPlacement {
	/** Upward speed (blocks per tick) that everything leaving a floor plate has at least: enough to get to the edge before falling back in. */
	public static final double MIN_FLOOR_EXIT_SPEED = 0.5;
	/** Distance kept to the edge a box was moved to. */
	private static final double GAP = 1.0e-3;
	private static final double EPS = 1.0e-6;

	private PortalPlacement() {
	}

	/**
	 * @param t      the transformation from {@code entrance} to {@code exit}
	 * @param center center of the box after the movement, in the entrance's space
	 * @param size   size of the box (x, y, z)
	 * @return the center of the box at the exit
	 */
	public static Vec3 center(PortalPlane entrance, PortalPlane exit, PortalTransformation t, Vec3 center, Vec3 size) {
		return center(entrance, exit, t, center, size, false);
	}

	/**
	 * @param touched the body only touched what is right behind the entrance ({@link PortalTouch}). There may be a wall right behind the exit
	 *                as well: it comes out far enough not to stand in that.
	 */
	public static Vec3 center(PortalPlane entrance, PortalPlane exit, PortalTransformation t, Vec3 center, Vec3 size, boolean touched) {
		Vec3 c = t.point(center);
		Vec3 n = exit.normal();
		Vec3 rel = c.subtract(exit.center());
		if (isVertical(n)) {
			// floor or ceiling plate: the whole body comes out in front of it (on the side it comes out of)
			double d = rel.dot(n);
			double side = d >= 0.0 ? 1.0 : -1.0;
			double missing = reach(n, size) + GAP - d * side;
			if (missing > 0.0) {
				c = c.add(n.scale(side * missing));
			}
		} else if (touched) {
			double missing = reach(n, size) - 0.5 + GAP - rel.dot(n);
			if (missing > 0.0) {
				c = c.add(n.scale(missing));
			}
		}
		Vec3 in = center.subtract(entrance.center());
		// Between two walls, what stuck out of the entrance may stick out of the exit as well (a road that lies lower than the plate): two
		// plates of the same size change nothing there, the way on is seamless.
		boolean bothWalls = isVertical(entrance.up()) && isVertical(exit.up());
		double[] none = {0.0, 0.0};
		double[] up = bothWalls ? over(in.dot(entrance.up()), reach(entrance.up(), size), entrance.height()) : none;
		// the plate's right axis comes out mirrored
		double[] right = bothWalls ? over(-in.dot(entrance.right()), reach(entrance.right(), size), entrance.width()) : none;
		c = c.add(exit.up().scale(shift(rel.dot(exit.up()), reach(exit.up(), size), exit.height(), up, isVertical(exit.up()))));
		return c.add(exit.right().scale(shift(rel.dot(exit.right()), reach(exit.right(), size), exit.width(), right, false)));
	}

	/** The velocity at the exit: the turned one, but out of a floor plate at least {@link #MIN_FLOOR_EXIT_SPEED} upward. */
	public static Vec3 velocity(PortalPlane exit, Vec3 exitCenter, Vec3 turned) {
		Vec3 n = exit.normal();
		if (!isVertical(n)) {
			return turned;
		}
		double side = exitCenter.subtract(exit.center()).dot(n) >= 0.0 ? 1.0 : -1.0;
		return n.y * side > 0.0 && turned.y < MIN_FLOOR_EXIT_SPEED ? new Vec3(turned.x, MIN_FLOOR_EXIT_SPEED, turned.z) : turned;
	}

	/**
	 * The distance fallen that still counts after a portal turned the fall: none once the body does not fall any more, and in between
	 * the height that gives the speed that is left (it grows with the square of the speed).
	 */
	public static double fallDistance(double fallen, double speedBefore, double speedAfter) {
		if (speedAfter >= -EPS) {
			return 0.0;
		}
		if (speedBefore >= -EPS || speedAfter <= speedBefore) {
			return fallen;
		}
		double k = speedAfter / speedBefore;
		return fallen * k * k;
	}

	private static boolean isVertical(Vec3 axis) {
		return Math.abs(axis.y) > 0.5;
	}

	/** Half the size of the box along an axis. */
	private static double reach(Vec3 axis, Vec3 size) {
		return 0.5 * (Math.abs(axis.x) * size.x + Math.abs(axis.y) * size.y + Math.abs(axis.z) * size.z);
	}

	/** How far a box sticks out at the low and at the high edge of a plate. */
	private static double[] over(double at, double reach, double plate) {
		return new double[] {Math.max(0.0, -plate * 0.5 - (at - reach)), Math.max(0.0, at + reach - plate * 0.5)};
	}

	/**
	 * How far to move a box along one axis of the plate so that it sticks out no further than {@code allowed} (low, high).
	 *
	 * @param feetFirst a box that does not fit is put on the low edge (it has to stand somewhere), otherwise in the middle
	 */
	private static double shift(double at, double reach, double plate, double[] allowed, boolean feetFirst) {
		double low = -plate * 0.5 - allowed[0] - (at - reach);
		double high = at + reach - plate * 0.5 - allowed[1];
		if (low <= EPS && high <= EPS) {
			return 0.0;
		}
		if (2.0 * (reach + GAP) > plate + allowed[0] + allowed[1]) {
			return feetFirst ? low + GAP : -at;
		}
		return low > EPS ? low + GAP : -high - GAP;
	}
}
