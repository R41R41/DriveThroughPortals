package com.renderingportal.warp;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalCrossing;
import com.renderingportal.portal.PortalCrossings;
import com.renderingportal.portal.PortalTrace;
import com.renderingportal.portal.PortalWarp;
import com.renderingportal.portal.WarpRequestPayload;
import java.util.Optional;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Client side of portal crossing. The client decides the movement of the local player and of the vehicle the
 * player steers, so it checks the crossing itself: every tick it looks at the segment from where the
 * entity was at the end of the previous tick to where it is now, moves the entity through the portal on the
 * spot (no jerk), and reports it to the server, which checks it and does the same move.
 */
public final class WarpClient {
	/** After a move to another dimension the client waits this long before it reports the same portal again. */
	private static final int CROSS_DIMENSION_COOLDOWN = 40;

	private record Last(int entityId, Level level, Vec3 center) {
	}

	private static Last last;
	/** The vehicle the player steers, while it glides to where the server teleported it. */
	private static int glidingId = -1;

	/** How long after a move to another dimension the speed of the vehicle is watched. */
	private static final long CARRY_NANOS = 6_000_000_000L;
	/** A rider who is off the vehicle later than this after the crossing got off it. */
	private static final long RESEAT_NANOS = 2_500_000_000L;
	/** A vehicle that is made again farther away than this was put somewhere else. */
	private static final double CARRY_DISTANCE = 8.0;

	/**
	 * What the steered vehicle goes on with in another dimension. The server makes it anew there (sometimes twice), and until the player
	 * sits in it again the client's vehicle is nobody's: a boat then sets its own speed to zero.
	 *
	 * @param vehicle the vehicle that has this speed already, null right after the crossing
	 */
	private record Carry(ResourceKey<Level> dimension, @Nullable Entity vehicle, Vec3 position, Vec3 velocity, long nano) {
	}

	@Nullable
	private static Carry carry;

	/** How far ahead (ticks) the way of a vehicle that the server moves is followed: the client shows it a few ticks late. */
	private static final double RIDDEN_AHEAD = 12.0;
	private static final long RIDDEN_NANOS = 1_000_000_000L;

	/** The vehicle the player rode without steering it (a minecart, the back seat of a boat) at the end of the last tick, and its step. */
	private record Ridden(Entity vehicle, Level level, Vec3 center, Vec3 step, long nano) {
	}

	@Nullable
	private static Ridden ridden;
	private static final boolean RACELINE = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("raceline");
	/** When the player last rode a vehicle into a portal to another dimension. */
	private static long rodeAt = Long.MIN_VALUE;

	private WarpClient() {
	}

	public static void init() {
		PortalWarp.clientHook = WarpClient::tryCrossHook;
		ClientTickEvents.END_CLIENT_TICK.register(WarpClient::tick);
		AutoTest.initFromProperty();
	}

	private static int debugCounter;

	private static void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		ClientLevel level = mc.level;
		if (player == null || level == null) {
			last = null;
			return;
		}
		Entity root = player.getRootVehicle();
		if (!isDriving(player, root)) {
			last = null;
			Vec3 at = root.getBoundingBox().getCenter();
			Ridden r = ridden;
			ridden = new Ridden(root, level, at, r != null && r.vehicle() == root ? at.subtract(r.center()) : Vec3.ZERO, System.nanoTime());
			return;
		}
		if (root != player) {
			ridden = null;
		}
		carryOn(player, root);
		PortalTrace.tick("client", root);
		if (Boolean.getBoolean("renderingportal.dev") && ++debugCounter % 40 == 0) {
			var all = com.renderingportal.portal.PortalRegistry.all(level);
			com.renderingportal.RenderingPortalMod.LOGGER.info("[portal-debug] client level has {} portals ({} usable), root={} pos={} v={}", all.size(),
					all.stream().filter(p -> PortalCrossings.isUsable(level, p)).count(), root.getType().getDescriptionId(), root.position(), root.getDeltaMovement());
		}
		Vec3 center = root.getBoundingBox().getCenter();
		Last l = last;
		if (glidingId == root.getId() && root.isInterpolating()) {
			l = null;
		} else {
			glidingId = -1;
		}
		if (l != null && l.entityId() == root.getId() && l.level() == level) {
			if (cross(root, l.center(), center)) {
				center = root.getBoundingBox().getCenter();
			}
		}
		last = new Last(root.getId(), level, center);
	}

	/**
	 * The server has just set the position of {@code entity} (a teleport, or a correction). The way there is not a movement: a portal in
	 * between was not gone through. The next step is counted from the new place.
	 */
	public static void afterServerPosition(Entity entity) {
		Last l = last;
		if (l == null || entity == null || entity.getId() != l.entityId() || entity.level() != l.level()) {
			return;
		}
		if (entity.isInterpolating()) {
			glidingId = entity.getId();
		}
		last = new Last(l.entityId(), l.level(), entity.getBoundingBox().getCenter());
	}

	private static Entity motionOf;
	private static Vec3 motionBefore;

	/** The server is about to set the speed of an entity. */
	public static void beforeServerMotion() {
		LocalPlayer player = Minecraft.getInstance().player;
		Entity root = player == null ? null : player.getRootVehicle();
		motionOf = carry != null && root != player && carry.vehicle() == root ? root : null;
		motionBefore = motionOf == null ? null : root.getDeltaMovement();
	}

	/**
	 * ... and has set it. The server does not move a vehicle that a player steers, its own speed for it is zero. Right after a crossing it
	 * sends that number (the vehicle is new to the client), and the vehicle would stop dead.
	 */
	public static void afterServerMotion() {
		Entity root = motionOf;
		motionOf = null;
		if (root != null && root.getDeltaMovement().length() < 0.5 * motionBefore.length()) {
			root.setDeltaMovement(motionBefore);
		}
	}

	/**
	 * The server is about to put the player into {@code dimension}. When the player steers, {@link #cross} knows about it already. A rider
	 * who does not steer is moved by the server alone: find the portal the vehicle was heading for.
	 */
	public static void beforeNewLevel(ResourceKey<Level> dimension) {
		Ridden r = ridden;
		ridden = null;
		LocalPlayer player = Minecraft.getInstance().player;
		if (r == null || player == null || r.level() != player.level() || dimension.equals(r.level().dimension())
				|| System.nanoTime() - r.nano() > RIDDEN_NANOS
				|| com.renderingportal.client.view.PortalViewContext.isCrossingTo(dimension)) {
			return;
		}
		Vec3 to = r.center().add(r.step().scale(RIDDEN_AHEAD));
		Vec3 from = r.center().subtract(r.step().scale(2.0));
		PortalCrossings.find(r.level(), from, to, false, portal -> portal.link().map(l -> !l.dimension().equals(dimension)).orElse(true))
				.flatMap(crossing -> PortalWarp.plan(r.vehicle(), crossing, r.center(), r.step()))
				.ifPresent(plan -> {
					leaveFor(plan, from, to);
					rodeAt = System.nanoTime();
				});
	}

	/**
	 * RaceLine keeps the vehicle the player steers moving while the chunks are still on their way. The server must take its positions
	 * from the first tick on, or it falls behind and puts the vehicle back.
	 */
	public static boolean drivesOnWithoutChunks() {
		return RACELINE && carry != null && rodeThroughPortal();
	}

	/** The player rode a vehicle through a portal into another dimension a moment ago. */
	public static boolean rodeThroughPortal() {
		return rodeAt != Long.MIN_VALUE && System.nanoTime() - rodeAt < CARRY_NANOS;
	}

	/** Tells the view that the player goes to another dimension: it bridges the time until the new world is there. */
	private static void leaveFor(PortalWarp.Plan plan, Vec3 from, Vec3 to) {
		com.renderingportal.client.view.PortalViewContext.markArrival(plan.exit().id(), plan.exit(), plan.transformation().vector(to.subtract(from)));
		double approach = from.subtract(plan.entrance().center()).dot(plan.entrance().normal());
		com.renderingportal.client.view.PortalViewContext.markPendingCrossing(plan.entrance(), plan.exit(), approach >= 0.0 ? 1 : -1, plan.exit().dimension(), plan.transformation());
		// the bridge needs the entrance also when the new world comes before the next frame
		for (com.renderingportal.portal.PortalData portal : com.renderingportal.client.PortalClientManager.getLoadedPortals()) {
			if (portal.id().equals(plan.entrance().id()) && portal.dimension().equals(plan.entrance().dimension())) {
				com.renderingportal.client.view.PortalViewContext.rememberPendingData(portal);
			}
		}
	}

	/** Gives a vehicle that was made anew in another dimension the speed it went into the portal with. */
	private static void carryOn(LocalPlayer player, Entity root) {
		Carry c = carry;
		if (c == null) {
			return;
		}
		if (System.nanoTime() - c.nano() > CARRY_NANOS) {
			carry = null;
			return;
		}
		if (root.level().dimension() != c.dimension()) {
			return; // not there yet
		}
		if (root == player) {
			// not in the vehicle yet, or taken off it once more while it is made anew
			if (c.vehicle() != null && System.nanoTime() - c.nano() < RESEAT_NANOS) {
				carry = new Carry(c.dimension(), null, c.position(), c.velocity(), c.nano());
			}
			return;
		}
		if (root != c.vehicle()) {
			if (root.position().distanceTo(c.position()) > CARRY_DISTANCE) {
				carry = null;
				return;
			}
			if (root.getDeltaMovement().length() < 0.5 * c.velocity().length()) {
				root.setDeltaMovement(c.velocity());
			}
		}
		carry = new Carry(c.dimension(), root, root.position(), root.getDeltaMovement(), c.nano());
	}

	/** True when the local client decides the movement of {@code root}. */
	private static boolean isDriving(LocalPlayer player, Entity root) {
		return root == player || root.getControllingPassenger() == player;
	}

	private static boolean tryCrossHook(Entity entity, Vec3 from, Vec3 to) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || entity != player.getRootVehicle() || !isDriving(player, entity)) {
			return false;
		}
		boolean crossed = cross(entity, from, to);
		if (crossed) {
			last = new Last(entity.getId(), entity.level(), entity.getBoundingBox().getCenter());
		}
		return crossed;
	}

	private static boolean cross(Entity root, Vec3 from, Vec3 to) {
		if (from.distanceTo(to) > PortalWarp.MAX_SEGMENT) {
			return false;
		}
		Level level = root.level();
		long now = level.getGameTime();
		Optional<PortalCrossing> crossing = PortalCrossings.find(level, from, to, false,
				portal -> PortalWarp.isCoolingDown(root, portal.id(), now));
		if (crossing.isEmpty()) {
			return false;
		}
		Vec3 velocity = root.getDeltaMovement();
		Optional<PortalWarp.Plan> planOpt = PortalWarp.plan(root, crossing.get(), to, velocity);
		if (planOpt.isEmpty()) {
			return false;
		}
		PortalWarp.Plan plan = planOpt.get();
		if (!PortalWarp.fireBefore(root, plan, true)) {
			return false;
		}
		Vec3 oldPos = root.position();
		boolean sameDimension = plan.exit().dimension().equals(level.dimension());
		if (!sameDimension) {
			leaveFor(plan, from, to);
			if (!(root instanceof LocalPlayer)) {
				rodeAt = System.nanoTime();
			}
			// The other dimension is not loaded here: the server moves the entity and sends us the new world.
			carry = root instanceof LocalPlayer ? null : new Carry(plan.exit().dimension(), null, plan.newPosition(), plan.velocityAfter(), System.nanoTime());
			PortalWarp.startCooldown(root, plan.exit().id(), now + CROSS_DIMENSION_COOLDOWN - PortalWarp.COOLDOWN_TICKS);
			PortalWarp.logCrossing("client", root, plan, oldPos, plan.newPosition());
			send(new WarpRequestPayload(plan.entrance().id(), from, to, velocity, Vec3.ZERO, Vec3.ZERO, false));
			return true;
		}

		com.renderingportal.client.view.PortalViewContext.markArrival(plan.exit().id(), plan.exit(), plan.transformation().vector(to.subtract(from)));
		applyLocal(root, plan);
		PortalWarp.startCooldown(root, plan.exit().id(), now);
		PortalTrace.begin("client", root);
		PortalWarp.logCrossing("client", root, plan, oldPos, root.position());
		send(new WarpRequestPayload(plan.entrance().id(), from, to, velocity, root.position(), root.getDeltaMovement(), true));
		PortalWarp.fireAfter(root, plan, true);
		return true;
	}

	/** Moves the entity and its riders to the exit, without any interpolation. */
	private static void applyLocal(Entity root, PortalWarp.Plan plan) {
		Vec3 p = plan.newPosition();
		if (root.isInterpolating()) {
			root.getInterpolation().cancel();
		}
		root.snapTo(p.x, p.y, p.z, plan.look().yaw(), plan.look().pitch());
		root.setDeltaMovement(plan.velocityAfter());
		for (Entity passenger : root.getPassengers()) {
			moveRider(root, passenger, plan);
		}
	}

	private static void moveRider(Entity vehicle, Entity rider, PortalWarp.Plan plan) {
		var look = plan.transformation().look(rider.getYRot(), rider.getXRot());
		rider.setYRot(look.yaw());
		rider.setXRot(look.pitch());
		rider.setYHeadRot(look.yaw());
		vehicle.positionRider(rider);
		rider.setOldPosAndRot();
		for (Entity next : rider.getPassengers()) {
			moveRider(rider, next, plan);
		}
	}

	private static void send(WarpRequestPayload payload) {
		if (ClientPlayNetworking.canSend(WarpRequestPayload.TYPE)) {
			ClientPlayNetworking.send(payload);
		} else {
			RenderingPortalMod.LOGGER.warn("[portal-warp] the server does not accept portal moves; the move stays local");
		}
	}
}
