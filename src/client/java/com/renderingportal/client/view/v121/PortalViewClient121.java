package com.renderingportal.client.view.v121;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.view.PortalViewSettings;
import com.renderingportal.client.view.ShaderPackState;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.network.chat.Component;

/** Client entry point of Minecraft 1.21.11: portal views and the {@code /portalview} command. */
public final class PortalViewClient121 implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		com.renderingportal.client.view.PortalClientBootstrap.init();
		com.renderingportal.warp.WarpClient.init();
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(PortalViews121::closeAll));
		// "/portalview" alone shows the state; the settings (on, off, distance, ...) are registered in PortalViewClientCommands
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
				ClientCommandManager.literal("portalview")
						.executes(ctx -> {
							ctx.getSource().sendFeedback(Component.literal(String.format(
									"portal view: %s, scale %.2f, distance %d, live panes %d, range %d, nesting %d | this frame: %d panes, %d live, views %.2f ms, draw %.2f ms | shader pack: %s | last error: %s",
									PortalViewSettings.enabled() ? "on" : "off", PortalViewSettings.scale(), PortalViewSettings.distance(),
									PortalViewSettings.panes(), PortalViewSettings.range(), PortalViewSettings.maxNesting(),
									PortalViews121.statPanes, PortalViews121.statLiveViews, PortalViews121.statViewNanos / 1.0e6,
									PortalViews121.statDrawNanos / 1.0e6, ShaderPackState.shaderPackActive(),
									PortalViews121.statLastError.isEmpty() ? "-" : PortalViews121.statLastError)));
							return 1;
						})));
		RenderingPortalMod.LOGGER.info("RenderingPortalMod: portal views (1.21.11 renderer) ready");
	}
}
