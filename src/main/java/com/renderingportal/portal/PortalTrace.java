package com.renderingportal.portal;

import com.renderingportal.RenderingPortalMod;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Debug aid: for a few ticks after an entity went through a portal, logs how far it really moved each tick,
 * so the speed before and after can be compared in the log (client and server lines side by side). Only active
 * when started with {@code -Drenderingportal.trace=true} or {@code -Drenderingportal.dev=true}.
 */
public final class PortalTrace {
	private static final boolean ENABLED = Boolean.getBoolean("renderingportal.trace") || Boolean.getBoolean("renderingportal.dev");
	private static final int TICKS = 10;

	private static final class State {
		int left = TICKS;
		int n = 0;
		Vec3 last;
	}

	private static final Map<String, State> ACTIVE = new ConcurrentHashMap<>();

	private PortalTrace() {
	}

	private static String key(String side, Entity entity) {
		return side + entity.getUUID();
	}

	/** Starts tracing this entity on the given side ("client" or "server"). */
	public static void begin(String side, Entity entity) {
		if (ENABLED) {
			State s = new State();
			s.last = entity.position();
			ACTIVE.put(key(side, entity), s);
		}
	}

	/** Call once per tick on that side. Logs the distance moved since the previous call. */
	public static void tick(String side, Entity entity) {
		if (!ENABLED) {
			return;
		}
		State s = ACTIVE.get(key(side, entity));
		if (s == null) {
			return;
		}
		Vec3 pos = entity.position();
		s.n++;
		RenderingPortalMod.LOGGER.info("[portal-trace] side={} tick+{} moved={} deltaMovement={} pos=({}, {}, {})",
				side, s.n,
				String.format(java.util.Locale.ROOT, "%.4f", pos.distanceTo(s.last)),
				String.format(java.util.Locale.ROOT, "%.4f", entity.getDeltaMovement().length()),
				String.format(java.util.Locale.ROOT, "%.3f", pos.x),
				String.format(java.util.Locale.ROOT, "%.3f", pos.y),
				String.format(java.util.Locale.ROOT, "%.3f", pos.z));
		s.last = pos;
		if (--s.left <= 0) {
			ACTIVE.remove(key(side, entity));
		}
	}

	/** Server: ticks the trace of every traced entity that is in the level. */
	public static void tickLevel(net.minecraft.server.level.ServerLevel level) {
		if (!ENABLED || ACTIVE.isEmpty()) {
			return;
		}
		for (String k : ACTIVE.keySet().toArray(new String[0])) {
			if (k.startsWith("server")) {
				Entity entity = level.getEntity(UUID.fromString(k.substring("server".length())));
				if (entity != null) {
					tick("server", entity);
				}
			}
		}
	}
}
