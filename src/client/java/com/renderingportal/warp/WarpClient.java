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
			return;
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
		if (root == player || root.level().dimension() != c.dimension()) {
			return; // not there yet, or not in the vehicle yet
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
		com.renderingportal.client.view.PortalViewContext.markArrival(plan.exit().id(), plan.exit(), plan.transformation().vector(to.subtract(from)));
		if (!sameDimension) {
			double approach = from.subtract(plan.entrance().center()).dot(plan.entrance().normal());
			com.renderingportal.client.view.PortalViewContext.markPendingCrossing(plan.entrance(), plan.exit(), approach >= 0.0 ? 1 : -1, plan.exit().dimension(), plan.transformation());
			// The other dimension is not loaded here: the server moves the entity and sends us the new world.
			carry = root instanceof LocalPlayer ? null : new Carry(plan.exit().dimension(), null, plan.newPosition(), plan.velocityAfter(), System.nanoTime());
			PortalWarp.startCooldown(root, plan.exit().id(), now + CROSS_DIMENSION_COOLDOWN - PortalWarp.COOLDOWN_TICKS);
			PortalWarp.logCrossing("client", root, plan, oldPos, plan.newPosition());
			send(new WarpRequestPayload(plan.entrance().id(), from, to, velocity, Vec3.ZERO, Vec3.ZERO, false));
			return true;
		}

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
