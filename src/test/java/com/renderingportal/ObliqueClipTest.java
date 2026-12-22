package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.viewmath.ObliqueClip;
import java.util.Random;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/** Checks the oblique near plane for standard and reversed depth, in both clip-space depth ranges. */
class ObliqueClipTest {
	private static Matrix4f perspective(boolean reversed, boolean zeroToOne) {
		float fov = (float) Math.toRadians(70.0);
		float zNear = 0.05f;
		float zFar = 512.0f;
		Matrix4f m = new Matrix4f();
		return reversed ? m.setPerspective(fov, 16.0f / 9.0f, zFar, zNear, zeroToOne) : m.setPerspective(fov, 16.0f / 9.0f, zNear, zFar, zeroToOne);
	}

	private static float ndcZ(Matrix4f p, Vector3f e) {
		Vector4f c = p.transform(new Vector4f(e, 1.0f));
		return c.z / c.w;
	}

	private static boolean inside(Matrix4f p, Vector3f e, boolean reversed, boolean zeroToOne) {
		Vector4f c = p.transform(new Vector4f(e, 1.0f));
		if (c.w <= 0.0f) {
			return false;
		}
		float z = c.z / c.w;
		float lo = zeroToOne ? 0.0f : -1.0f;
		return z >= lo - 1.0e-4f && z <= 1.0f + 1.0e-4f && Math.abs(c.x / c.w) <= 1.0f && Math.abs(c.y / c.w) <= 1.0f;
	}

	@Test
	void planePointsLandOnTheNearPlaneAndTheDroppedSideIsClipped() {
		Random random = new Random(7);
		for (boolean reversed : new boolean[] {true, false}) {
			for (boolean zeroToOne : new boolean[] {true, false}) {
				float nearNdc = reversed ? 1.0f : (zeroToOne ? 0.0f : -1.0f);
				for (int i = 0; i < 200; i++) {
					Matrix4f p = perspective(reversed, zeroToOne);
					// a plane 3..40 blocks in front, with a random tilt towards the camera side being dropped
					Vector3f n = new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, -(0.3f + random.nextFloat())).normalize();
					float dist = 3.0f + random.nextFloat() * 37.0f;
					// kept side: n . e + d >= 0 with n pointing away from the camera (negative z), plane at distance dist
					float d = -n.dot(0.0f, 0.0f, -dist);
					Matrix4f o = ObliqueClip.apply(p, n.x, n.y, n.z, d, reversed, zeroToOne);

					// points on the plane inside the view: z_ndc must equal the near NDC depth
					for (int j = 0; j < 10; j++) {
						float x = (random.nextFloat() - 0.5f) * 2.0f * dist * 0.5f;
						float y = (random.nextFloat() - 0.5f) * 2.0f * dist * 0.3f;
						// solve n.z * z = -d - n.x x - n.y y
						float z = (-d - n.x * x - n.y * y) / n.z;
						Vector3f onPlane = new Vector3f(x, y, z);
						assertEquals(nearNdc, ndcZ(o, onPlane), 2.0e-3f, "plane point must be on the near plane");
					}

					// a point clearly on the dropped side (between camera and plane) is not visible
					Vector3f dropped = new Vector3f(0.0f, 0.0f, -dist * 0.5f);
					if (n.dot(dropped) + d < -0.5f) {
						assertTrue(!inside(o, dropped, reversed, zeroToOne), "dropped side must be clipped");
					}
					// a point clearly on the kept side and in the original view is still visible
					Vector3f kept = new Vector3f(0.0f, 0.0f, -(dist + 20.0f));
					if (n.dot(kept) + d > 0.5f && inside(p, kept, reversed, zeroToOne)) {
						assertTrue(inside(o, kept, reversed, zeroToOne), "kept side must stay visible");
					}
				}
			}
		}
	}
}
