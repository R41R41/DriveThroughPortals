package com.renderingportal.client.world;

/** True while the remote view is filling its second level (client thread only). */
public final class RemoteGuard {
	private static int depth;

	private RemoteGuard() {
	}

	public static boolean active() {
		return depth > 0;
	}

	static void enter() {
		depth++;
	}

	static void exit() {
		depth--;
	}
}
