package com.renderingportal.portal;

import com.renderingportal.api.PortalCrossing;
import com.renderingportal.api.PortalInfo;
import com.renderingportal.block.PortalBlockEntity;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Looks for portal plates that a movement segment goes through. */
public final class PortalCrossings {
	/** A plate is never further than this from its anchor block (largest size 16). */
	private static final double MAX_PLATE_REACH = 24.0;

	private PortalCrossings() {
	}

	/**
	 * Where the movement of this tick began: the entity's old position, or the place where it was last seen, whichever is nearer.
	 * The old position can be stale (see PortalServerWarp), the last seen place can be from before a teleport.
	 */
	public static Vec3 stepStart(Vec3 now, Vec3 old, @org.jetbrains.annotations.Nullable Vec3 lastSeen) {
		return lastSeen != null && lastSeen.distanceToSqr(now) < old.distanceToSqr(now) ? lastSeen : old;
	}

	/** On the client a block entity is only usable after the server data arrived. */
	public static boolean isUsable(Level level, PortalBlockEntity portal) {
		return !level.isClientSide() || portal.isDataReceived();
	}

	/**
	 * @param skip portals to ignore (for example the exit an entity just came out of)
	 * @return the crossing with the smallest {@code t}
	 */
	public static Optional<PortalCrossing> find(Level level, Vec3 p0, Vec3 p1, boolean includeUnlinked, Predicate<PortalInfo> skip) {
		if (PortalRegistry.isEmpty(level)) {
			return Optional.empty();
		}
		double length = p0.distanceTo(p1);
		if (length < 1.0e-9) {
			return Optional.empty();
		}
		PortalCrossing best = null;
		for (PortalBlockEntity portal : PortalRegistry.all(level)) {
			if (!isUsable(level, portal)) {
				continue;
			}
			if (Vec3.atCenterOf(portal.getBlockPos()).distanceTo(p0) > length + MAX_PLATE_REACH) {
				continue;
			}
			PortalData data = portal.toPortalData();
			if (!includeUnlinked && data.link().isEmpty()) {
				continue;
			}
			PortalInfo info = data.toInfo();
			if (skip.test(info)) {
				continue;
			}
			double t = PortalMath.crossingT(data, p0, p1, 0.0);
			if (!Double.isNaN(t) && (best == null || t < best.t())) {
				best = new PortalCrossing(info, t, p0.lerp(p1, t));
			}
		}
		return Optional.ofNullable(best);
	}

	/**
	 * A body's way through a plate.
	 *
	 * @param from,to where its center was before and after the plate
	 * @param touched the body could not get as far as the plate, see {@link PortalTouch}
	 */
	public record Step(PortalCrossing crossing, Vec3 from, Vec3 to, boolean touched) {
	}

	/**
	 * The linked plate that {@code body} went through with the step {@code from -> to} of its center. Also one that it only touched,
	 * when a wall or the ground right behind the plate does not let its center any further.
	 */
	public static Optional<Step> step(Level level, Entity body, Vec3 from, Vec3 to, Predicate<PortalInfo> skip) {
		if (PortalRegistry.isEmpty(level)) {
			return Optional.empty();
		}
		PortalWarp.noteLeft(body, to);
		AABB box = body.getBoundingBox();
		Vec3 size = new Vec3(box.getXsize(), box.getYsize(), box.getZsize());
		Optional<PortalCrossing> through = find(level, from, to, false,
				portal -> skip.test(portal) || PortalWarp.landsOnExit(body, portal, to, size));
		if (through.isPresent()) {
			return through.map(crossing -> new Step(crossing, from, to, false));
		}
		if (from.distanceToSqr(to) < 1.0e-18) {
			return Optional.empty();
		}
		for (PortalBlockEntity portal : PortalRegistry.all(level)) {
			if (!isUsable(level, portal) || Vec3.atCenterOf(portal.getBlockPos()).distanceTo(to) > MAX_PLATE_REACH) {
				continue;
			}
			PortalData data = portal.toPortalData();
			// not when it touched it before this step: somebody who has just arrived stays
			if (data.link().isEmpty() || !PortalTouch.touches(data, to, size) || PortalTouch.touches(data, from, size)) {
				continue;
			}
			PortalInfo info = data.toInfo();
			if (skip.test(info) || PortalWarp.landsOnExit(body, info, to, size) || !isBacked(level, body, info, to, size)) {
				continue;
			}
			Vec3 before = PortalTouch.before(info, to);
			Vec3 after = PortalTouch.after(info, to);
			return Optional.of(new Step(new PortalCrossing(info, 0.5, before.lerp(after, 0.5)), before, after, true));
		}
		return Optional.empty();
	}

	/** True when something solid right behind the plate stops a body of this size at {@code center}. */
	static boolean isBacked(Level level, Entity body, PortalInfo portal, Vec3 center, Vec3 size) {
		return !level.noBlockCollision(body, PortalTouch.behind(portal, center, size));
	}

	/** True when something flying went through a linked plate on its way to the block it is about to hit right behind it. */
	public static boolean passedPlate(Entity flying) {
		Level level = flying.level();
		if (PortalRegistry.isEmpty(level)) {
			return false;
		}
		Vec3 to = flying.getBoundingBox().getCenter();
		Vec3 from = to.add(flying.xo - flying.getX(), flying.yo - flying.getY(), flying.zo - flying.getZ());
		long now = level.getGameTime();
		return from.distanceTo(to) <= PortalWarp.MAX_SEGMENT
				&& find(level, from, to, false, portal -> PortalWarp.isCoolingDown(flying, portal.id(), now)).isPresent();
	}
}
