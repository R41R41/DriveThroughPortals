package com.renderingportal.viewmath;

import com.renderingportal.api.PortalPlane;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Geometry of the see-through pane that is drawn over a portal plate. Pure math (unit-tested). */
public final class PaneGeometry {
	/** Eye-space depth of the cover quad: just beyond the near plane (0.05). */
	private static final float COVER_Z = -0.07f;

	private PaneGeometry() {
	}

	/** The four corners of the plate, counter-clockwise seen from the front. Camera-relative when {@code origin} is the camera. */
	public static Vector3f[] corners(PortalPlane plate, Vec3 origin) {
		Vec3 c = plate.center().subtract(origin);
		Vec3 r = plate.right().scale(plate.width() * 0.5);
		Vec3 u = plate.up().scale(plate.height() * 0.5);
		return new Vector3f[] {
				toVec(c.subtract(r).subtract(u)),
				toVec(c.add(r).subtract(u)),
				toVec(c.add(r).add(u)),
				toVec(c.subtract(r).add(u))
		};
	}

	private static Vector3f toVec(Vec3 v) {
		return new Vector3f((float) v.x, (float) v.y, (float) v.z);
	}

	/** Distance from {@code p} to the plate rectangle (0 when it is right in front of / behind it). */
	public static double distanceToPlate(PortalPlane plate, Vec3 p) {
		Vec3 rel = p.subtract(plate.center());
		double x = Math.max(0.0, Math.abs(rel.dot(plate.right())) - plate.width() * 0.5);
		double y = Math.max(0.0, Math.abs(rel.dot(plate.up())) - plate.height() * 0.5);
		double z = rel.dot(plate.normal());
		return Math.sqrt(x * x + y * y + z * z);
	}

	/**
	 * When the camera is closer to the plate than its near plane, the pane gets a hole (its triangles are clipped away).
	 * This builds a quad just beyond the near plane, clipped to the far side of the portal plane: a pixel belongs to the
	 * hole exactly when its ray has already crossed the plane before it reaches the quad.
	 *
	 * @param viewRotation the camera's world-to-eye rotation
	 * @return triangles (3 vertices each, camera-relative world coordinates), empty when no cover is needed
	 */
	public static List<Vector3f> nearPlaneCover(PortalPlane plate, Vec3 cameraPos, Matrix4fc viewRotation) {
		List<Vector3f> out = new ArrayList<>();
		double signed = cameraPos.subtract(plate.center()).dot(plate.normal());
		double planeDistance = Math.abs(signed);
		// only when the camera is over the plate: its rays through the hole cross the plane inside the rectangle
		if (planeDistance >= 0.3 || distanceToPlate(plate, cameraPos) >= planeDistance + 0.02) {
			return out;
		}
		Matrix4f inverse = viewRotation.invert(new Matrix4f());
		float e = 1.0f;
		Vector3f[] quad = {
				inverse.transformPosition(new Vector3f(-e, -e, COVER_Z)),
				inverse.transformPosition(new Vector3f(e, -e, COVER_Z)),
				inverse.transformPosition(new Vector3f(e, e, COVER_Z)),
				inverse.transformPosition(new Vector3f(-e, e, COVER_Z))
		};
		// signed distance to the plate plane, positive on the camera's side (camera-relative coordinates)
		Vec3 n = plate.normal();
		double side = signed >= 0.0 ? 1.0 : -1.0;
		Vec3 centerRel = plate.center().subtract(cameraPos);
		double[] dist = new double[4];
		for (int i = 0; i < 4; i++) {
			dist[i] = side * ((quad[i].x - centerRel.x) * n.x + (quad[i].y - centerRel.y) * n.y + (quad[i].z - centerRel.z) * n.z);
		}
		// Sutherland-Hodgman: keep the far side (dist <= 0)
		List<Vector3f> kept = new ArrayList<>(6);
		for (int i = 0; i < 4; i++) {
			int j = (i + 1) % 4;
			Vector3f a = quad[i];
			Vector3f b = quad[j];
			if (dist[i] <= 0.0) {
				kept.add(a);
			}
			if ((dist[i] <= 0.0) != (dist[j] <= 0.0)) {
				float t = (float) (dist[i] / (dist[i] - dist[j]));
				kept.add(new Vector3f(a).lerp(b, t));
			}
		}
		for (int i = 1; i + 1 < kept.size(); i++) {
			out.add(kept.get(0));
			out.add(kept.get(i));
			out.add(kept.get(i + 1));
		}
		return out;
	}

	/** Two triangles that cover the whole screen right in front of the camera (camera-relative world coordinates). */
	public static List<Vector3f> fullScreenCover(Matrix4fc viewRotation) {
		Matrix4f inverse = viewRotation.invert(new Matrix4f());
		float e = 1.0f;
		Vector3f a = inverse.transformPosition(new Vector3f(-e, -e, COVER_Z));
		Vector3f b = inverse.transformPosition(new Vector3f(e, -e, COVER_Z));
		Vector3f c = inverse.transformPosition(new Vector3f(e, e, COVER_Z));
		Vector3f d = inverse.transformPosition(new Vector3f(-e, e, COVER_Z));
		return List.of(a, b, c, a, c, d);
	}
}
