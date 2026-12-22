package com.renderingportal.client.view;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * What a pane shows while the world behind it is not available (not loaded yet, shader pack on, a view failed):
 * the colour of that dimension's sky and fog, so the pane never turns black or leaves a hole.
 */
public final class DimensionFallback {
	private DimensionFallback() {
	}

	/** RGB, 0..1. */
	public static float[] color(ResourceKey<Level> dimension) {
		if (dimension == null) {
			return new float[] {0.45f, 0.5f, 0.6f};
		}
		if (dimension.equals(Level.NETHER)) {
			return new float[] {0.22f, 0.06f, 0.05f};
		}
		if (dimension.equals(Level.END)) {
			return new float[] {0.09f, 0.06f, 0.13f};
		}
		if (dimension.equals(Level.OVERWORLD)) {
			return new float[] {0.47f, 0.65f, 1.0f};
		}
		return new float[] {0.45f, 0.5f, 0.6f};
	}
}
