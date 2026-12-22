package com.renderingportal.remote;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Collects block and light changes in the chunks that some player is watching from another dimension.
 * Called from the two server mixins (always on the server thread); read by {@link RemoteViewServer}.
 */
public final class RemoteChanges {
	/** Chunks that some player currently has, per dimension. Rebuilt by the server scan. */
	private static final Map<ResourceKey<Level>, LongOpenHashSet> WATCHED = new HashMap<>();
	private static final Map<ResourceKey<Level>, Set<BlockPos>> BLOCKS = new HashMap<>();
	/** chunk -> game tick when light first changed. */
	private static final Map<ResourceKey<Level>, Long2LongOpenHashMap> LIGHT = new HashMap<>();

	private RemoteChanges() {
	}

	static void setWatched(Map<ResourceKey<Level>, LongOpenHashSet> now) {
		WATCHED.clear();
		WATCHED.putAll(now);
		// forget pending changes of chunks nobody watches any more
		BLOCKS.entrySet().removeIf(e -> !WATCHED.containsKey(e.getKey()));
		LIGHT.entrySet().removeIf(e -> !WATCHED.containsKey(e.getKey()));
	}

	public static void onBlockChanged(ResourceKey<Level> dimension, BlockPos pos) {
		LongOpenHashSet set = WATCHED.get(dimension);
		if (set == null || !set.contains(RemoteRegion.pack(pos.getX() >> 4, pos.getZ() >> 4))) {
			return;
		}
		BLOCKS.computeIfAbsent(dimension, k -> new LinkedHashSet<>()).add(pos.immutable());
	}

	public static void onLightChanged(ResourceKey<Level> dimension, int chunkX, int chunkZ, long gameTime) {
		LongOpenHashSet set = WATCHED.get(dimension);
		if (set == null || !set.contains(RemoteRegion.pack(chunkX, chunkZ))) {
			return;
		}
		LIGHT.computeIfAbsent(dimension, k -> new Long2LongOpenHashMap()).putIfAbsent(RemoteRegion.pack(chunkX, chunkZ), gameTime);
	}

	/** Takes up to {@code max} pending block changes of a dimension. */
	static List<BlockPos> takeBlocks(ResourceKey<Level> dimension, int max) {
		Set<BlockPos> set = BLOCKS.get(dimension);
		if (set == null || set.isEmpty()) {
			return List.of();
		}
		List<BlockPos> out = new ArrayList<>(Math.min(max, set.size()));
		var it = set.iterator();
		while (it.hasNext() && out.size() < max) {
			out.add(it.next());
			it.remove();
		}
		return out;
	}

	/** Takes the chunks whose light changed at least {@code minAge} ticks ago. */
	static List<Long> takeLight(ResourceKey<Level> dimension, long gameTime, long minAge) {
		Long2LongOpenHashMap map = LIGHT.get(dimension);
		if (map == null || map.isEmpty()) {
			return List.of();
		}
		List<Long> out = new ArrayList<>();
		var it = map.long2LongEntrySet().iterator();
		while (it.hasNext()) {
			var e = it.next();
			if (gameTime - e.getLongValue() >= minAge) {
				out.add(e.getLongKey());
				it.remove();
			}
		}
		return out;
	}

	static boolean hasPending() {
		return !BLOCKS.isEmpty() || !LIGHT.isEmpty();
	}

	static Set<ResourceKey<Level>> dimensions() {
		Set<ResourceKey<Level>> all = new LinkedHashSet<>(BLOCKS.keySet());
		all.addAll(LIGHT.keySet());
		return all;
	}

	static void clear() {
		WATCHED.clear();
		BLOCKS.clear();
		LIGHT.clear();
	}
}
