package com.renderingportal.client.view;

import com.renderingportal.RenderingPortalMod;

/** Development aid: with {@code -Drenderingportal.dev=true} logs the frame rate and view timings every few seconds. */
public final class PortalPerfLog {
	private static final boolean ON = Boolean.getBoolean("renderingportal.dev");
	private static final long WINDOW_NANOS = 3_000_000_000L;
	private static long windowStart;
	private static int frames;

	private PortalPerfLog() {
	}

	/** Call once per rendered frame. */
	public static void frame(int panes, int live, long viewNanos, long drawNanos) {
		if (!ON) {
			return;
		}
		long now = System.nanoTime();
		if (windowStart == 0L) {
			windowStart = now;
		}
		frames++;
		if (now - windowStart >= WINDOW_NANOS) {
			double seconds = (now - windowStart) / 1.0e9;
			RenderingPortalMod.LOGGER.info("[portal-perf] fps={} panes={} live={} viewMs={} drawMs={}",
					String.format("%.1f", frames / seconds), panes, live, String.format("%.2f", viewNanos / 1.0e6), String.format("%.2f", drawNanos / 1.0e6));
			windowStart = now;
			frames = 0;
		}
	}
}
