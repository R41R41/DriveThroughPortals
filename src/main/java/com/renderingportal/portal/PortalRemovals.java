package com.renderingportal.portal;

import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalBlockEntity;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Cleans up after a portal whose anchor block is gone, however that happened: a player broke it, an explosion, {@code /fill},
 * {@code /setblock}, another mod. (The block's own hooks are not called for all of these.) A block entity is also taken away when its
 * chunk unloads, so it is only noted here, and looked at when the next tick is over: the portal is gone if its chunk is loaded and
 * the block is not there.
 */
public final class PortalRemovals {
	private static final Queue<PortalBlockEntity> PENDING = new ConcurrentLinkedQueue<>();

	private PortalRemovals() {
	}

	public static void register() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> PENDING.clear());
	}

	/** A block entity was taken away on the server. */
	public static void note(PortalBlockEntity portal) {
		PENDING.add(portal);
	}

	static void process() {
		PortalBlockEntity portal;
		while ((portal = PENDING.poll()) != null) {
			if (!(portal.getLevel() instanceof ServerLevel level)) {
				continue;
			}
			BlockPos pos = portal.getBlockPos();
			if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
				continue;
			}
			if (level.getBlockEntity(pos) instanceof PortalBlockEntity now && now.getPortalId().equals(portal.getPortalId())) {
				continue;
			}
			PortalLinks.unlink(portal);
			PortalBlock.removeSurfaceBlocks(level, portal);
		}
	}
}
