package com.renderingportal.client.world;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.remote.RemoteRegion;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Development logging (only with {@code -Drenderingportal.dev=true}, i.e. {@code -Pdev=true}): state lines
 * ({@code [remote] state ...}), a block comparison with the integrated server's own level
 * ({@code [remote] verify ...}) and rough heap numbers ({@code [remote-mem] ...}). The heap numbers call
 * {@code System.gc()}, which is why this is off in normal play.
 */
final class RemoteDiagnostics {
	private static final boolean DEV = Boolean.getBoolean("renderingportal.dev");
	private static String lastState = "";
	private static long baseHeap = -1;
	private static int memPhase;
	private static int memTick;
	private static final List<java.lang.ref.WeakReference<Object>> DROPPED = new ArrayList<>();
	private static boolean leakSearched;
	private static int verifiedFor = -1;
	private static int lastBlocks;
	private static int verifiedBlocks;
	private static int blockQuietTicks;
	private static int lastChunkCount;
	private static int stableTicks;

	private RemoteDiagnostics() {
	}

	static void opened(RemoteWorlds.Remote r) {
		if (!DEV || com.renderingportal.remote.RemoteKey.isFar(r.name)) { // measuring stops everything for a moment: not in the middle of a crossing
			return;
		}
		baseHeap = usedHeap();
		memPhase = 1;
		memTick = 0;
		verifiedFor = -1;
		stableTicks = 0;
		RenderingPortalMod.LOGGER.info("[remote-mem] before open: {} MB used (after gc)", baseHeap >> 20);
	}

	static void dropped(RemoteWorlds.Remote r) {
		if (!DEV || com.renderingportal.remote.RemoteKey.isFar(r.name)) {
			return;
		}
		DROPPED.add(new java.lang.ref.WeakReference<Object>(r.level));
		memPhase = 3;
		memTick = 0;
	}

	static void tick(int tick) {
		if (!DEV) {
			return;
		}
		int total = 0;
		StringBuilder sb = new StringBuilder();
		for (var e : RemoteWorlds.all().entrySet()) {
			RemoteWorlds.Remote r = e.getValue();
			total += r.chunks.size();
			sb.append(e.getKey().identifier()).append(" chunks=").append(r.chunks.size())
					.append(" loadedInCache=").append(r.level.getChunkSource().getLoadedChunksCount())
					.append(" recv=").append(r.received).append(" forgot=").append(r.forgotten)
					.append(" entities=").append(RemoteWorlds.entityCount(e.getKey())).append(" entAdds=").append(r.entityAdds).append(" entPackets=").append(r.entityPackets).append(" moves=").append(r.entityMoves).append(" datas=").append(r.entityDatas).append(" blockEntities=").append(r.blockEntityPackets)
					.append(" blocks=").append(r.blockUpdates).append(" light=").append(r.lightUpdates).append("; ");
		}
		String state = sb.length() == 0 ? "no copies" : sb.toString();
		if (!state.equals(lastState) && tick % 10 == 0) {
			RenderingPortalMod.LOGGER.info("[remote] state {}", state);
			lastState = state;
		}
		stableTicks = total == lastChunkCount ? stableTicks + 1 : 0;
		lastChunkCount = total;

		// compare blocks after the chunk count stopped changing for 3 seconds, and again after block changes arrived
		int blocks = 0;
		for (RemoteWorlds.Remote r : RemoteWorlds.all().values()) {
			blocks += r.blockUpdates;
		}
		if (blocks != lastBlocks) {
			lastBlocks = blocks;
			blockQuietTicks = 0;
		} else {
			blockQuietTicks++;
		}
		if (total > 0 && ((stableTicks == 60 && verifiedFor != 0) || (blocks != verifiedBlocks && blockQuietTicks == 40))) {
			for (var e : RemoteWorlds.all().entrySet()) {
				verify(e.getValue());
			}
			verifiedFor = 0;
			verifiedBlocks = blocks;
		}
		if (memPhase == 1 && total > 0 && stableTicks == 80) {
			long after = usedHeap();
			RenderingPortalMod.LOGGER.info("[remote-mem] with copy ({} chunks): {} MB used (after gc), difference {} MB",
					total, after >> 20, (after - baseHeap) >> 20);
			memPhase = 2;
		} else if (memPhase == 3 && ++memTick == 20) {
			long after = usedHeap();
			RenderingPortalMod.LOGGER.info("[remote-mem] after drop: {} MB used (after gc), difference to before open {} MB",
					after >> 20, (after - baseHeap) >> 20);
			long alive = DROPPED.stream().filter(w -> w.get() != null).count();
			RenderingPortalMod.LOGGER.info("[remote-mem] dropped copies still reachable after gc: {} of {}", alive, DROPPED.size());
			if (alive > 0 && !leakSearched) {
				leakSearched = true;
				for (var w : DROPPED) {
					Object target = w.get();
					if (target != null) {
						RenderingPortalMod.LOGGER.info("[remote-mem] what keeps a dropped copy alive: {}",
								RemoteLeakFinder.find(Minecraft.getInstance(), target, 6_000_000));
						break;
					}
				}
			}
			memPhase = 0;
		}
	}

	private static long usedHeap() {
		for (int i = 0; i < 3; i++) {
			System.gc();
			try {
				Thread.sleep(50);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		Runtime rt = Runtime.getRuntime();
		return rt.totalMemory() - rt.freeMemory();
	}

	/** Compares columns of blocks in the copy with the integrated server's level (single player only). */
	private static void verify(RemoteWorlds.Remote r) {
		Minecraft mc = Minecraft.getInstance();
		var server = mc.getSingleplayerServer();
		if (server == null) {
			RenderingPortalMod.LOGGER.info("[remote] verify {}: skipped (no integrated server)", r.dimension.identifier());
			StringBuilder sb = new StringBuilder();
			long total = 0;
			int n = 0;
			var it = r.chunks.iterator();
			while (it.hasNext()) {
				long c = it.nextLong();
				var chunk = r.level.getChunkSource().getChunk(com.renderingportal.remote.RemoteRegion.unpackX(c), com.renderingportal.remote.RemoteRegion.unpackZ(c), net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
				if (chunk instanceof net.minecraft.world.level.chunk.LevelChunk lc) {
					long h = com.renderingportal.remote.RemoteHash.hash(lc);
					total += h;
					n++;
					sb.append(com.renderingportal.remote.RemoteRegion.unpackX(c)).append(',').append(com.renderingportal.remote.RemoteRegion.unpackZ(c)).append(':').append(Long.toHexString(h)).append(';');
				}
			}
			RenderingPortalMod.LOGGER.info("[remote-client-hash] {} chunks={} total={} list={}", r.dimension.identifier(), n, Long.toHexString(total), sb);
			return;
		}
		ServerLevel truth = server.getLevel(r.dimension);
		if (truth == null) {
			RenderingPortalMod.LOGGER.info("[remote] verify {}: skipped (server level missing)", r.dimension.identifier());
			return;
		}
		// read the copy here (client thread), then compare on the server thread (server chunks may only be read there)
		List<Long> chunks = new ArrayList<>(r.chunks);
		int step = Math.max(1, chunks.size() / 12);
		int[][] cols = {{3, 3}, {12, 12}, {3, 12}, {8, 8}};
		List<BlockPos> positions = new ArrayList<>();
		List<BlockState> copyStates = new ArrayList<>();
		for (int i = 0; i < chunks.size(); i += step) {
			long c = chunks.get(i);
			int cx = RemoteRegion.unpackX(c);
			int cz = RemoteRegion.unpackZ(c);
			for (int[] col : cols) {
				for (int y = r.level.getMinY(); y < r.level.getMaxY(); y += 3) {
					BlockPos pos = new BlockPos(cx * 16 + col[0], y, cz * 16 + col[1]);
					positions.add(pos);
					copyStates.add(r.level.getBlockState(pos));
				}
			}
		}
		final int sampled = positions.size() / Math.max(1, cols.length * ((r.level.getMaxY() - r.level.getMinY() + 2) / 3));
		try {
			int[] result = server.submit(() -> {
				int compared = 0;
				int nonAir = 0;
				int mismatches = 0;
				int missing = 0;
				for (int i = 0; i < positions.size(); i++) {
					BlockPos pos = positions.get(i);
					if (truth.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
						missing++;
						continue;
					}
					BlockState b = truth.getBlockState(pos);
					compared++;
					if (!b.isAir()) {
						nonAir++;
					}
					if (copyStates.get(i) != b) {
						mismatches++;
						if (mismatches <= 5) {
							RenderingPortalMod.LOGGER.warn("[remote] verify mismatch at {}: copy={} server={}", pos, copyStates.get(i), b);
						}
					}
				}
				return new int[] {compared, nonAir, mismatches, missing};
			}).get(5, java.util.concurrent.TimeUnit.SECONDS);
			RenderingPortalMod.LOGGER.info("[remote] verify {}: chunks={} sampledChunks={} compared={} nonAir={} mismatches={} serverChunkMissing={}",
					r.dimension.identifier(), chunks.size(), sampled, result[0], result[1], result[2], result[3]);
		} catch (Exception e) {
			RenderingPortalMod.LOGGER.warn("[remote] verify {} failed", r.dimension.identifier(), e);
		}
	}

	static void blockApplied(RemoteWorlds.Remote r, BlockPos pos) {
		if (DEV && r.blockUpdates <= 5) {
			RenderingPortalMod.LOGGER.info("[remote] block update #{} at {} -> copy now has {}", r.blockUpdates, pos, r.level.getBlockState(pos));
		}
	}
}
