package com.renderingportal.portal;

/** Starts the server side of portal crossing (tick check and the client request receiver). */
public final class PortalWarpManager {
	private PortalWarpManager() {
	}

	public static void register() {
		PortalServerWarp.register();
	}
}
