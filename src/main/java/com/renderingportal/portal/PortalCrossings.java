package com.renderingportal.portal;

import com.renderingportal.api.PortalCrossing;
import com.renderingportal.api.PortalInfo;
import com.renderingportal.block.PortalBlockEntity;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.world.level.Level;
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
}
