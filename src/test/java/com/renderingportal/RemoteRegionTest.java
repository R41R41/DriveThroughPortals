package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.remote.RemoteRegion;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.Test;

/** The chunk area in front of a portal exit: long along the normal, narrow across it. */
class RemoteRegionTest {
	@Test
	void packRoundTrips() {
		for (int x : new int[] {-30000000, -1, 0, 1, 12345}) {
			for (int z : new int[] {-77, 0, 5, 29999999}) {
				long p = RemoteRegion.pack(x, z);
				assertEquals(x, RemoteRegion.unpackX(p));
				assertEquals(z, RemoteRegion.unpackZ(p));
			}
		}
	}

	@Test
	void eastFacingExitIsLongAlongXAndNarrowAlongZ() {
		LongArrayList chunks = RemoteRegion.chunks(0.5, 0.5, 1, 0, 3, RemoteRegion.depthFor(3, 3));
		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (long c : chunks) {
			minX = Math.min(minX, RemoteRegion.unpackX(c));
			maxX = Math.max(maxX, RemoteRegion.unpackX(c));
			minZ = Math.min(minZ, RemoteRegion.unpackZ(c));
			maxZ = Math.max(maxZ, RemoteRegion.unpackZ(c));
		}
		assertTrue(maxX >= 6, "reaches the depth in front");
		assertTrue(minX >= -2, "does not go far behind");
		assertTrue(maxZ - minZ <= 6, "narrow across: " + (maxZ - minZ));
		assertTrue(chunks.size() < 100 && chunks.size() > 20, "size " + chunks.size());
		// nearest first
		long first = chunks.getLong(0);
		assertTrue(Math.abs(RemoteRegion.unpackX(first)) <= 1 && Math.abs(RemoteRegion.unpackZ(first)) <= 1);
	}

	@Test
	void diagonalAndFloorExits() {
		assertTrue(RemoteRegion.chunks(0, 0, 1, 1, 3, 120).size() > 20);
		// floor plate: normal has no horizontal part -> a square around it
		LongArrayList floor = RemoteRegion.chunks(0, 0, 0, 0, 3, 120);
		assertTrue(floor.size() > 30 && floor.size() < 200, "floor size " + floor.size());
	}

	@Test
	void depthGrowsWithPlateSizeButIsCapped() {
		assertEquals(RemoteRegion.MIN_DEPTH_BLOCKS, RemoteRegion.depthFor(1, 1));
		assertEquals(RemoteRegion.MAX_DEPTH_BLOCKS, RemoteRegion.depthFor(16, 16));
	}
}
