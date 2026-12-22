package com.renderingportal.viewmath;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

/**
 * Oblique near-plane clipping (Eric Lengyel, "Oblique View Frustum Depth Projection and Clipping", 2005) for the
 * perspective projections of Minecraft 1.21.11 (standard depth, OpenGL [-1, 1]) and 26.x (reversed depth, clip-space
 * range [0, 1] on Vulkan).
 *
 * <p>Replacing the depth row of the projection by {@code nearNdc * w + sgn * k * plane} makes the near clipping plane
 * coincide with an arbitrary plane, so the GPU removes everything between the (virtual) camera and a portal's exit
 * plane with no shader support. {@code k} is chosen so that the far plane keeps passing through the far-plane corner
 * that lies furthest on the kept side (this keeps depth precision as good as possible).
 *
 * <p>Conventions: {@code nearNdc} is the NDC depth of the near plane. Standard depth: {@code nearNdc = -1} ({@code 0}
 * when the range is [0, 1]), the visible range is {@code z >= nearNdc * w}. Reversed depth: {@code nearNdc = 1}, the
 * visible range is {@code z <= w}; the far plane is at 0 (range [0, 1]) or -1 (range [-1, 1]).
 */
public final class ObliqueClip {
	private ObliqueClip() {
	}

	/**
	 * @param projection  perspective projection (it may be tilted by screen effects)
	 * @param a           eye-space plane {@code a x + b y + c z + d >= 0}: the side that is kept
	 * @param reversedZ   true for reversed depth (26.x), false for standard depth (1.21.11)
	 * @param zZeroToOne  true when the clip-space depth range is [0, 1]
	 * @return the oblique projection, or a copy of {@code projection} when the plane cannot be used
	 */
	public static Matrix4f apply(Matrix4fc projection, float a, float b, float c, float d, boolean reversedZ, boolean zZeroToOne) {
		Matrix4f result = new Matrix4f(projection);
		float nearNdc;
		float farNdc;
		float sgn;
		if (reversedZ) {
			nearNdc = 1.0f;
			farNdc = zZeroToOne ? 0.0f : -1.0f;
			sgn = -1.0f;
		} else {
			nearNdc = zZeroToOne ? 0.0f : -1.0f;
			farNdc = 1.0f;
			sgn = 1.0f;
		}

		Matrix4f inverse = projection.invert(new Matrix4f());
		// The plane is a covector: it goes to clip space through the transpose of the inverse.
		Vector4f clipPlane = inverse.transpose(new Matrix4f()).transform(new Vector4f(a, b, c, d));
		// Far-plane corner that lies furthest on the kept side.
		Vector4f q = new Vector4f(Math.signum(clipPlane.x), Math.signum(clipPlane.y), farNdc, 1.0f);
		inverse.transform(q);
		if (!Float.isFinite(q.w) || Math.abs(q.w) < 1.0e-8f) {
			return result;
		}
		float qx = q.x / q.w;
		float qy = q.y / q.w;
		float qz = q.z / q.w;

		float planeDotQ = a * qx + b * qy + c * qz + d;
		float wAtQ = projection.m03() * qx + projection.m13() * qy + projection.m23() * qz + projection.m33();
		if (!Float.isFinite(planeDotQ) || !Float.isFinite(wAtQ) || Math.abs(planeDotQ) < 1.0e-8f || (wAtQ > 0.0f && planeDotQ < 0.0f)) {
			return result;
		}

		float k = sgn * (farNdc - nearNdc) * wAtQ / planeDotQ;
		// JOML is column-major: mRC is row R, column C. New depth row = nearNdc * (w row) + sgn * k * plane.
		result.m02(nearNdc * projection.m03() + sgn * k * a);
		result.m12(nearNdc * projection.m13() + sgn * k * b);
		result.m22(nearNdc * projection.m23() + sgn * k * c);
		result.m32(nearNdc * projection.m33() + sgn * k * d);
		return result;
	}
}
