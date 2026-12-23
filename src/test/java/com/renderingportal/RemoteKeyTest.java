package com.renderingportal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.renderingportal.remote.RemoteKey;
import com.renderingportal.remote.RemoteRegion;
import java.util.Arrays;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

class RemoteKeyTest {
	private static ResourceKey<Level> dimension(String ns, String path) {
		return ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(ns, path));
	}

	@Test
	void aFarCopyKnowsItsDimension() {
		for (ResourceKey<Level> d : Arrays.asList(dimension("minecraft", "overworld"), dimension("some_mod", "deep/caves"))) {
			ResourceKey<Level> name = RemoteKey.far(3, d);
			assertTrue(RemoteKey.isFar(name));
			assertEquals(d, RemoteKey.dimension(name));
			assertNotEquals(name, RemoteKey.far(4, d), "more than one at a time");
		}
	}

	@Test
	void aCopyOfAnotherDimensionGoesByItsName() {
		ResourceKey<Level> nether = dimension("minecraft", "the_nether");
		assertFalse(RemoteKey.isFar(nether));
		assertSame(nether, RemoteKey.dimension(nether));
	}

	@Test
	void theNearestChunksAreInFrontOfTheExit() {
		long[] east = RemoteRegion.nearest(3600.5, 5000.5, 1.0, 0.0);
		assertEquals(RemoteRegion.pack(225, 312), east[0], "the chunk with the plate");
		for (long c : east) {
			assertTrue(RemoteRegion.unpackX(c) >= 225 && RemoteRegion.unpackX(c) <= 228, "x " + RemoteRegion.unpackX(c));
			assertTrue(Math.abs(RemoteRegion.unpackZ(c) - 312) <= 1, "z " + RemoteRegion.unpackZ(c));
		}
		long[] floor = RemoteRegion.nearest(-8.0, -8.0, 0.0, 0.0);
		assertEquals(RemoteRegion.pack(-1, -1), floor[0]);
		assertEquals(5, floor.length, "out of a floor plate one looks all around");
	}
}
