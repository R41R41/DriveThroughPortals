package com.renderingportal.client.view;

/**
 * Tunables of the portal views. The defaults come from {@code -Drenderingportal.view.*} system properties and can be
 * changed at run time with {@code /portalview}. Lower values are cheaper:
 * <ul>
 * <li>{@code scale}: resolution of a view relative to the window (0.25 .. 1.0)</li>
 * <li>{@code distance}: view distance (chunks) used for the world behind a portal</li>
 * <li>{@code panes}: how many panes get a live view at once; further panes are filled with a flat sky colour</li>
 * <li>{@code range}: panes further than this many blocks are not drawn</li>
 * </ul>
 */
public final class PortalViewSettings {
	private static volatile boolean enabled = !Boolean.getBoolean("renderingportal.view.off");
	private static volatile float scale = floatProp("renderingportal.view.scale", 0.75f, 0.25f, 1.0f);
	private static volatile int distance = intProp("renderingportal.view.distance", 6, 2, 32);
	private static volatile int panes = intProp("renderingportal.view.panes", 2, 0, 8);
	private static volatile int range = intProp("renderingportal.view.range", 96, 8, 512);
	private static volatile int maxNesting = intProp("renderingportal.view.nesting", 1, 0, 1);
	/** Render distance (chunks) that {@code Options.getEffectiveRenderDistance} reports while a view is drawn; 0 = no override. */
	private static volatile int renderDistanceOverride;

	/** The distance (chunks) at which the terrain ends in the fog that is being set up, 0 = the game's own. Used by 1.21.11 only. */
	private static int terrainFog;

	private PortalViewSettings() {
	}

	/** Where the terrain begins to fade into the fog, in blocks (the game's own formula). */
	public static float terrainFogStart(int chunks) {
		float end = chunks * 16.0f;
		return end - Math.max(4.0f, Math.min(64.0f, end / 10.0f));
	}

	public static int terrainFog() {
		return terrainFog;
	}

	public static void setTerrainFog(int chunks) {
		terrainFog = chunks;
	}

	private static int intProp(String key, int def, int min, int max) {
		return Math.max(min, Math.min(max, Integer.getInteger(key, def)));
	}

	private static float floatProp(String key, float def, float min, float max) {
		String v = System.getProperty(key);
		float f = def;
		if (v != null) {
			try {
				f = Float.parseFloat(v);
			} catch (NumberFormatException ignored) {
				// keep the default
			}
		}
		return Math.max(min, Math.min(max, f));
	}

	public static boolean enabled() {
		return enabled;
	}

	public static void setEnabled(boolean value) {
		enabled = value;
	}

	public static float scale() {
		return scale;
	}

	public static void setScale(float value) {
		scale = Math.max(0.25f, Math.min(1.0f, value));
	}

	public static int distance() {
		return distance;
	}

	public static void setDistance(int value) {
		distance = Math.max(2, Math.min(32, value));
	}

	public static int panes() {
		return panes;
	}

	public static void setPanes(int value) {
		panes = Math.max(0, Math.min(8, value));
	}

	public static int range() {
		return range;
	}

	public static void setRange(int value) {
		range = Math.max(8, Math.min(512, value));
	}

	/** Deepest portal-in-portal level that is drawn with a live view (0 = none, 1 = one level). */
	public static int maxNesting() {
		return maxNesting;
	}

	public static void setMaxNesting(int value) {
		maxNesting = Math.max(0, Math.min(1, value));
	}

	public static int renderDistanceOverride() {
		return renderDistanceOverride;
	}

	public static void setRenderDistanceOverride(int value) {
		renderDistanceOverride = value;
	}
}
