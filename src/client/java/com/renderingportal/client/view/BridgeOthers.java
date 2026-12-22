package com.renderingportal.client.view;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Everybody else, while the copy of the new world stands in for the real one after a crossing. The copy gets no more news then, so its
 * racers would freeze on the spot, and the real ones arrive a moment later under new ids. Shown are: the entities the real world already
 * has, plus those only the copy knows, moved on with their last speed. When the real one arrives, the difference fades out.
 * A real one counts as arrived once it has been there for a moment: right after it appears it may stand still, face the wrong way (another
 * mod's news about it is still on the way) and be made anew.
 */
public final class BridgeOthers {
	private static final double MAX_GUESS_SECONDS = 1.5;
	private static final double FADE_SECONDS = 0.7;
	/** A larger difference than this (blocks) is a real jump: do not glide. */
	private static final double MAX_FADE = 8.0;
	private static final double MOVING = 0.1;
	private static final double WAIT_RANGE = 48.0;
	private static final double SETTLE_SECONDS = 0.12;
	/** Ticks over which the speed is measured. */
	private static final int SPEED_TICKS = 4;
	/** Blocks per tick: more is a teleport. */
	private static final double MAX_SPEED = 5.0;
	private static final long SEEN_NANOS = 500_000_000L;

	private record Start(Vec3 pos, Vec3 velocity, long at) {
	}

	private record Drawn(Vec3 pos, Vec3 velocity, long at) {
		Vec3 at(long now) {
			return pos.add(velocity.scale(20.0 * (now - at) / 1.0e9));
		}
	}

	private record Fresh(Entity entity, long at) {
	}

	/** Where somebody was last drawn behind a portal, and the positions of the last ticks (a vehicle moved by another mod reports no speed). */
	private static final class Seen {
		private Vec3 pos;
		private long at;
		private long tick = Long.MIN_VALUE;
		private final java.util.ArrayDeque<Vec3> ticks = new java.util.ArrayDeque<>();

		private Vec3 velocity() {
			return ticks.size() < 2 ? Vec3.ZERO : flat(ticks.getLast().subtract(ticks.getFirst()).scale(1.0 / (ticks.size() - 1)));
		}
	}

	private record Join(Vec3 offset, long at) {
	}

	private static ClientLevel copy;
	private static long since;
	private static final Map<UUID, Start> STARTS = new HashMap<>();
	/** Behind the portal, and in the player's own world. */
	private static final Map<UUID, Seen> SEEN = new HashMap<>();
	private static final Map<UUID, Seen> SEEN_HERE = new HashMap<>();
	private static final Map<UUID, Drawn> DRAWN = new HashMap<>();
	private static final Map<UUID, Fresh> FRESH = new HashMap<>();
	/** The real one has been shown: whoever is gone after that is gone, the copy must not bring them back. */
	private static final Set<UUID> SETTLED = new HashSet<>();
	private static final Map<UUID, Join> JOINS = new HashMap<>();
	private static List<Entity> shown;
	private static boolean waiting;

	private BridgeOthers() {
	}

	/** The entities to draw instead of the copy's own ones, or {@code null}. */
	public static List<Entity> shownOrNull() {
		return shown;
	}

	/** Somebody who moves nearby is still known to the copy only: the bridge should stay a little longer. */
	public static boolean waiting() {
		return waiting;
	}

	static void clear() {
		copy = null;
		shown = null;
		waiting = false;
		STARTS.clear();
		DRAWN.clear();
		JOINS.clear();
		FRESH.clear();
		SETTLED.clear();
	}

	/** Before the crossing: remembers how the others move, behind the portal and on this side. Called for every view that is drawn. */
	public static void watch(Minecraft mc) {
		ClientLevel view = PortalViewContext.viewLevel();
		ClientLevel real = PortalViewContext.playerLevel(); // mc.level is the view's world while a view is drawn
		if (view == null || real == null || view == real) {
			return;
		}
		long now = System.nanoTime();
		long tick = real.getGameTime();
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		note(SEEN, view, now, tick, partial);
		note(SEEN_HERE, real, now, tick, partial);
	}

	private static void note(Map<UUID, Seen> seen, ClientLevel level, long now, long tick, float partial) {
		for (Entity e : level.entitiesForRendering()) {
			Seen s = seen.computeIfAbsent(e.getUUID(), k -> new Seen());
			s.pos = e.getPosition(partial);
			s.at = now;
			if (s.tick != tick) {
				s.tick = tick;
				Vec3 p = e.position();
				if (!s.ticks.isEmpty() && s.ticks.getLast().distanceTo(p) > MAX_SPEED) {
					s.ticks.clear();
				}
				s.ticks.addLast(p);
				if (s.ticks.size() > SPEED_TICKS + 1) {
					s.ticks.removeFirst();
				}
			}
		}
		seen.values().removeIf(s -> now - s.at > SEEN_NANOS);
	}

	private static Start start(Entity e, long now) {
		Seen s = SEEN.get(e.getUUID());
		Vec3 v = velocity(e.getRootVehicle());
		if (s == null || now - s.at > SEEN_NANOS) {
			return new Start(e.position(), v, now);
		}
		if (v.lengthSqr() == 0.0) {
			v = s.velocity();
			Seen here = SEEN_HERE.get(e.getUUID());
			var portal = PortalViewContext.crossingTransformation();
			if (here != null && portal != null && now - here.at <= SEEN_NANOS && here.velocity().lengthSqr() > v.lengthSqr()) {
				v = flat(portal.vector(here.velocity())); // it has only just come out itself and may have stood still at first: the speed it went in with
				if (PortalViewContext.DEBUG_PANES) {
					com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] fresh other {} goes on with {}", e.getUUID().toString().substring(0, 4), v);
				}
			}
		}
		return new Start(s.pos, v, s.at);
	}

	/** @param own the player's own vehicle and riders (drawn separately) */
	static Runnable begin(Minecraft mc, Set<UUID> own) {
		ClientLevel view = PortalViewContext.viewLevel();
		ClientLevel real = PortalViewContext.playerLevel();
		if (view == null || real == null || view == real || mc.player == null) {
			return () -> {
			};
		}
		long now = System.nanoTime();
		if (copy != view) {
			clear();
			copy = view;
			since = now;
		}
		double t = (now - since) / 1.0e9;
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		Set<UUID> mine = new HashSet<>(own);
		mine.add(mc.player.getUUID());
		Entity root = mc.player.getRootVehicle();
		mine.add(root.getUUID());
		for (Entity e : root.getIndirectPassengers()) {
			mine.add(e.getUUID());
		}
		Map<UUID, Entity> arrived = new HashMap<>();
		for (Entity e : real.entitiesForRendering()) {
			if (!mine.contains(e.getUUID()) && !e.isRemoved()) {
				Fresh f = FRESH.get(e.getUUID());
				if (f == null || f.entity() != e) {
					f = new Fresh(e, now);
					FRESH.put(e.getUUID(), f);
				}
				if (SETTLED.contains(e.getUUID()) || (now - f.at()) / 1.0e9 >= SETTLE_SECONDS) {
					SETTLED.add(e.getUUID());
					arrived.put(e.getUUID(), e);
				}
			}
		}
		List<Entity> known = new ArrayList<>();
		for (Entity e : view.entitiesForRendering()) {
			if (!mine.contains(e.getUUID()) && !SETTLED.contains(e.getUUID())) {
				known.add(e);
			}
		}
		List<PortalGhosts.Saved> saved = new ArrayList<>();
		List<Object[]> levels = new ArrayList<>();
		List<Entity> all = new ArrayList<>();
		boolean wait = false;
		for (Entity e : known) {
			Start s = STARTS.computeIfAbsent(e.getUUID(), k -> start(e, now));
			boolean moving = s.velocity().lengthSqr() > 0.0;
			if (moving && t > MAX_GUESS_SECONDS) {
				continue;
			}
			saved.add(PortalGhosts.save(e));
			Vec3 p = s.pos().add(s.velocity().scale(20.0 * (now - s.at()) / 1.0e9));
			e.setPos(p.x, p.y, p.z);
			e.xo = e.xOld = p.x;
			e.yo = e.yOld = p.y;
			e.zo = e.zOld = p.z;
			DRAWN.put(e.getUUID(), new Drawn(p, s.velocity(), now));
			wait |= moving && p.distanceTo(mc.player.position()) < WAIT_RANGE;
			all.add(e);
		}
		for (Entity e : arrived.values()) {
			Drawn before = DRAWN.get(e.getUUID());
			Join j = JOINS.computeIfAbsent(e.getUUID(), k -> {
				Vec3 d = before == null ? Vec3.ZERO : before.at(now).subtract(e.getPosition(partial));
				return new Join(d.length() > MAX_FADE ? Vec3.ZERO : d, now);
			});
			saved.add(PortalGhosts.save(e));
			double k = 1.0 - (now - j.at()) / 1.0e9 / FADE_SECONDS;
			if (k > 0.0 && j.offset().lengthSqr() > 0.0) {
				wait |= e.position().distanceTo(mc.player.position()) < WAIT_RANGE;
				Vec3 d = j.offset().scale(k * k * (3.0 - 2.0 * k));
				e.setPos(e.getX() + d.x, e.getY() + d.y, e.getZ() + d.z);
				e.xo += d.x;
				e.yo += d.y;
				e.zo += d.z;
				e.xOld += d.x;
				e.yOld += d.y;
				e.zOld += d.z;
			}
			PortalGhosts.lendLevel(mc, e, levels);
			all.add(e);
		}
		waiting = wait;
		shown = all;
		if (PortalViewContext.DEBUG_PANES) {
			StringBuilder sb = new StringBuilder();
			for (Entity e : all) {
				Start s = STARTS.get(e.getUUID());
				boolean real1 = arrived.containsKey(e.getUUID());
				if (e.isVehicle() || e.isPassenger() || e.hasCustomName() || s != null && s.velocity().lengthSqr() > 0.0) {
					Vec3 at = e.getPosition(partial);
					sb.append(' ').append(real1 ? "real:" : "guess:").append(e.getUUID().toString(), 0, 4)
							.append(String.format(java.util.Locale.ROOT, "(%.2f,%.2f,%.2f,yaw %.0f)", at.x, at.y, at.z, e.getYRot()));
				}
			}
			com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] others t={} real={} guess={}{}", String.format(java.util.Locale.ROOT, "%.3f", t), arrived.size(), known.size(), sb);
		}
		return () -> {
			shown = null;
			PortalGhosts.restore(saved);
			PortalGhosts.returnLevels(levels);
		};
	}

	/** Blocks per tick; zero for somebody who stands (a resting boat still carries the pull of gravity). */
	private static Vec3 velocity(Entity root) {
		return flat(root.getDeltaMovement());
	}

	private static Vec3 flat(Vec3 v) {
		Vec3 flat = Math.abs(v.y) < MOVING ? new Vec3(v.x, 0.0, v.z) : v;
		return flat.length() < MOVING ? Vec3.ZERO : flat;
	}
}
