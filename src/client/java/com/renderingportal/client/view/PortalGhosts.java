package com.renderingportal.client.view;

import com.renderingportal.api.PortalTransformation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * The player's own vehicle and riders, drawn inside a portal view. While a crossing into another dimension is in
 * progress the vehicle is still in the old world (or already in the new one, whose copy has no such entity), so the
 * view of the destination would show an empty road where the boat should be: the vehicle is put into the view's entity
 * list at the pose it has behind the portal, and put back afterwards.
 */
public final class PortalGhosts {
	private static List<Entity> extras = List.of();
	/** The vehicle chain as it was drawn behind the portal in the last frame of the crossing, relative to the view's camera. */
	private record Held(Entity e, Vec3 offset, float yRot, float xRot) {
	}

	private static List<Held> held = List.of();
	/** The portal's rotation for the held ones: another mod's own orientation of the old vehicle is still that of the old world. */
	private static org.joml.Quaterniond heldRotation = new org.joml.Quaterniond();
	private static long heldAt;
	private static final long HELD_MAX_NANOS = 10_000_000_000L;

	private PortalGhosts() {
	}

	// ---- the last frames before the new world arrives ----

	private static boolean vehicleLost;
	private static Vec3 steadyEye;
	private static Vec3 steadyVelocity = Vec3.ZERO;
	private static long steadyAt;
	private static org.joml.Matrix4f steadyRotation;

	/**
	 * Once per frame of a crossing the server has not answered yet. The server removes the old vehicle a moment before it sends the new
	 * world: for a frame or more the player stands there without a vehicle and the camera jumps to the player's own direction. Such a
	 * frame must neither be shown nor remembered: the pose and the camera of the last good frame go on.
	 */
	public static void notePending(Minecraft mc, Vec3 eye, org.joml.Matrix4f rotation) {
		vehicleLost = mc.player != null && mc.player.getVehicle() == null && !held.isEmpty()
				&& !(held.get(0).e() instanceof net.minecraft.world.entity.player.Player);
		if (vehicleLost) {
			return;
		}
		long now = System.nanoTime();
		double dt = (now - steadyAt) / 1.0e9;
		steadyVelocity = steadyEye != null && dt > 1.0e-4 && dt < 0.1 ? eye.subtract(steadyEye).scale(1.0 / dt) : Vec3.ZERO;
		steadyEye = eye;
		steadyAt = now;
		steadyRotation = new org.joml.Matrix4f(rotation);
	}

	/** The player went in on a vehicle. */
	static boolean heldVehicle() {
		return !held.isEmpty() && !(held.get(0).e() instanceof net.minecraft.world.entity.player.Player);
	}

	/** No crossing is waiting for the server. */
	public static void notPending() {
		vehicleLost = false;
		steadyEye = null;
	}

	/** The old vehicle is gone and the new world is not there yet: the view has to cover the screen. */
	public static boolean vehicleLost() {
		return vehicleLost && steadyEye != null;
	}

	public static Vec3 eye(Vec3 real) {
		return vehicleLost() ? steadyEye.add(steadyVelocity.scale(Math.min(0.3, (System.nanoTime() - steadyAt) / 1.0e9))) : real;
	}

	public static org.joml.Matrix4f rotation(org.joml.Matrix4f real) {
		return vehicleLost() ? steadyRotation : real;
	}

	/** The player's own vehicle and riders are drawn even where the view has no finished chunk section. */
	public static boolean isExtraAt(net.minecraft.core.BlockPos pos) {
		for (Entity e : extras) {
			if (e.blockPosition().equals(pos)) {
				return true;
			}
		}
		return false;
	}

	/** Lends the entity the level the view shows (its light is read there; its own level has no chunk at these coordinates: black). */
	static void lendLevel(Minecraft mc, Entity e, List<Object[]> levels) {
		net.minecraft.world.level.Level shown = PortalViewContext.viewLevel() != null ? PortalViewContext.viewLevel() : mc.level;
		levels.add(new Object[]{e, e.level()});
		((com.renderingportal.mixin.client.EntityLevelInvoker) e).renderingportal$setLevel(shown);
	}

	static void returnLevels(List<Object[]> levels) {
		for (Object[] o : levels) {
			((com.renderingportal.mixin.client.EntityLevelInvoker) o[0]).renderingportal$setLevel((net.minecraft.world.level.Level) o[1]);
		}
	}

	/** Entities to add to the entity list of the world a portal view shows. */
	public static List<Entity> extras() {
		return extras;
	}

	record Saved(Entity e, double x, double y, double z, double xo, double yo, double zo, double xOld, double yOld, double zOld,
			float yRot, float xRot, float yRotO, float xRotO, float head, float headO, float body, float bodyO) {
	}

	static Saved save(Entity e) {
		LivingEntity l = e instanceof LivingEntity le ? le : null;
		return new Saved(e, e.getX(), e.getY(), e.getZ(), e.xo, e.yo, e.zo, e.xOld, e.yOld, e.zOld, e.getYRot(), e.getXRot(), e.yRotO, e.xRotO,
				l == null ? 0 : l.yHeadRot, l == null ? 0 : l.yHeadRotO, l == null ? 0 : l.yBodyRot, l == null ? 0 : l.yBodyRotO);
	}

	/**
	 * @param transformation maps the real world to the view's world; {@code null} when the view shows the same coordinates
	 * @return a call that puts everything back
	 */
	public static Runnable begin(Minecraft mc, PortalTransformation transformation, Vec3 mainCameraPos) {
		if (transformation != null || mc.player == null) {
			return beginOwn(mc, transformation, mainCameraPos);
		}
		java.util.Set<java.util.UUID> own = new java.util.HashSet<>();
		for (Held h : held) {
			own.add(h.e().getUUID());
		}
		Runnable others = BridgeOthers.begin(mc, own);
		Runnable self = beginOwn(mc, null, mainCameraPos);
		return () -> {
			self.run();
			others.run();
		};
	}

	private static Runnable beginOwn(Minecraft mc, PortalTransformation transformation, Vec3 mainCameraPos) {
		if (mc.player == null) {
			return () -> {
			};
		}
		if (transformation == null && !held.isEmpty() && System.nanoTime() - heldAt < HELD_MAX_NANOS) {
			return beginHeld(mc, mainCameraPos);
		}
		if (transformation != null && vehicleLost()) {
			return beginHeld(mc, transformation.point(mainCameraPos));
		}
		Entity root = mc.player.getRootVehicle();
		List<Entity> all = new ArrayList<>();
		collect(root, all);
		List<Saved> saved = new ArrayList<>();
		for (Entity e : all) {
			saved.add(save(e));
		}
		org.joml.Quaterniond turn = transformation == null ? null : transformation.rotation();
		if (transformation != null) {
			// where the vehicle is drawn in this frame, not where its tick ends: the camera is between the ticks too
			float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			Vec3 p = transformation.point(new Vec3(net.minecraft.util.Mth.lerp(partial, root.xOld, root.getX()),
					net.minecraft.util.Mth.lerp(partial, root.yOld, root.getY()), net.minecraft.util.Mth.lerp(partial, root.zOld, root.getZ())));
			for (Entity e : all) {
				com.renderingportal.api.PortalEntityPose.pose(e, turn);
			}
			PortalTransformation.Look look = transformation.look(root.getYRot(), root.getXRot());
			root.setPos(p.x, p.y, p.z);
			root.setYRot(look.yaw());
			root.setXRot(look.pitch());
			pose(root);
			moveRiders(root, transformation);
		}
		extras = all;
		List<Object[]> levels = new ArrayList<>();
		if (transformation != null) {
			for (Entity e : all) {
				lendLevel(mc, e, levels);
			}
			Vec3 cam = transformation.point(mainCameraPos);
			List<Held> now = new ArrayList<>();
			for (Entity e : all) {
				if (PortalViewContext.DEBUG_PANES) {
					com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] record held {} cam={} pos={}", e.getType().builtInRegistryHolder().key().identifier(), cam, e.position());
				}
				now.add(new Held(e, e.position().subtract(cam), e.getYRot(), e.getXRot()));
			}
			held = now;
			heldRotation = turn;
			heldAt = System.nanoTime();
		}
		return () -> {
			extras = List.of();
			com.renderingportal.api.PortalEntityPose.clear();
			restore(saved);
			returnLevels(levels);
		};
	}

	/** The new world has no vehicle for the player yet: the old one is drawn where it was relative to the camera. */
	private static Runnable beginHeld(Minecraft mc, Vec3 cam) {
		List<Object[]> levels = new ArrayList<>();
		List<Saved> saved = new ArrayList<>();
		List<Entity> all = new ArrayList<>();
		List<Object[]> seated = new ArrayList<>();
		for (Held h : held) {
			Entity e = h.e();
			// Minecraft draws a local player only when the camera belongs to that very object, and the player object is replaced when the
			// dimension changes: the new player (the camera's owner) stands in for the old rider.
			if (e instanceof net.minecraft.client.player.LocalPlayer && mc.player != null) {
				e = mc.player;
			}
			LivingEntity l = e instanceof LivingEntity le ? le : null;
			saved.add(save(e));
			Vec3 p = cam.add(h.offset());
			if (PortalViewContext.DEBUG_PANES) {
				com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] held {} cam={} offset={} pos={} removed={} passenger={} vehicle={}", e.getType().builtInRegistryHolder().key().identifier(), cam, h.offset(), p, e.isRemoved(), e.isPassenger(), e.getVehicle() == null ? null : e.getVehicle().getType().builtInRegistryHolder().key().identifier());
			}
			lendLevel(mc, e, levels);
			e.setPos(p.x, p.y, p.z);
			e.setYRot(h.yRot());
			e.setXRot(h.xRot());
			pose(e);
			if (l != null) {
				l.yHeadRot = h.yRot();
				l.yHeadRotO = h.yRot();
				l.yBodyRot = h.yRot();
				l.yBodyRotO = h.yRot();
			}
			if (!all.isEmpty() && e.getVehicle() != all.get(0)) {
				// also when the new vehicle has arrived already: here the rider belongs to the old one
				seated.add(new Object[]{e, e.getVehicle()});
				((com.renderingportal.mixin.client.EntityLevelInvoker) e).renderingportal$setVehicle(all.get(0));
			}
			// the new player object already belongs to the new world: an orientation kept for it is not the entrance's any more
			com.renderingportal.api.PortalEntityPose.pose(e, e == h.e() ? heldRotation : new org.joml.Quaterniond());
			if (PortalViewContext.DEBUG_PANES) {
				net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(e.getEyePosition());
				com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] held-light {} at={} chunk={} sky={} block={} lost={}", e.getType().builtInRegistryHolder().key().identifier(), at,
						e.level().hasChunk(at.getX() >> 4, at.getZ() >> 4), e.level().getBrightness(net.minecraft.world.level.LightLayer.SKY, at),
						e.level().getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at), vehicleLost);
			}
			all.add(e);
		}
		extras = all;
		return () -> {
			extras = List.of();
			com.renderingportal.api.PortalEntityPose.clear();
			for (Object[] s : seated) {
				((com.renderingportal.mixin.client.EntityLevelInvoker) s[0]).renderingportal$setVehicle((Entity) s[1]);
			}
			restore(saved);
			returnLevels(levels);
		};
	}

	static void restore(List<Saved> saved) {
		for (Saved s : saved) {
			Entity e = s.e();
			e.setPos(s.x(), s.y(), s.z());
			e.xo = s.xo();
			e.yo = s.yo();
			e.zo = s.zo();
			e.xOld = s.xOld();
			e.yOld = s.yOld();
			e.zOld = s.zOld();
			e.setYRot(s.yRot());
			e.setXRot(s.xRot());
			e.yRotO = s.yRotO();
			e.xRotO = s.xRotO();
			if (e instanceof LivingEntity l) {
				l.yHeadRot = s.head();
				l.yHeadRotO = s.headO();
				l.yBodyRot = s.body();
				l.yBodyRotO = s.bodyO();
			}
		}
	}

	/** The crossing carried a vehicle with riders, but the player has no vehicle in the new level yet. */
	public static boolean waitingForVehicle(Minecraft mc) {
		return !held.isEmpty() && mc.player != null && mc.player.getVehicle() == null;
	}

	/** Forgets the held pose (the crossing is over). */
	public static void clearHeld() {
		BridgeOthers.clear();
		held = List.of();
	}

	private static void collect(Entity e, List<Entity> out) {
		out.add(e);
		for (Entity p : e.getPassengers()) {
			collect(p, out);
		}
	}

	private static void moveRiders(Entity vehicle, PortalTransformation t) {
		for (Entity rider : vehicle.getPassengers()) {
			PortalTransformation.Look look = t.look(rider.getYRot(), rider.getXRot());
			rider.setYRot(look.yaw());
			rider.setXRot(look.pitch());
			vehicle.positionRider(rider);
			pose(rider);
			if (rider instanceof LivingEntity l) {
				l.yHeadRot = look.yaw();
				l.yHeadRotO = look.yaw();
				l.yBodyRot = look.yaw();
				l.yBodyRotO = look.yaw();
			}
			moveRiders(rider, t);
		}
	}

	/** No interpolation: the entity is drawn exactly where it is now. */
	private static void pose(Entity e) {
		e.xo = e.getX();
		e.yo = e.getY();
		e.zo = e.getZ();
		e.xOld = e.getX();
		e.yOld = e.getY();
		e.zOld = e.getZ();
		e.yRotO = e.getYRot();
		e.xRotO = e.getXRot();
	}
}
