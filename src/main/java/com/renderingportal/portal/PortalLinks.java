package com.renderingportal.portal;

import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalBlockEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Server-side helpers for linking portals, also across dimensions. */
public final class PortalLinks {
	private PortalLinks() {
	}

	/**
	 * Finds the portal a link points to. Loads its chunk if needed.
	 *
	 * @return the portal's block entity, or {@code null} when the exit is gone
	 */
	public static PortalBlockEntity resolve(MinecraftServer server, PortalBlockEntity.LinkTarget target) {
		ServerLevel level = server.getLevel(target.dimension());
		if (level == null) {
			return null;
		}
		level.getChunk(target.pos());
		BlockEntity be = level.getBlockEntity(target.pos());
		if (be instanceof PortalBlockEntity portal && portal.getPortalId().equals(target.id())) {
			return portal;
		}
		return null;
	}

	/** Links two portals to each other. They can be in different dimensions. */
	public static void link(PortalBlockEntity a, PortalBlockEntity b) {
		detachPartner(a);
		detachPartner(b);
		a.setLink(b.asLinkTarget());
		b.setLink(a.asLinkTarget());
		refreshState(a);
		refreshState(b);
	}

	/** Removes the link of {@code portal} and of its partner. */
	public static void unlink(PortalBlockEntity portal) {
		if (!(portal.getLevel() instanceof ServerLevel level)) {
			return;
		}
		PortalBlockEntity partner = portal.getLink().map(t -> resolve(level.getServer(), t)).orElse(null);
		portal.clearLinkedPortal();
		refreshState(portal);
		if (partner != null && partner.getLink().map(t -> t.id().equals(portal.getPortalId())).orElse(false)) {
			partner.clearLinkedPortal();
			refreshState(partner);
		}
	}

	/** Tells the partner that this portal's shape changed (after a resize), so its cached copy stays right. */
	public static void updatePartner(PortalBlockEntity portal) {
		if (!(portal.getLevel() instanceof ServerLevel level)) {
			return;
		}
		PortalBlockEntity partner = portal.getLink().map(t -> resolve(level.getServer(), t)).orElse(null);
		if (partner != null) {
			partner.setLink(portal.asLinkTarget());
			sync(partner);
		}
	}

	private static void refreshState(PortalBlockEntity portal) {
		if (portal.getLevel() instanceof ServerLevel level) {
			PortalBlock.setLinkedState(level, portal.getBlockPos(), portal.getLink().isPresent());
			portal.sync(level);
		}
	}

	private static void sync(PortalBlockEntity portal) {
		if (portal.getLevel() instanceof ServerLevel level) {
			portal.sync(level);
		}
	}

	/** Clears the partner's side of an old link so it does not keep pointing at a portal that moved on. */
	private static void detachPartner(PortalBlockEntity portal) {
		if (!(portal.getLevel() instanceof ServerLevel level) || portal.getLink().isEmpty()) {
			return;
		}
		PortalBlockEntity partner = resolve(level.getServer(), portal.getLink().get());
		if (partner != null && partner.getLink().map(t -> t.id().equals(portal.getPortalId())).orElse(false)) {
			partner.clearLinkedPortal();
			refreshState(partner);
		}
	}
}
