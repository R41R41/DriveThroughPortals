package com.renderingportal.viewmath;

import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * Pure math for looking through a portal: where the virtual camera is, how it is oriented and which half space of
 * the exit's world is kept. No Minecraft client classes, so it can be unit-tested.
 *
 * <p>Spaces: "entrance space" is the world around the portal the player looks at; "exit space" is the world around
 * the linked portal (it may be another dimension). {@link PortalTransformation} maps entrance space to exit space.
 */
public final class PortalViewMath {
	private PortalViewMath() {
	}

	/**
	 * @param cameraPos     virtual camera position in exit space
	 * @param viewRotation  world-to-eye rotation of the virtual camera (exit space), 4x4 with no translation
	 * @param clipNormal    unit vector in exit space, pointing into the half space that is kept
	 * @param eyeClipPlane  the kept half space in eye space as {@code (a, b, c, d)}: {@code a x + b y + c z + d >= 0}
	 * @param planeDistance distance of the real camera from the entrance plane (always >= 0)
	 * @param side          +1 when the real camera is on the front of the entrance, -1 on the back
	 */
	public record View(Vec3 cameraPos, Matrix4f viewRotation, Vec3 clipNormal, float[] eyeClipPlane, double planeDistance, int side) {
	}

	/** A view from the real camera itself: no transformation and no clipping (the copy stands in for the real world). */
	public static View identity(Vec3 cameraPos, Matrix4fc viewRotation) {
		return new View(cameraPos, new Matrix4f(viewRotation), Vec3.ZERO, new float[] {0.0f, 0.0f, 0.0f, 1.0e6f}, 0.0, 1);
	}

	/** The rotation of the transformation (entrance space direction to exit space direction) as a 4x4 matrix. */
	public static Matrix4f rotation4(PortalTransformation t) {
		double[] m = t.rotationMatrix();
		// JOML takes the matrix column by column
		Matrix3f r = new Matrix3f(
				(float) m[0], (float) m[3], (float) m[6],
				(float) m[1], (float) m[4], (float) m[7],
				(float) m[2], (float) m[5], (float) m[8]);
		return new Matrix4f().set3x3(r);
	}

	/**
	 * @param entrance    the portal the player looks at
	 * @param exit        the portal it leads to
	 * @param cameraPos   the real camera position (entrance space)
	 * @param viewRotation the real camera's world-to-eye rotation (entrance space)
	 */
	public static View compute(PortalPlane entrance, PortalPlane exit, Vec3 cameraPos, Matrix4fc viewRotation) {
		return compute(entrance, exit, cameraPos, viewRotation, 0);
	}

	/**
	 * @param forceSide 0 to take the side from the camera position; +1 or -1 to use that side whatever the camera position
	 *                  (a camera that has just passed through the entrance and still looks through it)
	 */
	public static View compute(PortalPlane entrance, PortalPlane exit, Vec3 cameraPos, Matrix4fc viewRotation, int forceSide) {
		PortalTransformation t = PortalTransformation.between(entrance, exit);
		Vec3 virtualPos = t.point(cameraPos);

		// eye direction in exit space d_B corresponds to R^-1 d_B in entrance space
		Matrix4f rInverse = rotation4(t).transpose();
		Matrix4f viewB = new Matrix4f(viewRotation).mul(rInverse);

		double signedDistance = cameraPos.subtract(entrance.center()).dot(entrance.normal());
		int side = forceSide != 0 ? forceSide : (signedDistance >= 0.0 ? 1 : -1);
		// the camera is on the front of the entrance: the exit's front half space (normal) is kept, and vice versa
		Vec3 clipNormal = exit.normal().scale(side);

		Vector3f ne = viewB.transformDirection(new Vector3f((float) clipNormal.x, (float) clipNormal.y, (float) clipNormal.z));
		double d = -clipNormal.dot(exit.center().subtract(virtualPos));
		return new View(virtualPos, viewB, clipNormal, new float[] {ne.x, ne.y, ne.z, (float) d}, Math.abs(signedDistance), side);
	}
}
