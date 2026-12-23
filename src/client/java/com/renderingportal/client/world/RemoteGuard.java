package com.renderingportal.client.world;

/** True while the remote view is filling its second level (client thread only). */
public final class RemoteGuard {
	private static int depth;

	private RemoteGuard() {
	}

	public static boolean active() {
		return depth > 0;
	}

	/**
	 * Runs {@code action} with the guard off: a change of the copy is passed on to the renderers of the portal views, which draw the copy.
	 * With the guard on they would skip it too, and a changed block behind the portal would never be drawn.
	 */
	public static void passToViews(Runnable action) {
		int before = depth;
		depth = 0;
		try {
			action.run();
		} finally {
			depth = before;
		}
	}

	static void enter() {
		depth++;
	}

	static void exit() {
		depth--;
	}
}
