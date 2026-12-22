package com.renderingportal.api;

import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.portal.PortalCrossings;
import com.renderingportal.portal.PortalLinks;
import com.renderingportal.portal.PortalRegistry;
import com.renderingportal.portal.PortalWarp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Entry point for other mods.
 *
 * <p>All methods can be called on the server or on the client; they only know about portals that are loaded
 * in the given level. Positions are in the level's world coordinates.
 *
 * <p>To react to entities going through portals use {@link PortalEvents}. Entities are carried through
 * automatically: the side that decides an entity's movement (the client for a player and the vehicle that
 * player steers, the server for everything else) checks, every tick, the segment from the position at the
 * end of the previous tick to the position at the end of this tick. This also catches mods that set an
 * entity's position themselves instead of using the vanilla move code. Use
 * {@link #tryCross(Entity, Vec3, Vec3)} only if you move an entity during the tick and want it carried
 * through immediately.
 */
public final class PortalApi {
	private PortalApi() {
	}

	/** Snapshots of all portals currently loaded in the level. */
	public static List<PortalInfo> getPortals(Level level) {
		return PortalRegistry.all(level).stream()
				.filter(portal -> com.renderingportal.portal.PortalCrossings.isUsable(level, portal))
				.map(portal -> portal.toPortalData().toInfo())
				.toList();
	}

	/** Finds one loaded portal by id. */
	public static Optional<PortalInfo> getPortal(Level level, UUID id) {
		PortalBlockEntity portal = PortalRegistry.find(level, id);
		return portal == null ? Optional.empty() : Optional.of(portal.toPortalData().toInfo());
	}

	/**
	 * Asks whether the segment {@code p0 -> p1} goes through a <em>linked</em> portal plate. If it goes
	 * through several, the one hit first is returned. Works from both sides of the plate.
	 */
	public static Optional<PortalCrossing> findCrossing(Level level, Vec3 p0, Vec3 p1) {
		return findCrossing(level, p0, p1, false);
	}

	/**
	 * Same as {@link #findCrossing(Level, Vec3, Vec3)}; with {@code includeUnlinked} portals without an
	 * exit are reported too.
	 */
	public static Optional<PortalCrossing> findCrossing(Level level, Vec3 p0, Vec3 p1, boolean includeUnlinked) {
		return PortalCrossings.find(level, p0, p1, includeUnlinked, portal -> false);
	}

	/**
	 * The transformation from a portal to the exit it is linked to (carries points, velocities and view
	 * directions), or empty when the portal is unlinked.
	 */
	public static Optional<PortalTransformation> getTransformation(PortalInfo portal) {
		return portal.link().map(exit -> PortalTransformation.between(portal, exit));
	}

	/** The transformation between any two plates. */
	public static PortalTransformation getTransformation(PortalPlane from, PortalPlane to) {
		return PortalTransformation.between(from, to);
	}

	/**
	 * Carries {@code entity} (with its riders) through the portal that the segment {@code from -> to}
	 * crosses, if there is one. {@code from} and {@code to} are the centers of the entity's bounding box
	 * before and after your own move. Call it on the side that decides the entity's movement; on the other
	 * side it does nothing. Fires {@link PortalEvents}.
	 *
	 * @return true when the entity was moved
	 */
	public static boolean tryCross(Entity entity, Vec3 from, Vec3 to) {
		return PortalWarp.tryCross(entity, from, to);
	}

	/**
	 * Places a complete portal plate from code (anchor block, block entity and the surface blocks that fill
	 * the plate). Server side only. The plate faces {@code facing}; for {@code UP} / {@code DOWN} (floor /
	 * ceiling) {@code upDir} is the horizontal direction that is "up" in the plate, for walls it is ignored.
	 * The plate covers {@code width} x {@code height} blocks; its plane passes through the center of the
	 * anchor block (see {@code docs/portal-api.md}).
	 *
	 * @return the new portal, or empty when the block could not be placed
	 */
	public static Optional<PortalInfo> place(ServerLevel level, BlockPos anchor, Direction facing, Direction upDir, int width, int height) {
		PortalBlockEntity portal = PortalBlock.place(level, anchor, facing, upDir, width, height);
		return portal == null ? Optional.empty() : Optional.of(portal.toPortalData().toInfo());
	}

	/**
	 * Links two portals to each other (both directions). They can be in different dimensions. An earlier link
	 * of either portal is replaced. Server side only.
	 *
	 * @return false when one of the portals is not loaded
	 */
	public static boolean link(MinecraftServer server, PortalInfo a, PortalInfo b) {
		ServerLevel levelA = server.getLevel(a.dimension());
		ServerLevel levelB = server.getLevel(b.dimension());
		if (levelA == null || levelB == null) {
			return false;
		}
		PortalBlockEntity pa = PortalRegistry.find(levelA, a.id());
		PortalBlockEntity pb = PortalRegistry.find(levelB, b.id());
		if (pa == null || pb == null) {
			return false;
		}
		PortalLinks.link(pa, pb);
		return true;
	}
}
