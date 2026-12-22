package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.api.PortalLink;
import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import com.renderingportal.portal.PortalMath;
import com.renderingportal.portal.PortalPlacement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class PortalPlacementTest {
	private static final Vec3 PLAYER = new Vec3(0.6, 1.8, 0.6);
	private static final Vec3 BOAT = new Vec3(1.375, 0.5625, 1.375);
	private static final double HALF_PLAYER = 0.9;

	private static PortalLink plate(int x, int y, int z, Direction facing, Direction up, int w, int h) {
		PortalMath.Frame f = PortalMath.frame(new BlockPos(x, y, z), facing, up, w, h);
		return new PortalLink(null, null, f.center(), f.normal(), f.up(), w, h);
	}

	private static Vec3 through(PortalPlane from, PortalPlane to, Vec3 center, Vec3 size) {
		return PortalPlacement.center(from, to, PortalTransformation.between(from, to), center, size);
	}

	@Test
	void sameSizeWallsChangeNothing() {
		PortalLink a = plate(0, 100, 0, Direction.WEST, Direction.UP, 3, 3);
		PortalLink b = plate(40, 80, 7, Direction.NORTH, Direction.UP, 3, 3);
		PortalTransformation t = PortalTransformation.between(a, b);
		// in the middle, at the side, and on a road half a block lower than the plate
		for (Vec3 c : new Vec3[] {new Vec3(0.55, 100.9, 0.5), new Vec3(0.55, 100.9, 1.95), new Vec3(0.7, 100.4, -0.95), new Vec3(0.6, 102.8, 0.5)}) {
			assertEquals(0.0, t.point(c).distanceTo(through(a, b, c, PLAYER)), 1.0e-9);
			assertEquals(0.0, t.point(c).distanceTo(through(a, b, c, BOAT)), 1.0e-9);
		}
	}

	@Test
	void outOfAWallAfterAFallTheFeetAreOnItsLowerEdge() {
		PortalLink floor = plate(12, 104, 0, Direction.UP, Direction.NORTH, 3, 3);
		PortalLink wall = plate(30, 100, 0, Direction.EAST, Direction.UP, 3, 3);
		// anywhere in the floor plate
		for (double x = 11.1; x <= 13.9; x += 0.2) {
			for (double z = -0.9; z <= 1.9; z += 0.2) {
				Vec3 c = through(floor, wall, new Vec3(x, 104.2, z), PLAYER);
				assertTrue(c.y - HALF_PLAYER >= 99.9999 && c.y + HALF_PLAYER <= 103.0001, "feet at " + (c.y - HALF_PLAYER));
				assertTrue(c.z - 0.3 >= -1.0001 && c.z + 0.3 <= 2.0001, "z " + c.z);
				assertEquals(30.5 + 0.3, c.x, 1.0e-9);
			}
		}
	}

	@Test
	void outOfAFloorOrCeilingTheWholeBodyIsInFrontOfThePlate() {
		PortalLink wall = plate(12, 100, 0, Direction.WEST, Direction.UP, 3, 3);
		PortalLink floor = plate(36, 100, 0, Direction.UP, Direction.NORTH, 3, 3);
		PortalLink ceiling = plate(36, 114, 0, Direction.DOWN, Direction.NORTH, 3, 3);
		Vec3 in = new Vec3(12.6, 100.9, 0.5);
		Vec3 up = through(wall, floor, in, PLAYER);
		assertEquals(100.5, up.y - HALF_PLAYER, 0.01);
		assertTrue(up.z - 0.3 >= -1.0 && up.z + 0.3 <= 2.0);
		assertEquals(114.5, through(wall, ceiling, in, PLAYER).y + HALF_PLAYER, 0.01);
	}

	@Test
	void outOfTheBackOfAFloorPlateTheBodyIsBelowIt() {
		PortalLink wall = plate(12, 100, 0, Direction.WEST, Direction.UP, 3, 3);
		PortalLink floor = plate(36, 100, 0, Direction.UP, Direction.NORTH, 3, 3);
		Vec3 c = through(wall, floor, new Vec3(12.4, 100.9, 0.5), PLAYER);
		assertEquals(100.5, c.y + HALF_PLAYER, 0.01);
		assertEquals(-0.2, PortalPlacement.velocity(floor, c, new Vec3(0.0, -0.2, 0.0)).y, 1.0e-9);
	}

	@Test
	void fromATallPlateIntoASmallOneNobodyComesOutInTheWallAroundIt() {
		PortalLink big = plate(0, 100, 0, Direction.WEST, Direction.UP, 5, 5);
		PortalLink small = plate(40, 100, 0, Direction.EAST, Direction.UP, 3, 3);
		Vec3 c = through(big, small, new Vec3(0.6, 100.9, 2.6), PLAYER);
		assertEquals(100.0, c.y - HALF_PLAYER, 0.01);
		assertTrue(c.z - 0.3 >= -1.0001 && c.z + 0.3 <= 2.0001, "z " + c.z);
	}

	@Test
	void aBodyTallerThanThePlateStandsOnItsLowerEdge() {
		PortalLink floor = plate(12, 104, 0, Direction.UP, Direction.NORTH, 1, 1);
		PortalLink wall = plate(30, 100, 0, Direction.EAST, Direction.UP, 1, 1);
		assertEquals(100.0, through(floor, wall, new Vec3(12.5, 104.3, 0.5), PLAYER).y - HALF_PLAYER, 0.01);
	}

	@Test
	void outOfAFloorEverybodyJumps() {
		PortalLink floor = plate(36, 100, 0, Direction.UP, Direction.NORTH, 3, 3);
		Vec3 above = new Vec3(36.5, 101.4, 0.5);
		assertEquals(new Vec3(0.1, PortalPlacement.MIN_FLOOR_EXIT_SPEED, 0.0), PortalPlacement.velocity(floor, above, new Vec3(0.1, 0.2, 0.0)));
		assertEquals(new Vec3(0.0, 1.7, 0.0), PortalPlacement.velocity(floor, above, new Vec3(0.0, 1.7, 0.0)));
		PortalLink wall = plate(30, 100, 0, Direction.EAST, Direction.UP, 3, 3);
		assertEquals(new Vec3(0.2, 0.0, 0.0), PortalPlacement.velocity(wall, above, new Vec3(0.2, 0.0, 0.0)));
	}

	@Test
	void aFallThatWasTurnedDoesNotHurt() {
		assertEquals(0.0, PortalPlacement.fallDistance(20.0, -1.6, 0.0));
		assertEquals(0.0, PortalPlacement.fallDistance(20.0, -1.6, 1.6));
		assertEquals(20.0, PortalPlacement.fallDistance(20.0, -1.6, -1.6));
		assertEquals(5.0, PortalPlacement.fallDistance(20.0, -1.6, -0.8), 1.0e-9);
		assertEquals(0.0, PortalPlacement.fallDistance(0.0, 0.0, -1.6));
	}
}
