package com.renderingportal.portal;

import com.renderingportal.api.PortalPlane;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

public final class PortalMath {
	/** Largest width / height in blocks. */
	public static final int MAX_SIZE = 16;

	private PortalMath() {
	}

	/** Axes and center of a portal plate computed from its block data. */
	public record Frame(Vec3 center, Vec3 normal, Vec3 up, Vec3 right) {
	}

	public static Vec3 centerOf(BlockPos pos, double height) {
		return Vec3.atCenterOf(pos).add(0.0, (height - 1.0) * 0.5, 0.0);
	}

	public static Vec3 normal(Direction facing) {
		return Vec3.atLowerCornerOf(facing.getUnitVec3i()).normalize();
	}

	/** Old horizontal-only table. Prefer {@link #frame}. */
	public static Vec3 right(Direction facing) {
		return switch (facing) {
			case NORTH -> new Vec3(1.0, 0.0, 0.0);
			case SOUTH -> new Vec3(-1.0, 0.0, 0.0);
			case EAST -> new Vec3(0.0, 0.0, 1.0);
			case WEST -> new Vec3(0.0, 0.0, -1.0);
			default -> new Vec3(1.0, 0.0, 0.0);
		};
	}

	/**
	 * The in-plate "up" direction. Wall portals always use world up; floor and ceiling portals use
	 * {@code upDir} (a horizontal direction).
	 */
	public static Direction upDirection(Direction facing, Direction upDir) {
		if (facing.getAxis() != Direction.Axis.Y) {
			return Direction.UP;
		}
		return upDir != null && upDir.getAxis() != Direction.Axis.Y ? upDir : Direction.NORTH;
	}

	/** The block direction of the plate's "right" axis ({@code normal x up}). */
	public static Direction rightDirection(Direction facing, Direction upDir) {
		Vec3 r = normal(facing).cross(normal(upDirection(facing, upDir)));
		return Direction.getApproximateNearest(r.x, r.y, r.z);
	}

	/** Index of the first block along the right axis. The anchor block is index 0; width 3 gives -1..1. */
	public static int minIndex(int width) {
		return -((width - 1) / 2);
	}

	/** Index of the last block along the right axis. */
	public static int maxIndex(int width) {
		return minIndex(width) + width - 1;
	}

	public static Frame frame(BlockPos origin, Direction facing, Direction upDir, int width, int height) {
		Direction up = upDirection(facing, upDir);
		Vec3 upV = normal(up);
		Vec3 nV = normal(facing);
		Vec3 rV = nV.cross(upV);
		double rightOffset = (minIndex(width) + maxIndex(width)) * 0.5;
		double upOffset = (height - 1.0) * 0.5;
		Vec3 center = Vec3.atCenterOf(origin).add(rV.scale(rightOffset)).add(upV.scale(upOffset));
		return new Frame(center, nV, upV, rV);
	}

	public static boolean isPointInside(PortalPlane portal, Vec3 point) {
		return isPointInside(portal, point, 0.0);
	}

	public static boolean isPointInside(PortalPlane portal, Vec3 point, double margin) {
		Vec3 relative = point.subtract(portal.center());
		double x = relative.dot(portal.right());
		double y = relative.dot(portal.up());
		return Math.abs(x) <= portal.width() * 0.5 + margin && Math.abs(y) <= portal.height() * 0.5 + margin;
	}

	/**
	 * Where the segment {@code p0 -> p1} goes through the plate.
	 *
	 * <p>A segment goes through when its end points are on different sides of the plate's plane (a point
	 * exactly on the plane counts as the back side) and the hit point is inside the rectangle (plus
	 * {@code margin}). This works from either side.
	 *
	 * @return the parameter {@code t} in {@code [0, 1]} of the hit, or {@code NaN} when there is none
	 */
	public static double crossingT(PortalPlane portal, Vec3 p0, Vec3 p1, double margin) {
		Vec3 n = portal.normal();
		double d0 = p0.subtract(portal.center()).dot(n);
		double d1 = p1.subtract(portal.center()).dot(n);
		boolean front0 = d0 > 0.0;
		boolean front1 = d1 > 0.0;
		if (front0 == front1) {
			return Double.NaN;
		}
		double t = d0 / (d0 - d1);
		Vec3 hit = p0.lerp(p1, t);
		return isPointInside(portal, hit, margin) ? t : Double.NaN;
	}
}
