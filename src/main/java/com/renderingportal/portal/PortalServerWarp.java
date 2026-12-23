package com.renderingportal.portal;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalCrossing;
import com.renderingportal.api.PortalInfo;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.mixin.ServerGamePacketListenerAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Server side of portal crossing: moves entities the server controls, and checks and applies the moves
 * that clients report for the entities they control.
 */
public final class PortalServerWarp {
	/** How far from the claimed position the server's entity may be (blocks). */
	private static final double POSITION_TOLERANCE = 3.0;

	/**
	 * Where each server-driven entity was when this class last looked at it (end of the last tick, or right after a crossing).
	 * Vanilla's "old position" is only refreshed while the entity's chunk is ticking. A mod that moves entities itself (a boat on a
	 * track, just arrived in another dimension) moves them before that, and the old position would stay in front of the portal: after the
	 * cooldown the whole way since the arrival would count as one step through the portal, and the entity would be sent back.
	 */
	private static final Map<ServerLevel, Map<UUID, Seen>> LAST_SEEN = new WeakHashMap<>();

	private record Seen(Vec3 position, Vec3 velocity) {
		static Seen of(Entity entity) {
			return new Seen(entity.position(), entity.getDeltaMovement());
		}
	}

	/** How long (ticks) the chunks around the exit may take before the game's own rules count again, see {@link #stillRides}. */
	private static final int KEEP_VEHICLE_TICKS = 200;
	/** The server tick until which a player who went through a portal inside a dimension keeps the vehicle. */
	private static final Map<UUID, Integer> KEEP_VEHICLE = new HashMap<>();

	private PortalServerWarp() {
	}

	/** True when {@code entity} is what the player rides (or rides along) and has just taken them through a portal inside this dimension. */
	public static boolean stillRides(ServerPlayer player, Entity entity) {
		Integer until = KEEP_VEHICLE.get(player.getUUID());
		if (until == null) {
			return false;
		}
		if (player.level().getServer().getTickCount() > until) {
			KEEP_VEHICLE.remove(player.getUUID());
			return false;
		}
		return player.isPassenger() && entity.getRootVehicle() == player.getRootVehicle();
	}

	public static void register() {
		//? if >=26.1 {
		/*PayloadTypeRegistry.serverboundPlay().register(WarpRequestPayload.TYPE, WarpRequestPayload.CODEC);
		*///?} else {
		PayloadTypeRegistry.playC2S().register(WarpRequestPayload.TYPE, WarpRequestPayload.CODEC);
		//?}
		ServerPlayNetworking.registerGlobalReceiver(WarpRequestPayload.TYPE,
				(payload, context) -> handleRequest(context.player(), payload));
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_WORLD_TICK.register(PortalServerWarp::tickLevel);
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPED.register(server -> KEEP_VEHICLE.clear());
	}

	/**
	 * True when a client that has this mod decides the movement of {@code root}: the root is a player, or a
	 * vehicle steered by such a player. (A client without the mod cannot report crossings, so the server moves
	 * it.)
	 */
	public static boolean isClientDriven(Entity root) {
		ServerPlayer driver = null;
		if (root instanceof ServerPlayer player) {
			driver = player;
		} else if (root.getControllingPassenger() instanceof ServerPlayer player) {
			driver = player;
		}
		// WarpRequestPayload itself only goes to the server: canSend would say no for everybody
		return driver != null && ServerPlayNetworking.canSend(driver, com.renderingportal.remote.RemotePayloads.Open.TYPE);
	}

	/** Every tick: finds server-driven entities that went through a portal during the tick. */
	private static void tickLevel(ServerLevel level) {
		PortalTrace.tickLevel(level);
		PortalRemovals.process();
		if (PortalRegistry.isEmpty(level)) {
			LAST_SEEN.remove(level);
			return;
		}
		Map<UUID, Seen> seen = new HashMap<>();
		Map<UUID, Seen> before = LAST_SEEN.put(level, seen);
		List<Entity> moving = new ArrayList<>();
		for (Entity entity : level.getAllEntities()) {
			if (entity.isPassenger() || entity.isRemoved() || entity.isSpectator() || isClientDriven(entity)) {
				continue;
			}
			seen.put(entity.getUUID(), Seen.of(entity));
			if (entity.getX() != entity.xo || entity.getY() != entity.yo || entity.getZ() != entity.zo) {
				moving.add(entity);
			}
		}
		for (Entity entity : moving) {
			if (entity.isRemoved() || entity.level() != level) {
				continue;
			}
			Seen last = before == null ? null : before.get(entity.getUUID());
			Vec3 start = PortalCrossings.stepStart(entity.position(), new Vec3(entity.xo, entity.yo, entity.zo), last == null ? null : last.position());
			Vec3 delta = entity.position().subtract(start);
			Vec3 to = entity.getBoundingBox().getCenter();
			tryCrossServerDriven(level, entity, to.subtract(delta), to, last == null ? entity.getDeltaMovement() : last.velocity());
		}
	}

	static boolean tryCrossServerDriven(ServerLevel level, Entity root, Vec3 from, Vec3 to) {
		return tryCrossServerDriven(level, root, from, to, root.getDeltaMovement());
	}

	/** @param velocityBefore the speed before this movement (a wall right behind the plate stops what it touches) */
	private static boolean tryCrossServerDriven(ServerLevel level, Entity root, Vec3 from, Vec3 to, Vec3 velocityBefore) {
		if (from.distanceTo(to) > PortalWarp.MAX_SEGMENT) {
			return false;
		}
		long now = level.getGameTime();
		PortalCrossings.Step step = PortalCrossings.step(level, root, from, to, portal -> PortalWarp.isCoolingDown(root, portal.id(), now)).orElse(null);
		if (step == null) {
			return false;
		}
		Vec3 velocity = root.getDeltaMovement();
		if (step.touched()) {
			velocity = PortalTouch.velocity(step.crossing().portal(), velocity, velocityBefore);
		}
		return execute(level, root, step.crossing(), step.to(), velocity, step.touched(), null);
	}

	private static void handleRequest(ServerPlayer player, WarpRequestPayload payload) {
		Entity root = player.getRootVehicle();
		if (root != player && root.getControllingPassenger() != player) {
			return;
		}
		ServerLevel level = player.level();
		PortalBlockEntity be = PortalRegistry.find(level, payload.portalId());
		if (be == null) {
			RenderingPortalMod.LOGGER.warn("[portal-warp] side=server rejected: unknown portal {}", payload.portalId());
			return;
		}
		PortalData data = be.toPortalData();
		if (data.link().isEmpty()) {
			return;
		}
		double t = PortalMath.crossingT(data, payload.from(), payload.to(), 0.5);
		Vec3 center = root.getBoundingBox().getCenter();
		boolean positionOk = center.distanceTo(payload.to()) <= POSITION_TOLERANCE || center.distanceTo(payload.from()) <= POSITION_TOLERANCE;
		if (Double.isNaN(t) || !positionOk || payload.from().distanceTo(payload.to()) > PortalWarp.MAX_SEGMENT) {
			RenderingPortalMod.LOGGER.warn("[portal-warp] side=server rejected a move of {}: t={} serverCenter={} to={}",
					player.getName().getString(), t, center, payload.to());
			resync(player, root);
			return;
		}
		if (PortalWarp.isCoolingDown(root, payload.portalId(), level.getGameTime())) {
			return;
		}
		double speedLimit = 20.0;
		Vec3 velocity = payload.velocity().length() > speedLimit ? payload.velocity().normalize().scale(speedLimit) : payload.velocity();
		PortalCrossing crossing = new PortalCrossing(data.toInfo(), Double.isNaN(t) ? 0.0 : Math.max(0.0, Math.min(1.0, t)),
				payload.from().lerp(payload.to(), Math.max(0.0, Math.min(1.0, t))));
		ClientResult clientResult = payload.local() ? new ClientResult(payload.result(), payload.resultVelocity()) : null;
		if (!execute(level, root, crossing, payload.to(), velocity, PortalTouch.isTouch(data, payload.from(), payload.to()), clientResult)) {
			resync(player, root);
		}
	}

	private record ClientResult(Vec3 position, Vec3 velocity) {
	}

	/** Tells the client where the server thinks its entity is. */
	private static void resync(ServerPlayer player, Entity root) {
		if (root == player) {
			player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
		} else {
			player.connection.send(ClientboundMoveVehiclePacket.fromEntity(root));
		}
	}

	/**
	 * Moves {@code root} and everything riding it through the crossing.
	 *
	 * @param refTo  the entity's bounding box center after the movement (before the portal)
	 * @param report what the client did, when it moved the entity itself (compared in the log)
	 */
	private static boolean execute(ServerLevel level, Entity root, PortalCrossing crossing, Vec3 refTo, Vec3 velocityBefore, boolean touched, @Nullable ClientResult report) {
		PortalBlockEntity entrance = PortalRegistry.find(level, crossing.portal().id());
		if (entrance != null && PortalLinks.dropIfExitGone(level, entrance)) {
			RenderingPortalMod.LOGGER.info("[portal-warp] side=server the exit of portal {} is gone: link removed", entrance.getPortalId());
			return false;
		}
		Optional<PortalWarp.Plan> planOpt = PortalWarp.plan(root, crossing, refTo, velocityBefore, touched);
		if (planOpt.isEmpty()) {
			return false;
		}
		PortalWarp.Plan plan = planOpt.get();
		if (!PortalWarp.fireBefore(root, plan, false)) {
			return false;
		}
		Vec3 oldPos = root.position();
		double fallen = root.fallDistance;
		Entity moved = root;
		if (plan.exit().dimension().equals(level.dimension())) {
			moveSameLevel(level, root, plan, report != null);
		} else {
			moved = moveOtherLevel(level, root, plan);
			if (moved == null) {
				RenderingPortalMod.LOGGER.warn("[portal-warp] side=server move to {} failed", plan.exit().dimension().identifier());
				return false;
			}
		}
		moved.fallDistance = (float) PortalPlacement.fallDistance(fallen, plan.velocityBefore().y, plan.velocityAfter().y);
		PortalWarp.startCooldown(moved, plan.exit().id(), level.getGameTime());
		PortalWarp.arrived(moved, plan.exit());
		if (moved.level() instanceof ServerLevel arrived) {
			LAST_SEEN.computeIfAbsent(arrived, l -> new HashMap<>()).put(moved.getUUID(), Seen.of(moved));
		}
		PortalTrace.begin("server", moved);
		PortalWarp.logCrossing("server", moved, plan, oldPos, moved.position());
		if (report != null && report.position().lengthSqr() > 0.0) {
			double dp = report.position().distanceTo(moved.position());
			double dv = report.velocity().distanceTo(plan.velocityAfter());
			if (dp > 0.05 || dv > 0.01) {
				RenderingPortalMod.LOGGER.warn("[portal-warp] side=server result differs from the client: position {} blocks, velocity {}", dp, dv);
			}
			if (dp > 0.05 && moved.getFirstPassenger() instanceof ServerPlayer driver) {
				resync(driver, moved);
			} else if (dp > 0.05 && moved instanceof ServerPlayer player) {
				resync(player, moved);
			}
		}
		PortalWarp.fireAfter(moved, plan, false);
		return true;
	}

	/** @param clientMoved the client has moved the entity itself already: it is not told where it is, nor how fast */
	private static void moveSameLevel(ServerLevel level, Entity root, PortalWarp.Plan plan, boolean clientMoved) {
		Vec3 ownVelocity = root.getDeltaMovement();
		root.teleportSetPosition(new PositionMoveRotation(plan.newPosition(), plan.velocityAfter(), plan.look().yaw(), plan.look().pitch()), Set.<Relative>of());
		if (clientMoved && !(root instanceof ServerPlayer)) {
			// The server's own speed of a vehicle that a player steers is zero. Any other would be sent to that player as a change, and the zero after it.
			root.setDeltaMovement(ownVelocity);
		}
		for (Entity passenger : root.getPassengers()) {
			moveRider(root, passenger, plan);
		}
		ServerPlayer driver = root instanceof ServerPlayer p ? p : root.getControllingPassenger() instanceof ServerPlayer p2 ? p2 : null;
		if (root instanceof ServerPlayer player) {
			if (clientMoved) {
				player.connection.resetPosition();
			} else {
				player.connection.teleport(new PositionMoveRotation(plan.newPosition(), plan.velocityAfter(), plan.look().yaw(), plan.look().pitch()), Set.<Relative>of());
			}
		} else if (driver != null) {
			ServerGamePacketListenerAccessor acc = (ServerGamePacketListenerAccessor) driver.connection;
			Vec3 p = root.position();
			acc.renderingportal$setVehicleFirstGoodX(p.x);
			acc.renderingportal$setVehicleFirstGoodY(p.y);
			acc.renderingportal$setVehicleFirstGoodZ(p.z);
			acc.renderingportal$setVehicleLastGoodX(p.x);
			acc.renderingportal$setVehicleLastGoodY(p.y);
			acc.renderingportal$setVehicleLastGoodZ(p.z);
		}
		for (Entity e : root.getPassengersAndSelf().toList()) {
			if (e instanceof ServerPlayer sp) {
				if (sp != root && !(clientMoved && sp == driver) && ServerPlayNetworking.canSend(sp, com.renderingportal.remote.RemotePayloads.Carried.TYPE)) {
					ServerPlayNetworking.send(sp, new com.renderingportal.remote.RemotePayloads.Carried(root.getId(), plan.entrance().id(), plan.newPosition(),
							plan.look().yaw(), plan.look().pitch(), plan.velocityAfter()));
				}
				KEEP_VEHICLE.put(sp.getUUID(), level.getServer().getTickCount() + KEEP_VEHICLE_TICKS);
				com.renderingportal.remote.RemoteViewServer.movedInside(sp);
				level.getChunkSource().move(sp);
			}
		}
	}

	private static void moveRider(Entity vehicle, Entity rider, PortalWarp.Plan plan) {
		rotateRider(rider, plan);
		vehicle.positionRider(rider);
		rider.setOldPosAndRot();
		for (Entity next : rider.getPassengers()) {
			moveRider(rider, next, plan);
		}
	}

	private static void rotateRider(Entity rider, PortalWarp.Plan plan) {
		var look = plan.transformation().look(rider.getYRot(), rider.getXRot());
		rider.setYRot(look.yaw());
		rider.setXRot(look.pitch());
		rider.setYHeadRot(look.yaw());
	}

	@Nullable
	private static Entity moveOtherLevel(ServerLevel level, Entity root, PortalWarp.Plan plan) {
		ServerLevel dest = level.getServer().getLevel(plan.exit().dimension());
		if (dest == null) {
			return null;
		}
		dest.getChunk(BlockPos.containing(plan.newPosition()));
		TeleportTransition transition = new TeleportTransition(dest, plan.newPosition(), plan.velocityAfter(),
				plan.look().yaw(), plan.look().pitch(), Set.<Relative>of(), TeleportTransition.DO_NOTHING);
		return root.teleport(transition);
	}

	/** Unused helper kept for symmetry with the client: resolves a portal info back to its block entity. */
	static PortalBlockEntity entityFor(ServerLevel level, PortalInfo info) {
		return PortalRegistry.find(level, info.id());
	}
}
