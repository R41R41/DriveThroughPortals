package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import com.renderingportal.portal.PortalMath;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Checks the full 3D transformation for every pair of portal orientations. */
class PortalTransformationTest {
	private static final double EPS = 1.0e-9;

	/** Plain plate used by the tests. */
	private record Plate(Vec3 center, Vec3 normal, Vec3 up, double width, double height, String name) implements PortalPlane {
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

	/** All 12 orientations: 4 walls, and floor and ceiling with 4 "up" directions each. */
	private static List<Plate> allPlates(BlockPos anchor, int width, int height) {
		List<Plate> plates = new ArrayList<>();
		for (Direction facing : Direction.values()) {
			Direction[] ups = facing.getAxis() == Direction.Axis.Y
					? new Direction[] {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST}
					: new Direction[] {Direction.UP};
			for (Direction up : ups) {
				PortalMath.Frame f = PortalMath.frame(anchor, facing, up, width, height);
				plates.add(new Plate(f.center(), f.normal(), f.up(), width, height, facing + "/" + up));
			}
		}
		return plates;
	}

	private static void assertVec(Vec3 expected, Vec3 actual, String message) {
		assertEquals(expected.x, actual.x, 1.0e-5, message + " x");
		assertEquals(expected.y, actual.y, 1.0e-5, message + " y");
		assertEquals(expected.z, actual.z, 1.0e-5, message + " z");
	}

	@Test
	void framesAreOrthonormalAndRightHanded() {
		for (Plate p : allPlates(new BlockPos(3, 70, -5), 3, 3)) {
			assertEquals(1.0, p.normal().length(), EPS, p.name());
			assertEquals(1.0, p.up().length(), EPS, p.name());
			assertEquals(0.0, p.normal().dot(p.up()), EPS, p.name());
			// normal = up x right  <=>  right = normal x up
			assertVec(p.up().cross(p.right()), p.normal(), p.name() + " normal=up x right");
		}
	}

	@Test
	void everyPairIsAProperRotationThatMapsFrontToFront() {
		Random rnd = new Random(42);
		List<Plate> as = allPlates(new BlockPos(10, 64, 10), 3, 3);
		List<Plate> bs = allPlates(new BlockPos(-40, 90, 25), 5, 2);
		int pairs = 0;
		for (Plate a : as) {
			for (Plate b : bs) {
				pairs++;
				PortalTransformation t = PortalTransformation.between(a, b);
				String label = a.name() + " -> " + b.name();
				// Centers.
				assertVec(b.center(), t.point(a.center()), label + " center");
				// Axes: right -> -right, up -> up, normal -> -normal.
				assertVec(b.right().scale(-1), t.vector(a.right()), label + " right");
				assertVec(b.up(), t.vector(a.up()), label + " up");
				assertVec(b.normal().scale(-1), t.vector(a.normal()), label + " normal");
				// Rotation (determinant +1, orthonormal).
				double[] m = t.rotationMatrix();
				double det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]);
				assertEquals(1.0, det, 1.0e-9, label + " det");
				// Random vectors keep their length; points keep their distances.
				for (int i = 0; i < 5; i++) {
					Vec3 v = new Vec3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian());
					assertEquals(v.length(), t.vector(v).length(), 1.0e-9, label + " length");
					Vec3 p = new Vec3(rnd.nextGaussian() * 5, rnd.nextGaussian() * 5, rnd.nextGaussian() * 5);
					Vec3 q = new Vec3(rnd.nextGaussian() * 5, rnd.nextGaussian() * 5, rnd.nextGaussian() * 5);
					assertEquals(p.distanceTo(q), t.point(p).distanceTo(t.point(q)), 1.0e-9, label + " distance");
				}
				// A body that goes into the front of A comes out of the front of B.
				Vec3 into = a.normal().scale(-1);
				Vec3 out = t.vector(into);
				assertTrue(out.dot(b.normal()) > 0.999, label + " leaves the front face");
				// Local coordinates: (x, y, z) -> (-x, y, -z).
				Vec3 local = new Vec3(0.7, -0.4, 1.3);
				Vec3 pa = a.center().add(a.right().scale(local.x)).add(a.up().scale(local.y)).add(a.normal().scale(local.z));
				Vec3 pb = b.center().add(b.right().scale(-local.x)).add(b.up().scale(local.y)).add(b.normal().scale(-local.z));
				assertVec(pb, t.point(pa), label + " local mapping");
				// Inverse.
				Vec3 back = t.inverse().point(t.point(pa));
				assertVec(pa, back, label + " inverse");
				assertVec(a.normal(), t.inverse().vector(t.vector(a.normal())), label + " inverse vector");
			}
		}
		assertEquals(144 * 1, pairs);
	}

	@Test
	void quaternionMatchesTheMatrix() {
		List<Plate> plates = allPlates(new BlockPos(0, 64, 0), 3, 3);
		for (Plate a : plates) {
			for (Plate b : plates) {
				PortalTransformation t = PortalTransformation.between(a, b);
				Vec3 v = new Vec3(0.3, -1.2, 0.8);
				org.joml.Vector3d r = t.rotation().transform(new org.joml.Vector3d(v.x, v.y, v.z));
				assertVec(t.vector(v), new Vec3(r.x, r.y, r.z), a.name() + " -> " + b.name() + " quaternion");
			}
		}
	}

	@Test
	void viewDirectionFollowsTheRotation() {
		Random rnd = new Random(7);
		List<Plate> plates = allPlates(new BlockPos(0, 64, 0), 3, 3);
		for (Plate a : plates) {
			for (Plate b : plates) {
				PortalTransformation t = PortalTransformation.between(a, b);
				for (int i = 0; i < 20; i++) {
					float yaw = (float) (rnd.nextDouble() * 360.0 - 180.0);
					float pitch = (float) (rnd.nextDouble() * 160.0 - 80.0);
					Vec3 forward = PortalTransformation.lookVector(yaw, pitch);
					PortalTransformation.Look look = t.look(yaw, pitch);
					Vec3 expected = t.vector(forward);
					Vec3 actual = PortalTransformation.lookVector(look.yaw(), look.pitch());
					assertVec(expected, actual, a.name() + " -> " + b.name() + " look " + yaw + "," + pitch);
				}
			}
		}
	}

	@Test
	void goingThereAndBackRestoresThePose() {
		Random rnd = new Random(11);
		List<Plate> plates = allPlates(new BlockPos(0, 64, 0), 3, 3);
		for (Plate a : plates) {
			for (Plate b : plates) {
				PortalTransformation t = PortalTransformation.between(a, b);
				for (int i = 0; i < 10; i++) {
					float yaw = (float) (rnd.nextDouble() * 360.0 - 180.0);
					float pitch = (float) (rnd.nextDouble() * 170.0 - 85.0);
					PortalTransformation.Look there = t.look(yaw, pitch);
					PortalTransformation.Look back = t.inverse().look(there.yaw(), there.pitch());
					Vec3 expected = PortalTransformation.lookVector(yaw, pitch);
					Vec3 actual = PortalTransformation.lookVector(back.yaw(), back.pitch());
					assertVec(expected, actual, a.name() + " <-> " + b.name());
				}
			}
		}
	}

	@Test
	void lookingStraightUpOrDownKeepsAUsefulYaw() {
		// Wall -> ceiling: a level look direction along the wall normal becomes straight down/up. The yaw must
		// come from where the head-up vector went, not be arbitrary.
		Plate wall = allPlates(new BlockPos(0, 64, 0), 3, 3).stream().filter(p -> p.name().equals("north/up")).findFirst().orElseThrow();
		Plate floor = allPlates(new BlockPos(0, 64, 0), 3, 3).stream().filter(p -> p.name().equals("up/north")).findFirst().orElseThrow();
		PortalTransformation t = PortalTransformation.between(wall, floor);
		// Looking into the wall portal (south->north is wall normal -z... look along -normal): 
		Vec3 into = wall.normal().scale(-1);
		float yaw = (float) Math.toDegrees(Math.atan2(-into.x, into.z));
		PortalTransformation.Look look = t.look(yaw, 0.0f);
		// Floor portal exit goes up: pitch must be about -90 (looking up).
		assertEquals(-90.0, look.pitch(), 1.0e-3);
		// Head-up of the entity (0,1,0) maps to the floor plate's up (north = -z); looking straight up, the
		// head-up points opposite to the horizontal forward, so the horizontal forward is +z (south), yaw 0.
		assertEquals(0.0, Math.abs(((look.yaw() + 540.0f) % 360.0f) - 180.0f), 1.0e-3);
	}

	@Test
	void oldVerticalPortalsKeepTheirGeometry() {
		BlockPos anchor = new BlockPos(5, 64, -9);
		for (Direction facing : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
			PortalMath.Frame f = PortalMath.frame(anchor, facing, Direction.UP, 3, 3);
			assertVec(PortalMath.centerOf(anchor, 3), f.center(), facing + " center");
			assertVec(PortalMath.normal(facing), f.normal(), facing + " normal");
			assertVec(PortalMath.right(facing), f.right(), facing + " right");
			assertVec(new Vec3(0, 1, 0), f.up(), facing + " up");
		}
		assertEquals(-1, PortalMath.minIndex(3));
		assertEquals(1, PortalMath.maxIndex(3));
		assertEquals(0, PortalMath.minIndex(1));
		assertEquals(0, PortalMath.maxIndex(1));
		assertEquals(-1, PortalMath.minIndex(4));
		assertEquals(2, PortalMath.maxIndex(4));
		assertEquals(-7, PortalMath.minIndex(16));
		assertEquals(8, PortalMath.maxIndex(16));
	}

	@Test
	void crossingIsFoundFromBothSidesAndAtAnySpeed() {
		Plate p = new Plate(new Vec3(0.5, 65.5, 0.5), new Vec3(0, 0, -1), new Vec3(0, 1, 0), 3, 3, "n");
		// Walk in from the front.
		assertFalse(Double.isNaN(PortalMath.crossingT(p, new Vec3(0.5, 65.5, -2.0), new Vec3(0.5, 65.5, 3.0), 0)));
		// From the back.
		assertFalse(Double.isNaN(PortalMath.crossingT(p, new Vec3(0.5, 65.5, 3.0), new Vec3(0.5, 65.5, -2.0), 0)));
		// A very fast move (40 blocks in one step) that jumps far past the plate.
		double t = PortalMath.crossingT(p, new Vec3(0.5, 65.5, 20.0), new Vec3(0.5, 65.5, -20.0), 0);
		assertEquals(0.5 - 0.5 / 40.0, t, 1.0e-9);
		// Misses: beside, above, and not reaching the plane.
		assertTrue(Double.isNaN(PortalMath.crossingT(p, new Vec3(3.0, 65.5, 2.0), new Vec3(3.0, 65.5, -2.0), 0)));
		assertTrue(Double.isNaN(PortalMath.crossingT(p, new Vec3(0.5, 69.0, 2.0), new Vec3(0.5, 69.0, -2.0), 0)));
		assertTrue(Double.isNaN(PortalMath.crossingT(p, new Vec3(0.5, 65.5, 2.0), new Vec3(0.5, 65.5, 0.7), 0)));
		// Parallel to the plane.
		assertTrue(Double.isNaN(PortalMath.crossingT(p, new Vec3(-5, 65.5, 1.0), new Vec3(5, 65.5, 1.0), 0)));
		// A point that stops exactly on the plane counts as behind it: it crosses once, not twice. (The front
		// of this plate is the -z side.)
		assertFalse(Double.isNaN(PortalMath.crossingT(p, new Vec3(0.5, 65.5, -0.5), new Vec3(0.5, 65.5, 0.5), 0)));
		assertTrue(Double.isNaN(PortalMath.crossingT(p, new Vec3(0.5, 65.5, 0.5), new Vec3(0.5, 65.5, 2.0), 0)));
	}

	@Test
	void floorPortalCrossingWorks() {
		PortalMath.Frame f = PortalMath.frame(new BlockPos(0, 64, 0), Direction.UP, Direction.NORTH, 3, 3);
		Plate floor = new Plate(f.center(), f.normal(), f.up(), 3, 3, "floor");
		// Falling in from above (front side) at 6 blocks per tick.
		assertFalse(Double.isNaN(PortalMath.crossingT(floor, new Vec3(0.5, 68.0, 0.5), new Vec3(0.5, 62.0, 0.5), 0)));
		// Beside the plate.
		assertTrue(Double.isNaN(PortalMath.crossingT(floor, new Vec3(3.5, 68.0, 0.5), new Vec3(3.5, 62.0, 0.5), 0)));
	}
}
