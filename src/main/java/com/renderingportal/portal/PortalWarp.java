package com.renderingportal.portal;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.api.PortalCrossing;
import com.renderingportal.api.PortalCrossEvent;
import com.renderingportal.api.PortalEvents;
import com.renderingportal.api.PortalInfo;
import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalLink;
import com.renderingportal.api.PortalTransformation;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Shared logic of carrying an entity through a portal: cooldowns, the plan for where it ends up, and the
 * entry point used by {@link com.renderingportal.api.PortalApi#tryCross}.
 */
public final class PortalWarp {
	/** Ticks during which an entity cannot go through the portal it just came out of. */
	public static final int COOLDOWN_TICKS = 5;
	/** Segments longer than this are teleports, not movement, and are ignored. */
	public static final double MAX_SEGMENT = 64.0;

	/** Set by the client code; moves entities that the local player controls. */
	public interface ClientHook {
		boolean tryCross(Entity entity, Vec3 from, Vec3 to);
	}

	public static volatile ClientHook clientHook;

	private record Cooldown(UUID portalId, long until) {
	}

	private static final Map<UUID, Cooldown> SERVER_COOLDOWNS = new ConcurrentHashMap<>();
	private static final Map<UUID, Cooldown> CLIENT_COOLDOWNS = new ConcurrentHashMap<>();
	/** The portal each entity came out of last, until it has left it for good. */
	private static final Map<UUID, UUID> SERVER_ARRIVALS = new ConcurrentHashMap<>();
	private static final Map<UUID, UUID> CLIENT_ARRIVALS = new ConcurrentHashMap<>();

	/** Client and server keep separate cooldowns: in single player both run in one JVM and must not see each other's. */
	private static Map<UUID, Cooldown> cooldowns(Entity entity) {
		return entity.level().isClientSide() ? CLIENT_COOLDOWNS : SERVER_COOLDOWNS;
	}

	private PortalWarp() {
	}

	/** Where an entity goes and how it looks after one crossing. */
	public record Plan(
			PortalCrossing crossing,
			PortalInfo entrance,
			PortalLink exit,
			PortalTransformation transformation,
			Vec3 newPosition,
			Vec3 velocityBefore,
			Vec3 velocityAfter,
			PortalTransformation.Look look
	) {
	}

	/**
	 * Turns the movement and finds the place at the exit where the body fits (see {@link PortalPlacement}).
	 *
	 * @param refTo    where the entity's bounding box center is after the movement
	 * @param touched  see {@link PortalCrossings.Step}
	 * @return the plan, or empty when the crossing has no exit
	 */
	public static Optional<Plan> plan(Entity root, PortalCrossing crossing, Vec3 refTo, Vec3 velocityBefore, boolean touched) {
		Optional<PortalLink> exit = crossing.portal().link();
		if (exit.isEmpty()) {
			return Optional.empty();
		}
		PortalTransformation t = PortalTransformation.between(crossing.portal(), exit.get());
		net.minecraft.world.phys.AABB box = root.getBoundingBox();
		Vec3 offset = box.getCenter().subtract(root.position());
		Vec3 center = PortalPlacement.center(crossing.portal(), exit.get(), t, refTo, new Vec3(box.getXsize(), box.getYsize(), box.getZsize()), touched);
		Vec3 newPos = center.subtract(offset);
		Vec3 velocityAfter = PortalPlacement.velocity(exit.get(), center, t.vector(velocityBefore));
		PortalTransformation.Look look = t.look(root.getYRot(), root.getXRot());
		return Optional.of(new Plan(crossing, crossing.portal(), exit.get(), t, newPos, velocityBefore, velocityAfter, look));
	}

	public static boolean isCoolingDown(Entity entity, UUID portalId, long now) {
		Cooldown c = cooldowns(entity).get(entity.getUUID());
		return c != null && c.portalId().equals(portalId) && now < c.until();
	}

	/** Starts the cooldown of {@code exitPortalId} for this entity. {@code now} is the level's game time. */
	public static void startCooldown(Entity entity, UUID exitPortalId, long now) {
		Map<UUID, Cooldown> map = cooldowns(entity);
		if (map.size() > 512) {
			map.values().removeIf(c -> c.until() < now);
		}
		map.put(entity.getUUID(), new Cooldown(exitPortalId, now + COOLDOWN_TICKS));
	}

	private static Map<UUID, UUID> arrivals(Entity entity) {
		return entity.level().isClientSide() ? CLIENT_ARRIVALS : SERVER_ARRIVALS;
	}

	/** Remembers the plate on the ground an entity came out of. */
	public static void arrived(Entity entity, PortalPlane exit) {
		Map<UUID, UUID> map = arrivals(entity);
		if (!PortalTouch.facesUp(exit)) {
			map.remove(entity.getUUID());
			return;
		}
		if (map.size() > 512) {
			map.clear();
		}
		map.put(entity.getUUID(), exit.id());
	}

	/** Every step: forgets the plate the entity came out of once it has left it. */
	static void noteLeft(Entity body, Vec3 center) {
		Map<UUID, UUID> map = arrivals(body);
		UUID id = map.isEmpty() ? null : map.get(body.getUUID());
		PortalBlockEntity exit = id == null ? null : PortalRegistry.find(body.level(), id);
		if (exit != null && !PortalTouch.over(exit.toPortalData(), center)) {
			map.remove(body.getUUID());
		}
	}

	/**
	 * What comes out of a plate on the ground falls back onto it. It lands there instead of going back at once; the portal takes it again
	 * after it has left the plate. (A floor plate with nothing below it stays as it is: falling back in is the only way.)
	 */
	static boolean landsOnExit(Entity body, PortalInfo portal, Vec3 center, Vec3 size) {
		return portal.id().equals(arrivals(body).get(body.getUUID())) && PortalCrossings.isBacked(body.level(), body, portal, center, size);
	}

	public static boolean tryCross(Entity entity, Vec3 from, Vec3 to) {
		if (entity.level().isClientSide()) {
			ClientHook hook = clientHook;
			return hook != null && hook.tryCross(entity, from, to);
		}
		if (!(entity.level() instanceof ServerLevel level) || entity.getRootVehicle() != entity) {
			return false;
		}
		if (PortalServerWarp.isClientDriven(entity)) {
			return false;
		}
		return PortalServerWarp.tryCrossServerDriven(level, entity, from, to);
	}

	/** Fires the "before" event; false when a handler cancelled. */
	public static boolean fireBefore(Entity entity, Plan plan, boolean clientSide) {
		PortalCrossEvent event = new PortalCrossEvent(entity, plan.entrance(), plan.exit(), plan.transformation(),
				plan.crossing().point(), plan.velocityBefore(), plan.velocityAfter(), clientSide);
		return PortalEvents.BEFORE_CROSS.invoker().beforeCross(event);
	}

	public static void fireAfter(Entity entity, Plan plan, boolean clientSide) {
		PortalCrossEvent event = new PortalCrossEvent(entity, plan.entrance(), plan.exit(), plan.transformation(),
				plan.crossing().point(), plan.velocityBefore(), plan.velocityAfter(), clientSide);
		PortalEvents.AFTER_CROSS.invoker().afterCross(event);
	}

	/** Log line used to compare speeds before and after a crossing in tests. */
	public static void logCrossing(String side, Entity entity, Plan plan, Vec3 oldPos, Vec3 newPos) {
		RenderingPortalMod.LOGGER.info(
				"[portal-warp] side={} entity={} portal={} -> {} dim={} speedBefore={} speedAfter={} vBefore=({}, {}, {}) vAfter=({}, {}, {}) from=({}, {}, {}) to=({}, {}, {})",
				side, net.minecraft.world.entity.EntityType.getKey(entity.getType()).getPath(),
				plan.entrance().id().toString().substring(0, 8), plan.exit().id().toString().substring(0, 8),
				plan.exit().dimension().identifier(),
				fmt(plan.velocityBefore().length()), fmt(plan.velocityAfter().length()),
				fmt(plan.velocityBefore().x), fmt(plan.velocityBefore().y), fmt(plan.velocityBefore().z),
				fmt(plan.velocityAfter().x), fmt(plan.velocityAfter().y), fmt(plan.velocityAfter().z),
				fmt(oldPos.x), fmt(oldPos.y), fmt(oldPos.z), fmt(newPos.x), fmt(newPos.y), fmt(newPos.z));
	}

	private static String fmt(double v) {
		return String.format(java.util.Locale.ROOT, "%.4f", v);
	}
}
