package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.api.PortalLink;
import com.renderingportal.api.PortalTransformation;
import com.renderingportal.portal.PortalMath;
import com.renderingportal.portal.PortalPlacement;
import com.renderingportal.portal.PortalTouch;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class PortalTouchTest {
	private static final Vec3 PLAYER = new Vec3(0.6, 1.8, 0.6);
	private static final Vec3 BOAT = new Vec3(1.375, 0.5625, 1.375);

	private static PortalLink plate(int x, int y, int z, Direction facing, Direction up, int w, int h) {
		PortalMath.Frame f = PortalMath.frame(new BlockPos(x, y, z), facing, up, w, h);
		return new PortalLink(null, null, f.center(), f.normal(), f.up(), w, h);
	}

	@Test
	void whoStandsOnAFloorPlateTouchesIt() {
		PortalLink floor = plate(0, 100, 0, Direction.UP, Direction.NORTH, 3, 3); // lies on the ground at y = 100
		assertTrue(PortalTouch.touches(floor, new Vec3(0.5, 100.9, 0.5), PLAYER));
		assertFalse(PortalTouch.touches(floor, new Vec3(0.5, 101.1, 0.5), PLAYER), "still in the air");
		assertFalse(PortalTouch.touches(floor, new Vec3(2.2, 100.9, 0.5), PLAYER), "beside the plate");
		assertFalse(PortalTouch.touches(floor, new Vec3(0.5, 98.0, 0.5), PLAYER), "in the cave below");
	}

	@Test
	void aBoatAgainstAWallTouchesThePlateOnIt() {
		PortalLink wall = plate(10, 100, 0, Direction.WEST, Direction.UP, 3, 3); // on the wall at x = 11
		assertTrue(PortalTouch.touches(wall, new Vec3(11.0 - 0.6875, 100.3, 0.5), BOAT));
		assertFalse(PortalTouch.touches(wall, new Vec3(10.0, 100.3, 0.5), BOAT));
	}

	@Test
	void onlyWhatIsRightBehindThePlateCounts() {
		PortalLink floor = plate(0, 100, 0, Direction.UP, Direction.NORTH, 3, 3);
		AABB below = PortalTouch.behind(floor, new Vec3(0.5, 100.9, 0.5), PLAYER);
		assertTrue(below.maxY < 100.0 && below.minY >= 99.9, "y " + below.minY + " .. " + below.maxY);
		assertTrue(below.minX > 0.2 && below.maxX < 0.8, "as wide as the body");
	}

	@Test
	void theServerRecognisesATouch() {
		PortalLink wall = plate(10, 100, 0, Direction.WEST, Direction.UP, 3, 3);
		// plate at x = 10.5: the step goes from just in front of it to just behind it
		double step = 1.0 / 1024.0;
		assertTrue(PortalTouch.isTouch(wall, new Vec3(10.5 - step, 100.3, 0.5), new Vec3(10.5 + step, 100.3, 0.5)));
		assertFalse(PortalTouch.isTouch(wall, new Vec3(10.2, 100.3, 0.5), new Vec3(10.6, 100.3, 0.5)));
		assertFalse(PortalTouch.isTouch(wall, new Vec3(10.5 + step, 100.3, 0.5), new Vec3(10.5 - step, 100.3, 0.5)), "from behind");
	}

	@Test
	void theWallDoesNotTakeTheSpeed() {
		PortalLink wall = plate(10, 100, 0, Direction.WEST, Direction.UP, 3, 3);
		assertEquals(new Vec3(0.7, 0.0, 0.1), PortalTouch.velocity(wall, new Vec3(0.0, 0.0, 0.1), new Vec3(0.7, 0.0, 0.2)));
		Vec3 bounced = new Vec3(-0.7, 0.0, 0.0);
		assertEquals(new Vec3(0.7, 0.0, 0.0), PortalTouch.velocity(wall, bounced, new Vec3(0.7, 0.0, 0.0)), "slime behind the plate does not turn it round");
		assertEquals(Vec3.ZERO, PortalTouch.velocity(wall, bounced, Vec3.ZERO), "nothing goes in with a speed that would bring it straight back");
		Vec3 faster = new Vec3(0.9, 0.0, 0.0);
		assertEquals(faster, PortalTouch.velocity(wall, faster, new Vec3(0.7, 0.0, 0.0)), "what the wall did not slow down keeps its own");
	}

	@Test
	void outOfAPlateOnAWallTheBoatIsNotInTheWall() {
		PortalLink in = plate(10, 100, 0, Direction.WEST, Direction.UP, 3, 3);
		PortalLink out = plate(40, 100, 0, Direction.EAST, Direction.UP, 3, 3); // on the wall at x = 40
		Vec3 c = PortalPlacement.center(in, out, PortalTransformation.between(in, out), new Vec3(10.5, 100.3, 0.5), BOAT, true);
		assertTrue(c.x - 0.6875 >= 40.0, "x " + c.x);
		assertTrue(c.x - 0.6875 < 40.1, "not farther than needed: x " + c.x);
	}
}
