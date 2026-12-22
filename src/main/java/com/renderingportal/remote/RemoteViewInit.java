package com.renderingportal.remote;

import net.fabricmc.api.ModInitializer;

/**
 * Second {@code main} entrypoint (listed in fabric.mod.json): sets up the server side of the remote view
 * (view-only copies of other dimensions on clients). Works on a dedicated server and in single player.
 */
public final class RemoteViewInit implements ModInitializer {
	@Override
	public void onInitialize() {
		RemotePayloads.register();
		RemoteViewServer.register();
		RemoteDevCommands.register();
	}
}
