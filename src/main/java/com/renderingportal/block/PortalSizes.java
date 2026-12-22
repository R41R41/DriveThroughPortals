package com.renderingportal.block;

import com.renderingportal.portal.PortalMath;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.entity.player.Player;

/** The size each player's next placed portal gets. Set with {@code /portalsize <w> <h>}. */
public final class PortalSizes {
	private static final Map<UUID, int[]> SIZES = new ConcurrentHashMap<>();

	private PortalSizes() {
	}

	public static int[] get(Player player) {
		return SIZES.getOrDefault(player.getUUID(), new int[] {3, 3}).clone();
	}

	public static void set(Player player, int width, int height) {
		SIZES.put(player.getUUID(), new int[] {clamp(width), clamp(height)});
	}

	public static int clamp(int value) {
		return Math.max(1, Math.min(PortalMath.MAX_SIZE, value));
	}
}
