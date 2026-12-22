package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.renderingportal.portal.PortalCrossings;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class StepStartTest {
	private static final Vec3 NOW = new Vec3(0.56, 70.2, 11.29);

	@Test
	void staleOldPositionInFrontOfThePortalIsNotUsed() {
		// the numbers of the race that found this: arrived at z=5.13, old position still 4.11, six ticks later at z=11.29
		Vec3 stale = new Vec3(0.57, 70.2, 4.11);
		Vec3 seen = new Vec3(0.56, 70.2, 10.27);
		assertEquals(seen, PortalCrossings.stepStart(NOW, stale, seen));
	}

	@Test
	void afterATeleportTheOldPositionIsUsed() {
		assertEquals(NOW, PortalCrossings.stepStart(NOW, NOW, new Vec3(0.56, 70.2, -20)));
	}

	@Test
	void unknownEntityUsesTheOldPosition() {
		Vec3 old = new Vec3(0.56, 70.2, 10.27);
		assertEquals(old, PortalCrossings.stepStart(NOW, old, null));
	}
}
