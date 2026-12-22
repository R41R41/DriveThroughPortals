package com.renderingportal.client;

import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.client.render.PortalRenderer;
import com.renderingportal.client.render.simple.PortalTextureManager;
import com.renderingportal.portal.PortalData;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import java.util.Iterator;

/**
 * World render イベント周りのとりまとめ。
 *
 * <p>Portal の本体描画は {@link PortalRenderer} に委譲。ここでは
 * <ul>
 *   <li>{@link PortalRenderer#register()} の呼び出し</li>
 *   <li>{@link PortalClientManager} のライフサイクル整理（チャンクアンロード時）</li>
 * </ul>
 * のみ担当する。
 */
public final class PortalWorldRenderer {
	private PortalWorldRenderer() {
	}

	public static void register() {
		PortalRenderer.register();
		WorldRenderEvents.END_MAIN.register(context -> cleanUpUnloaded());
	}

	private static void cleanUpUnloaded() {
		Minecraft client = Minecraft.getInstance();
		if (client.level == null) {
			PortalClientManager.clear();
			PortalRenderer.clearAllTargets();
			PortalTextureManager.clear();
			return;
		}

		Iterator<PortalData> it = PortalClientManager.getLoadedPortals().iterator();
		while (it.hasNext()) {
			PortalData portal = it.next();
			BlockPos pos = portal.originBlockPos();
			if (!(client.level.getBlockEntity(pos) instanceof PortalBlockEntity)) {
				PortalClientManager.remove(pos);
				PortalRenderer.removeTarget(portal.portalId());
				PortalTextureManager.remove(portal.portalId());
			}
		}
	}
}
