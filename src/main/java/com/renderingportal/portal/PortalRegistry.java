package com.renderingportal.portal;

import com.renderingportal.block.PortalBlockEntity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.world.level.Level;

/**
 * Keeps track of the portal block entities that are loaded in each level, on both the server and the
 * client. Block entities add themselves when they get a level and remove themselves when they are removed
 * (for example when their chunk unloads).
 */
public final class PortalRegistry {
	private static final Map<Level, Set<PortalBlockEntity>> BY_LEVEL = Collections.synchronizedMap(new WeakHashMap<>());

	private PortalRegistry() {
	}

	public static void add(Level level, PortalBlockEntity portal) {
		synchronized (BY_LEVEL) {
			BY_LEVEL.computeIfAbsent(level, k -> new LinkedHashSet<>()).add(portal);
		}
	}

	public static void remove(Level level, PortalBlockEntity portal) {
		synchronized (BY_LEVEL) {
			Set<PortalBlockEntity> set = BY_LEVEL.get(level);
			if (set != null) {
				set.remove(portal);
			}
		}
	}

	/** A copy of the portals loaded in the level. */
	public static List<PortalBlockEntity> all(Level level) {
		synchronized (BY_LEVEL) {
			Set<PortalBlockEntity> set = BY_LEVEL.get(level);
			return set == null || set.isEmpty() ? List.of() : new ArrayList<>(set);
		}
	}

	public static boolean isEmpty(Level level) {
		synchronized (BY_LEVEL) {
			Set<PortalBlockEntity> set = BY_LEVEL.get(level);
			return set == null || set.isEmpty();
		}
	}

	public static PortalBlockEntity find(Level level, UUID portalId) {
		synchronized (BY_LEVEL) {
			Set<PortalBlockEntity> set = BY_LEVEL.get(level);
			if (set != null) {
				for (PortalBlockEntity portal : set) {
					if (portal.getPortalId().equals(portalId)) {
						return portal;
					}
				}
			}
		}
		return null;
	}
}
