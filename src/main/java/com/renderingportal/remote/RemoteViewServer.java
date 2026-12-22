package com.renderingportal.remote;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalApi;
import com.renderingportal.api.PortalInfo;
import com.renderingportal.api.PortalLink;
import com.renderingportal.portal.PortalRegistry;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

/**
 * Server side of the remote view: while a player is near a portal that leads to another dimension, the area in
 * front of the exit is kept loaded (a ticket that expires by itself) and its chunks are sent to that player in
 * {@link RemotePayloads}; block and light changes in those chunks follow. Players without the mod get nothing.
 *
 * <p>Range: nearest portals first; a portal counts when the player is closer than
 * {@code max(48, speed * 3 s)} blocks (capped), with a little hysteresis; the area is long along the exit's
 * normal and narrow across it ({@link RemoteRegion}); limits per dimension and per player.
 */
public final class RemoteViewServer {
	/** The scan runs every this many server ticks. */
	static final int SCAN_INTERVAL = 5;
	/** Tickets are re-added every this many scans; they expire after {@link #TICKET_TIMEOUT} ticks by themselves. */
	static final int TICKET_REFRESH_SCANS = 4;
	static final long TICKET_TIMEOUT = 60L;
	/** Loads the chunk (to the full status) but does not simulate it; not saved. */
	static final TicketType TICKET = new TicketType(TICKET_TIMEOUT, TicketType.FLAG_LOADING);

	static final double BASE_TRIGGER = 64.0;
	static final double MAX_TRIGGER = 320.0;
	static final double LOOKAHEAD_SECONDS = 6.0;
	static final double HYSTERESIS = 16.0;
	/** The client keeps one square of chunks around the first exit; keep every chunk inside it. */
	public static final int VIEW_RADIUS_CHUNKS = 38;
	static final int MAX_CHUNKS_PER_DIM = 160;
	static final int MAX_CHUNKS_PER_PLAYER = 240;
	static final int SEND_BUDGET_PER_SCAN = 16;
	static final int BLOCKS_PER_TICK = 256;
	static final int LIGHT_DELAY_TICKS = 10;
	static final int OPEN_REFRESH_TICKS = 200;

	private static final boolean DEV = Boolean.getBoolean("renderingportal.dev");
	private static final Map<UUID, PlayerState> STATES = new HashMap<>();

	private RemoteViewServer() {
	}

	/** Development: logs a hash of every chunk sent to {@code player}, to compare with the client's copy. */
	static void devHash(ServerPlayer player) {
		PlayerState st = STATES.get(player.getUUID());
		if (st == null) {
			RenderingPortalMod.LOGGER.info("[remote-server-hash] {}: no state", player.getName().getString());
			return;
		}
		for (var e : st.dims.entrySet()) {
			ServerLevel level = player.level().getServer().getLevel(e.getKey());
			StringBuilder sb = new StringBuilder();
			long total = 0;
			int n = 0;
			int missing = 0;
			var it = e.getValue().sent.iterator();
			while (it.hasNext()) {
				long c = it.nextLong();
				LevelChunk chunk = level == null ? null : level.getChunkSource().getChunkNow(RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c));
				if (chunk == null) {
					missing++;
					continue;
				}
				long h = RemoteHash.hash(chunk);
				total += h;
				n++;
				sb.append(RemoteRegion.unpackX(c)).append(',').append(RemoteRegion.unpackZ(c)).append(':').append(Long.toHexString(h)).append(';');
			}
			RenderingPortalMod.LOGGER.info("[remote-server-hash] {} chunks={} missing={} total={} list={}", e.getKey().identifier(), n, missing, Long.toHexString(total), sb);
		}
	}

	private static final class DimState {
		final int centerX;
		final int centerZ;
		final LongOpenHashSet sent = new LongOpenHashSet();
		int lastOpenTick;
		int wanted;
		long bytes;
		final RemoteEntities.Tracker entities = new RemoteEntities.Tracker();

		DimState(int centerX, int centerZ) {
			this.centerX = centerX;
			this.centerZ = centerZ;
		}
	}

	private static final class PlayerState {
		ServerLevel level;
		Vec3 lastPos;
		double speed;
		Set<UUID> active = new HashSet<>();
		final Map<ResourceKey<Level>, DimState> dims = new LinkedHashMap<>();
		int lastLogTick;
		String lastLog = "";
	}

	/** One dimension that some portal near the player leads to. */
	private static final class Want {
		final LongLinkedOpenHashSet chunks = new LongLinkedOpenHashSet();
		int centerX;
		int centerZ;
		boolean hasCenter;
		int portals;
	}

	public static void register() {
		ServerTickEvents.END_SERVER_TICK.register(RemoteViewServer::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> STATES.remove(handler.getPlayer().getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			STATES.clear();
			RemoteChanges.clear();
		});
	}

	/** True when the player has a remote copy of {@code dimension} with this chunk (for tests and diagnostics). */
	public static boolean hasSent(UUID player, ResourceKey<Level> dimension, int chunkX, int chunkZ) {
		PlayerState st = STATES.get(player);
		DimState ds = st == null ? null : st.dims.get(dimension);
		return ds != null && ds.sent.contains(RemoteRegion.pack(chunkX, chunkZ));
	}

	private static void tick(MinecraftServer server) {
		int t = server.getTickCount();
		if (t % SCAN_INTERVAL == 0) {
			scan(server, t);
		}
		flushChanges(server, t);
		if (t % RemoteEntities.INTERVAL == 1) {
			updateEntities(server, t);
		}
	}

	private static void updateEntities(MinecraftServer server, int t) {
		for (var entry : STATES.entrySet()) {
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			if (player == null) {
				continue;
			}
			for (var d : entry.getValue().dims.entrySet()) {
				ServerLevel target = server.getLevel(d.getKey());
				if (target == null) {
					continue;
				}
				try {
					RemoteEntities.update(player, target, d.getKey(), d.getValue().sent, t, d.getValue().entities, DEV);
				} catch (RuntimeException e) {
					RenderingPortalMod.LOGGER.error("[remote-server] entity update failed for {}", player.getName().getString(), e);
				}
			}
		}
	}

	// ---- scan ----

	private static void scan(MinecraftServer server, int t) {
		boolean refreshTickets = (t / SCAN_INTERVAL) % TICKET_REFRESH_SCANS == 0;
		Map<ResourceKey<Level>, LongOpenHashSet> watched = new HashMap<>();
		List<ServerPlayer> players = server.getPlayerList().getPlayers();
		STATES.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
		for (ServerPlayer player : players) {
			if (!ServerPlayNetworking.canSend(player, RemotePayloads.Open.TYPE)) {
				continue;
			}
			PlayerState st = STATES.computeIfAbsent(player.getUUID(), k -> new PlayerState());
			try {
				scanPlayer(server, player, st, t, refreshTickets);
			} catch (RuntimeException e) {
				RenderingPortalMod.LOGGER.error("[remote-server] scan failed for {}", player.getName().getString(), e);
				st.dims.clear();
			}
			for (var e : st.dims.entrySet()) {
				watched.computeIfAbsent(e.getKey(), k -> new LongOpenHashSet()).addAll(e.getValue().sent);
			}
		}
		RemoteChanges.setWatched(watched);
	}

	private static void scanPlayer(MinecraftServer server, ServerPlayer player, PlayerState st, int t, boolean refreshTickets) {
		ServerLevel level = player.level();
		if (st.level != level) {
			// changed dimension (the client throws its copies away by itself) or first scan
			st.dims.clear();
			st.active = new HashSet<>();
			st.level = level;
			st.lastPos = null;
			st.speed = 0.0;
		}
		Entity root = player.getRootVehicle();
		Vec3 pos = root.position();
		if (st.lastPos != null) {
			double v = Math.min(120.0, pos.distanceTo(st.lastPos) / (SCAN_INTERVAL / 20.0));
			st.speed = Math.max(v, st.speed * 0.8);
		}
		st.lastPos = pos;
		double trigger = Math.min(MAX_TRIGGER, Math.max(BASE_TRIGGER, st.speed * LOOKAHEAD_SECONDS));

		Map<ResourceKey<Level>, Want> wants = new LinkedHashMap<>();
		Set<UUID> nowActive = new HashSet<>();
		if (!PortalRegistry.isEmpty(level)) {
			List<PortalInfo> near = new ArrayList<>();
			for (PortalInfo portal : PortalApi.getPortals(level)) {
				PortalLink link = portal.link().orElse(null);
				if (link == null || link.dimension().equals(level.dimension())) {
					continue;
				}
				double limit = trigger + (st.active.contains(portal.id()) ? HYSTERESIS : 0.0);
				if (portal.center().distanceTo(pos) <= limit) {
					near.add(portal);
				}
			}
			near.sort(java.util.Comparator.comparingDouble(p -> p.center().distanceTo(pos)));
			for (PortalInfo portal : near) {
				PortalLink link = portal.link().get();
				if (server.getLevel(link.dimension()) == null) {
					continue;
				}
				nowActive.add(portal.id());
				Want want = wants.computeIfAbsent(link.dimension(), k -> new Want());
				want.portals++;
				if (!want.hasCenter) {
					DimState existing = st.dims.get(link.dimension());
					want.centerX = existing != null ? existing.centerX : Math.floorDiv((int) Math.floor(link.center().x), 16);
					want.centerZ = existing != null ? existing.centerZ : Math.floorDiv((int) Math.floor(link.center().z), 16);
					want.hasCenter = true;
				}
				double size = Math.max(link.width(), link.height());
				LongArrayList chunks = RemoteRegion.chunks(link.center().x, link.center().z, link.normal().x, link.normal().z,
						size, RemoteRegion.depthFor(link.width(), link.height()));
				for (long c : chunks) {
					if (Math.abs(RemoteRegion.unpackX(c) - want.centerX) <= VIEW_RADIUS_CHUNKS
							&& Math.abs(RemoteRegion.unpackZ(c) - want.centerZ) <= VIEW_RADIUS_CHUNKS
							&& want.chunks.size() < MAX_CHUNKS_PER_DIM) {
						want.chunks.add(c);
					}
				}
			}
		}
		st.active = nowActive;

		// per-player cap: nearest dimensions (first in the map) keep their share
		int budgetChunks = MAX_CHUNKS_PER_PLAYER;
		for (Want want : wants.values()) {
			if (want.chunks.size() > budgetChunks) {
				LongLinkedOpenHashSet cut = new LongLinkedOpenHashSet();
				var it = want.chunks.iterator();
				while (it.hasNext() && cut.size() < budgetChunks) {
					cut.add(it.nextLong());
				}
				want.chunks.clear();
				want.chunks.addAll(cut);
			}
			budgetChunks -= want.chunks.size();
		}

		// dimensions that are no longer wanted
		var dimIt = st.dims.entrySet().iterator();
		while (dimIt.hasNext()) {
			var e = dimIt.next();
			if (!wants.containsKey(e.getKey())) {
				ServerPlayNetworking.send(player, new RemotePayloads.Close(e.getKey()));
				RenderingPortalMod.LOGGER.info("[remote-server] {}: close {} (had {} chunks, {} KB on the wire)", player.getName().getString(), e.getKey().identifier(), e.getValue().sent.size(), e.getValue().bytes >> 10);
				dimIt.remove();
			}
		}

		int budget = SEND_BUDGET_PER_SCAN;
		for (var entry : wants.entrySet()) {
			ResourceKey<Level> dim = entry.getKey();
			Want want = entry.getValue();
			ServerLevel target = server.getLevel(dim);
			DimState ds = st.dims.get(dim);
			if (ds == null) {
				ds = new DimState(want.centerX, want.centerZ);
				st.dims.put(dim, ds);
				sendOpen(player, target, ds, t);
				RenderingPortalMod.LOGGER.info("[remote-server] {}: open {} center chunk {},{} wanted {} chunks from {} portal(s)",
						player.getName().getString(), dim.identifier(), ds.centerX, ds.centerZ, want.chunks.size(), want.portals);
			} else if (t - ds.lastOpenTick >= OPEN_REFRESH_TICKS) {
				sendOpen(player, target, ds, t);
			}
			ds.wanted = want.chunks.size();

			if (refreshTickets) {
				for (long c : want.chunks) {
					target.getChunkSource().addTicketWithRadius(TICKET, new ChunkPos(RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c)), 0);
				}
			}

			// stop sending chunks that are no longer wanted
			var sentIt = ds.sent.iterator();
			while (sentIt.hasNext()) {
				long c = sentIt.nextLong();
				if (!want.chunks.contains(c)) {
					ServerPlayNetworking.send(player, new RemotePayloads.Forget(dim, RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c)));
					sentIt.remove();
				}
			}
			// send the nearest chunks that are loaded and lit
			for (long c : want.chunks) {
				if (budget <= 0) {
					break;
				}
				if (ds.sent.contains(c)) {
					continue;
				}
				LevelChunk chunk = target.getChunkSource().getChunkNow(RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c));
				if (chunk == null || !chunk.isLightCorrect()) {
					continue;
				}
				ClientboundLevelChunkWithLightPacket packet = new ClientboundLevelChunkWithLightPacket(chunk, target.getLightEngine(), null, null);
				if (DEV) {
					// size on the wire, for memory estimates (about the size the chunk takes on the client)
					RegistryFriendlyByteBuf tmp = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), target.registryAccess());
					ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(tmp, packet);
					ds.bytes += tmp.writerIndex();
					tmp.release();
				}
				ServerPlayNetworking.send(player, new RemotePayloads.Chunk(dim, packet));
				ds.sent.add(c);
				budget--;
			}
		}

		if (DEV && !st.dims.isEmpty() && t - st.lastLogTick >= 40) {
			StringBuilder sb = new StringBuilder();
			for (var e : st.dims.entrySet()) {
				sb.append(e.getKey().identifier()).append(" sent=").append(e.getValue().sent.size()).append('/').append(e.getValue().wanted).append(" wireKB=").append(e.getValue().bytes >> 10)
						.append(" entities=").append(e.getValue().entities.trackedCount()).append(" skipped=").append(e.getValue().entities.skipped)
						.append(" entPackets=").append(e.getValue().entities.packets).append(" entKB=").append(e.getValue().entities.bytes >> 10).append(" ");
			}
			String text = sb.toString();
			if (!text.equals(st.lastLog)) {
				RenderingPortalMod.LOGGER.info("[remote-server] {} speed={} trigger={} {}", player.getName().getString(), (int) st.speed, (int) trigger, text);
				st.lastLog = text;
			}
			st.lastLogTick = t;
		}
	}

	private static void sendOpen(ServerPlayer player, ServerLevel target, DimState ds, int t) {
		//? if >=26.1 {
		/*long dayTime = 0L;
		*///?} else {
		long dayTime = target.getDayTime();
		//?}
		byte[] clocks = new byte[0];
		//? if >=26.1 {
		/*net.minecraft.network.RegistryFriendlyByteBuf clockBuf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), target.registryAccess());
		net.minecraft.network.protocol.game.ClientboundSetTimePacket.STREAM_CODEC.encode(clockBuf, target.clockManager().createFullSyncPacket());
		clocks = new byte[clockBuf.readableBytes()];
		clockBuf.readBytes(clocks);
		*///?}
		ServerPlayNetworking.send(player, new RemotePayloads.Open(
				target.dimension(),
				target.dimensionTypeRegistration().unwrapKey().orElseThrow().identifier(),
				target.isFlat(),
				target.getSeaLevel(),
				BiomeManager.obfuscateSeed(target.getSeed()),
				target.getGameTime(),
				dayTime,
				ds.centerX,
				ds.centerZ,
				clocks));
		ds.lastOpenTick = t;
	}

	// ---- block and light changes ----

	private static void flushChanges(MinecraftServer server, int t) {
		if (!RemoteChanges.hasPending()) {
			return;
		}
		for (ResourceKey<Level> dim : RemoteChanges.dimensions()) {
			ServerLevel target = server.getLevel(dim);
			if (target == null) {
				continue;
			}
			List<BlockPos> blocks = RemoteChanges.takeBlocks(dim, BLOCKS_PER_TICK);
			List<Long> lights = RemoteChanges.takeLight(dim, t, LIGHT_DELAY_TICKS);
			if (blocks.isEmpty() && lights.isEmpty()) {
				continue;
			}
			for (var entry : STATES.entrySet()) {
				DimState ds = entry.getValue().dims.get(dim);
				ServerPlayer player = ds == null ? null : server.getPlayerList().getPlayer(entry.getKey());
				if (player == null) {
					continue;
				}
				for (BlockPos pos : blocks) {
					if (ds.sent.contains(RemoteRegion.pack(pos.getX() >> 4, pos.getZ() >> 4))) {
						ServerPlayNetworking.send(player, new RemotePayloads.Block(dim, new ClientboundBlockUpdatePacket(target, pos)));
					}
				}
				for (long c : lights) {
					if (ds.sent.contains(c)) {
						ServerPlayNetworking.send(player, new RemotePayloads.Light(dim,
								new ClientboundLightUpdatePacket(new ChunkPos(RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c)), target.getLightEngine(), null, null)));
					}
				}
			}
		}
	}
}
