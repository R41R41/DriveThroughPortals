package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import com.renderingportal.viewmath.PaneGeometry;
import com.renderingportal.viewmath.PortalViewMath;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** Virtual camera, clip plane and cover quad of a portal view, for wall / floor / ceiling plates. */
class PortalViewMathTest {
	private record Plate(Vec3 center, Vec3 normal, Vec3 up, double width, double height) implements PortalPlane {
		private static final UUID ID = UUID.randomUUID();

		@Override
		public UUID id() {
			return ID;
		}

		@Override
		public ResourceKey<Level> dimension() {
			return null;
		}
	}

	private static final Vec3 UP = new Vec3(0, 1, 0);

	private static Plate[] plates() {
		return new Plate[] {
				new Plate(new Vec3(10, 64, 0), new Vec3(0, 0, -1), UP, 3, 3),
				new Plate(new Vec3(-20, 70, 30), new Vec3(1, 0, 0), UP, 8, 4),
				new Plate(new Vec3(5, 60, 5), new Vec3(0, 1, 0), new Vec3(0, 0, -1), 5, 7),
				new Plate(new Vec3(40, 90, -8), new Vec3(0, -1, 0), new Vec3(1, 0, 0), 16, 2),
				new Plate(new Vec3(0, 65, 12), new Vec3(-1, 0, 0), UP, 4, 4),
		};
	}

	private static Matrix4f lookRotation(Vec3 position, Vec3 target) {
		Vec3 f = target.subtract(position).normalize();
		Vector3f up = Math.abs(f.y) > 0.99 ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0);
		return new Matrix4f().lookAt(0, 0, 0, (float) f.x, (float) f.y, (float) f.z, up.x, up.y, up.z);
	}

	/** A world point seen through the portal appears in the same eye direction from the virtual camera. */
	@Test
	void virtualCameraSeesTheTransformedPointInTheSameEyeDirection() {
		Random random = new Random(3);
		for (Plate a : plates()) {
			for (Plate b : plates()) {
				for (int i = 0; i < 20; i++) {
					Vec3 cam = a.center().add(a.normal().scale((random.nextBoolean() ? 1 : -1) * (0.5 + random.nextDouble() * 10)))
							.add(a.right().scale((random.nextDouble() - 0.5) * 4)).add(a.up().scale((random.nextDouble() - 0.5) * 4));
					Matrix4f viewA = lookRotation(cam, a.center());
					PortalViewMath.View v = PortalViewMath.compute(a, b, cam, viewA);
					PortalTransformation t = PortalTransformation.between(a, b);
					Vec3 p = cam.add(new Vec3(random.nextDouble() - 0.5, random.nextDouble() - 0.5, random.nextDouble() - 0.5).scale(30));
					Vector3f eyeA = viewA.transformDirection(new Vector3f((float) (p.x - cam.x), (float) (p.y - cam.y), (float) (p.z - cam.z)));
					Vec3 q = t.point(p);
					Vector3f eyeB = v.viewRotation().transformDirection(new Vector3f((float) (q.x - v.cameraPos().x), (float) (q.y - v.cameraPos().y), (float) (q.z - v.cameraPos().z)));
					assertEquals(eyeA.x, eyeB.x, 2.0e-3f);
					assertEquals(eyeA.y, eyeB.y, 2.0e-3f);
					assertEquals(eyeA.z, eyeB.z, 2.0e-3f);
				}
			}
		}
	}

	/** The exit plane is the boundary of the kept half space, the world in front of the exit (seen through the entrance front) is kept. */
	@Test
	void clipPlaneIsTheExitPlaneAndKeepsTheWorldBeyondIt() {
		Random random = new Random(5);
		for (Plate a : plates()) {
			for (Plate b : plates()) {
				for (int sign : new int[] {1, -1}) {
					Vec3 cam = a.center().add(a.normal().scale(sign * (1 + random.nextDouble() * 5))).add(a.up().scale(0.3));
					Matrix4f viewA = lookRotation(cam, a.center());
					PortalViewMath.View v = PortalViewMath.compute(a, b, cam, viewA);
					assertEquals(sign, v.side());
					float[] p = v.eyeClipPlane();
					// a point on the exit plane evaluates to 0 in eye space
					Vec3 onPlane = b.center().add(b.right().scale(0.7)).add(b.up().scale(-0.4));
					Vector3f e = v.viewRotation().transformDirection(new Vector3f(
							(float) (onPlane.x - v.cameraPos().x), (float) (onPlane.y - v.cameraPos().y), (float) (onPlane.z - v.cameraPos().z)));
					assertEquals(0.0f, p[0] * e.x + p[1] * e.y + p[2] * e.z + p[3], 2.0e-3f);
					// a point further along the clip normal is kept (positive), the opposite one is dropped
					Vec3 kept = onPlane.add(v.clipNormal().scale(2));
					Vec3 dropped = onPlane.subtract(v.clipNormal().scale(2));
					assertTrue(evalPlane(v, kept) > 1.9f);
					assertTrue(evalPlane(v, dropped) < -1.9f);
					// the virtual camera is on the dropped side (it is "behind" the exit plane)
					assertTrue(evalPlane(v, v.cameraPos()) < 0.0f);
				}
			}
		}
	}

	private static float evalPlane(PortalViewMath.View v, Vec3 point) {
		Vector3f e = v.viewRotation().transformDirection(new Vector3f(
				(float) (point.x - v.cameraPos().x), (float) (point.y - v.cameraPos().y), (float) (point.z - v.cameraPos().z)));
		float[] p = v.eyeClipPlane();
		return p[0] * e.x + p[1] * e.y + p[2] * e.z + p[3];
	}

	@Test
	void coverQuadAppearsOnlyJustBeforeTheCrossingAndLiesBehindThePlane() {
		for (Plate a : plates()) {
			// 0.04 in front of the middle of the plate (closer than the quad at 0.07), looking through it
			Vec3 cam = a.center().add(a.normal().scale(0.04));
			Matrix4f view = lookRotation(cam, a.center().subtract(a.normal()));
			List<Vector3f> cover = PaneGeometry.nearPlaneCover(a, cam, view);
			assertFalse(cover.isEmpty(), "cover needed right in front of the plate");
			assertEquals(0, cover.size() % 3);
			for (Vector3f vtx : cover) {
				// camera-relative: the plate center is at (center - cam); vertices must be on the far side of the plane
				double dist = (vtx.x - (a.center().x - cam.x)) * a.normal().x + (vtx.y - (a.center().y - cam.y)) * a.normal().y
						+ (vtx.z - (a.center().z - cam.z)) * a.normal().z;
				assertTrue(dist <= 1.0e-4, "cover vertex must lie on the far side of the plane");
			}
			// far away: no cover
			Vec3 far = a.center().add(a.normal().scale(2.0));
			assertTrue(PaneGeometry.nearPlaneCover(a, far, lookRotation(far, a.center())).isEmpty());
			// beside the plate (not over it): no cover
			Vec3 beside = a.center().add(a.normal().scale(0.04)).add(a.right().scale(a.width() * 0.5 + 3));
			assertTrue(PaneGeometry.nearPlaneCover(a, beside, lookRotation(beside, a.center())).isEmpty());
		}
	}
}
