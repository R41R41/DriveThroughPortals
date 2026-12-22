package com.renderingportal.api;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;

/**
 * The rigid motion that carries everything seen at an entrance portal to the exit portal.
 *
 * <p>It is a full 3D rotation plus a translation (no scaling, no mirroring). In the local frame
 * {@code (right, up, normal)} of the entrance it maps {@code (x, y, z)} to {@code (-x, y, -z)} of the exit,
 * so a body that enters the front face of the entrance comes out of the front face of the exit, with its
 * speed unchanged. Any pair of portals works: wall to wall, wall to floor, floor to ceiling, and so on.
 */
public final class PortalTransformation {
	/** Row-major 3x3 rotation matrix. */
	private final double[] m;
	private final Vec3 fromCenter;
	private final Vec3 toCenter;

	private PortalTransformation(double[] m, Vec3 fromCenter, Vec3 toCenter) {
		this.m = m;
		this.fromCenter = fromCenter;
		this.toCenter = toCenter;
	}

	/** Builds the transformation from an entrance plate to an exit plate. */
	public static PortalTransformation between(PortalPlane from, PortalPlane to) {
		Vec3 ra = from.right();
		Vec3 ua = from.up();
		Vec3 na = from.normal();
		Vec3 rb = to.right();
		Vec3 ub = to.up();
		Vec3 nb = to.normal();
		double[] r = new double[9];
		// R = -rb ra^T + ub ua^T - nb na^T
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				r[i * 3 + j] = -comp(rb, i) * comp(ra, j) + comp(ub, i) * comp(ua, j) - comp(nb, i) * comp(na, j);
			}
		}
		return new PortalTransformation(r, from.center(), to.center());
	}

	private static double comp(Vec3 v, int i) {
		return i == 0 ? v.x : i == 1 ? v.y : v.z;
	}

	/** Maps a point in the entrance's space to the exit's space. */
	public Vec3 point(Vec3 p) {
		return toCenter.add(vector(p.subtract(fromCenter)));
	}

	/** Maps a direction or velocity (rotation only, no translation). */
	public Vec3 vector(Vec3 v) {
		return new Vec3(
				m[0] * v.x + m[1] * v.y + m[2] * v.z,
				m[3] * v.x + m[4] * v.y + m[5] * v.z,
				m[6] * v.x + m[7] * v.y + m[8] * v.z);
	}

	/** The reverse mapping (exit space back to entrance space). */
	public PortalTransformation inverse() {
		double[] t = {
				m[0], m[3], m[6],
				m[1], m[4], m[7],
				m[2], m[5], m[8]
		};
		return new PortalTransformation(t, toCenter, fromCenter);
	}

	/** Returns the rotation part as a quaternion. */
	public Quaterniond rotation() {
		Matrix3d mat = new Matrix3d(
				m[0], m[3], m[6],
				m[1], m[4], m[7],
				m[2], m[5], m[8]);
		return new Quaterniond().setFromNormalized(mat);
	}

	/** Returns a copy of the row-major 3x3 rotation matrix. */
	public double[] rotationMatrix() {
		return m.clone();
	}

	/** A view direction in Minecraft's yaw/pitch degrees. */
	public record Look(float yaw, float pitch) {
	}

	/**
	 * Maps a view direction given as Minecraft yaw and pitch (degrees) to the exit space.
	 * A body that only has yaw and pitch (no roll) keeps its "head up" as well as that is possible: when
	 * the mapped direction is straight up or down, the yaw is taken from where the old "up" ended up.
	 */
	public Look look(float yaw, float pitch) {
		Vec3 forward = lookVector(yaw, pitch);
		Vec3 f = vector(forward);
		return toLook(f, vector(new Vec3(0.0, 1.0, 0.0)), yaw);
	}

	/** Unit view vector for Minecraft yaw/pitch degrees. */
	public static Vec3 lookVector(float yaw, float pitch) {
		double yr = Math.toRadians(yaw);
		double pr = Math.toRadians(pitch);
		double cp = Math.cos(pr);
		return new Vec3(-Math.sin(yr) * cp, -Math.sin(pr), Math.cos(yr) * cp);
	}

	/** Converts a view vector to yaw/pitch; {@code up} is the head-up vector used when looking straight up/down. */
	public static Look toLook(Vec3 f, Vec3 up, float fallbackYaw) {
		double horiz = Math.sqrt(f.x * f.x + f.z * f.z);
		float pitch = (float) Math.toDegrees(-Math.atan2(f.y, horiz));
		float yaw;
		if (horiz > 1.0e-4) {
			yaw = (float) Math.toDegrees(Math.atan2(-f.x, f.z));
		} else {
			// Looking straight up (f.y > 0): the head-up vector points opposite to the horizontal forward.
			double hx = f.y > 0 ? -up.x : up.x;
			double hz = f.y > 0 ? -up.z : up.z;
			if (hx * hx + hz * hz > 1.0e-8) {
				yaw = (float) Math.toDegrees(Math.atan2(-hx, hz));
			} else {
				yaw = fallbackYaw;
			}
		}
		return new Look(yaw, pitch);
	}

	@Override
	public String toString() {
		return "PortalTransformation[from=" + fromCenter + ", to=" + toCenter + "]";
	}
}
