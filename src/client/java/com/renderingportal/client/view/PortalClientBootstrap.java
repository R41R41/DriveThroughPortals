package com.renderingportal.client.view;

import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.client.PortalClientManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

/** Client side set-up shared by both Minecraft versions: keeps {@link PortalClientManager} filled. */
public final class PortalClientBootstrap {
	private static int sweepCounter;

	private PortalClientBootstrap() {
	}

	public static void init() {
		PortalBlockEntity.CLIENT_SYNC_LISTENER = PortalClientManager::update;
		PortalViewClientCommands.register();
		ClientTickEvents.END_CLIENT_TICK.register(PortalClientBootstrap::sweepLoadedPortals);
	}

	/**
	 * Twice a second, walk the loaded chunks around the player and sync every portal block entity into the
	 * manager. The sync listener normally does this on its own; the sweep catches the race at the first chunk load.
	 * Portals that are gone are taken out.
	 */
	private static void sweepLoadedPortals(Minecraft client) {
		sweepCounter++;
		if (sweepCounter % 10 != 0 || client.level == null || client.player == null) {
			return;
		}
		ClientChunkCache chunks = client.level.getChunkSource();
		PortalClientManager.removeIf(portal -> portal.dimension().equals(client.level.dimension())
				&& chunks.hasChunk(portal.originBlockPos().getX() >> 4, portal.originBlockPos().getZ() >> 4)
				&& !(client.level.getBlockEntity(portal.originBlockPos()) instanceof PortalBlockEntity));
		int chunkX = client.player.blockPosition().getX() >> 4;
		int chunkZ = client.player.blockPosition().getZ() >> 4;
		int radius = 8;
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				LevelChunk chunk = chunks.getChunk(chunkX + dx, chunkZ + dz, false);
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
