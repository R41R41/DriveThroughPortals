package com.renderingportal;

import com.mojang.blaze3d.platform.InputConstants;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.client.PortalClientCommands;
import com.renderingportal.client.PortalClientManager;
import com.renderingportal.client.PortalDebugOverlay;
import com.renderingportal.client.PortalWorldRenderer;
import com.renderingportal.client.render.PortalBlockEntityRenderer;
import com.renderingportal.registry.ModBlockEntities;
import com.renderingportal.registry.ModBlocks;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.BlockRenderLayerMap;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.lwjgl.glfw.GLFW;

public final class RenderingPortalModClient implements ClientModInitializer {
	private static KeyMapping togglePortalDebugKey;
	private static boolean portalDebugEnabled = !Boolean.getBoolean("renderingportal.hidehud");
	private static int sweepCounter = 0;

	@Override
	public void onInitializeClient() {
		PortalBlockEntity.CLIENT_SYNC_LISTENER = PortalClientManager::update;

		KeyMapping.Category category = KeyMapping.Category.register(RenderingPortalMod.id("category"));
		togglePortalDebugKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
				"key.renderingportalmod.toggle_portal_debug",
				InputConstants.Type.KEYSYM,
				GLFW.GLFW_KEY_F8,
				category));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (togglePortalDebugKey.consumeClick()) {
				portalDebugEnabled = !portalDebugEnabled;
			}
			sweepLoadedPortals(client);
		});

		HudElementRegistry.addLast(RenderingPortalMod.id("portal_debug"), (context, tickCounter) -> {
			if (portalDebugEnabled) {
				PortalDebugOverlay.render(context);
			}
		});

		BlockEntityRendererRegistry.register(ModBlockEntities.PORTAL_BLOCK_ENTITY, PortalBlockEntityRenderer::new);
		BlockRenderLayerMap.putBlock(ModBlocks.PORTAL_BLOCK, ChunkSectionLayer.TRANSLUCENT);
		BlockRenderLayerMap.putBlock(ModBlocks.PORTAL_SURFACE_BLOCK, ChunkSectionLayer.TRANSLUCENT);
		PortalWorldRenderer.register();
		PortalClientCommands.register();
		com.renderingportal.warp.WarpClient.init();

		RenderingPortalMod.LOGGER.info("RenderingPortalMod client initialized");
	}

	/**
	 * 0.5 秒に 1 回、プレイヤー周辺の loaded chunk を walk して
	 * すべての {@link PortalBlockEntity} を {@link PortalClientManager} に sync する。
	 *
	 * <p>{@link PortalBlockEntity#CLIENT_SYNC_LISTENER} が NBT 受信時に発火するので
	 * 通常はこの sweep が無くても sync は成立するが、初回 chunk load 時のレース等を
	 * 拾うためのフェイルセーフ。
	 */
	private static void sweepLoadedPortals(Minecraft client) {
		sweepCounter++;
		if (sweepCounter % 10 != 0) {
			return;
		}
		if (client.level == null || client.player == null) {
			return;
		}

		ClientChunkCache mgr = client.level.getChunkSource();
		ChunkPos playerChunk = client.player.chunkPosition();
		int radius = 8;
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				LevelChunk chunk = mgr.getChunk(playerChunk.x + dx, playerChunk.z + dz, false);
				if (chunk == null) {
					continue;
				}
				for (BlockEntity be : chunk.getBlockEntities().values()) {
					if (be instanceof PortalBlockEntity portal && portal.isDataReceived()) {
						PortalClientManager.update(portal);
					}
				}
			}
		}
	}
}
