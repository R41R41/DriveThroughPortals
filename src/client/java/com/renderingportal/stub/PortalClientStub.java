package com.renderingportal.stub;

import com.renderingportal.RenderingPortalMod;
import net.fabricmc.api.ClientModInitializer;

/**
 * Client entrypoint used on Minecraft versions where the portal renderer is not ported yet (26.1+).
 * Blocks, items, warping and transforms live in the common source set and still work;
 * only the see-through rendering is missing.
 */
public final class PortalClientStub implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		com.renderingportal.warp.WarpClient.init();
		RenderingPortalMod.LOGGER.warn("RenderingPortalMod: portal rendering is not available on this Minecraft version yet (stub client)");
	}
}
