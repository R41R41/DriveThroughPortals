package com.renderingportal.client.world;

import com.renderingportal.api.PortalPlane;
import net.minecraft.core.BlockPos;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.mixin.remote.ClientPacketListenerAccessor;
import com.renderingportal.remote.RemotePayloads;
import com.renderingportal.remote.RemoteKey;
import com.renderingportal.remote.RemoteRegion;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * View-only copies of other dimensions on the client: one second {@link ClientLevel} per dimension that a
 * portal near the player leads to. The server tells us when to open one ({@link RemotePayloads.Open}), sends
 * its chunks, light and block changes, and tells us when to drop it.
 *
 * <p>The copy is never ticked. Chunk, light and block packets are handled by the vanilla handlers of the
 * connection with its current level swapped for the copy for the duration of the call (see
 * {@link ClientPacketListenerAccessor}); the renderer's dirty marking is muted meanwhile ({@link RemoteGuard}).
 * All copies are thrown away when the real level changes (crossing into another dimension, disconnect). A copy of
 * the dimension the player is in is always one of a part that is too far away to be loaded (see {@link RemoteKey}).
 *
 * <p>Use {@link PortalWorlds#get} to ask for a level; this class registers itself as the provider.
 */
public final class RemoteWorlds {
	/** Chunk radius of each copy's storage: a square of this radius around the first exit (server keeps inside it). */
	private static final int VIEW_RADIUS = 40;

	/** A copy and what we know about it. */
	static final class Remote {
		/** What the server calls it, see {@link RemoteKey}. */
		final ResourceKey<Level> name;
		final ResourceKey<Level> dimension;
		long lastChunkAt;
		final ClientLevel level;
		final int centerChunkX;
		final int centerChunkZ;
		final LongOpenHashSet chunks = new LongOpenHashSet();
		int received;
		int forgotten;
		int blockUpdates;
		int lightUpdates;
		int entityPackets;
		int entityAdds;
		int entityMoves;
		int entityDatas;
		int blockEntityPackets;
		int openedTick;

		Remote(ResourceKey<Level> name, ClientLevel level, int centerChunkX, int centerChunkZ) {
			this.name = name;
			this.dimension = RemoteKey.dimension(name);
			this.level = level;
			this.centerChunkX = centerChunkX;
			this.centerChunkZ = centerChunkZ;
		}
	}

	private static final Map<ResourceKey<Level>, Remote> WORLDS = new LinkedHashMap<>();
	/** The real level the copies belong to. */
	private static ClientLevel mainLevel;
	private static int tickCounter;
	/** The copy of the dimension the player just arrived in; kept briefly so the view can bridge the empty new level. */
	private static Remote bridge;
	private static long bridgeSince;
	private static ClientLevel running;

	/** The copy that stands in for the just-arrived dimension, or null. */
	public static ClientLevel bridge() {
		syncMain();
		if (bridge != null && System.nanoTime() - bridgeSince > 12_000_000_000L) {
			releaseBridge("expired");
		}
		return bridge == null ? null : bridge.level;
	}

	private static void releaseBridge(String reason) {
		Remote b = bridge;
		bridge = null;
		if (b != null) {
			dispose(b, "bridge " + reason);
		}
	}

	private RemoteWorlds() {
	}

	// ---- queries ----

	/**
	 * The copy of {@code dimension}, or null when there is none or it has no chunk yet. Never returns the
	 * player's own level (use {@link PortalWorlds#get} for that).
	 */
	public static ClientLevel get(ResourceKey<Level> dimension) {
		syncMain();
		Remote r = WORLDS.get(dimension);
		return r != null && !r.chunks.isEmpty() ? r.level : null;
	}

	/** The copy of a far part of the player's own dimension that has this exit, or null. */
	private static Remote farRemote(PortalPlane exit) {
		long chunk = RemoteRegion.pack(BlockPos.containing(exit.center()).getX() >> 4, BlockPos.containing(exit.center()).getZ() >> 4);
		for (Remote r : WORLDS.values()) {
			if (RemoteKey.isFar(r.name) && r.dimension.equals(exit.dimension()) && r.chunks.contains(chunk)) {
				return r;
			}
		}
		return null;
	}

	/**
	 * What to show of the player's own dimension behind a portal whose exit is too far away: a copy, or null when the real one will do. The
	 * server decides whether there is a copy. As long as the real one shows something, the copy waits until its chunks have come.
	 */
	public static ClientLevel far(PortalPlane exit) {
		if (WORLDS.isEmpty() || !syncMain()) {
			return null;
		}
		Remote r = farRemote(exit);
		if (r == null) {
			return null;
		}
		BlockPos at = BlockPos.containing(exit.center());
		// (ClientLevel.hasChunk always says yes)
		boolean loaded = mainLevel != null && mainLevel.getChunkSource().hasChunk(at.getX() >> 4, at.getZ() >> 4);
		return !loaded || System.nanoTime() - r.lastChunkAt > FAR_SETTLED_NANOS ? r.level : null;
	}

	/**
	 * The player comes out of a far exit of its own dimension in this moment. The server's chunks take a while: until then the real level
	 * gets those of the copy (or the player would sink into the ground), and the copy stands in as the view until the terrain is built.
	 *
	 * @return false when there is no copy: nothing to stand in
	 */
	public static boolean arriveFar(PortalPlane exit) {
		if (WORLDS.isEmpty() || !syncMain()) {
			return false;
		}
		Remote r = farRemote(exit);
		if (r == null) {
			return false;
		}
		releaseBridge("replaced");
		WORLDS.remove(r.name);
		bridge = r;
		bridgeSince = System.nanoTime();
		BlockPos at = BlockPos.containing(exit.center());
		handOver = new HandOver(r, at.getX() >> 4, at.getZ() >> 4);
		mainLevel.getChunkSource().updateViewCenter(handOver.x, handOver.z);
		long t0 = System.nanoTime();
		int n = handOver.run(HAND_OVER_AT_ONCE);
		RenderingPortalMod.LOGGER.info("[remote] {} stands in for the real terrain: {} chunks handed over in {} ms", r.name.identifier(), n, (System.nanoTime() - t0) / 1_000_000L);
		return true;
	}

	/** The player went on to another exit: does the copy that stands in show that too? */
	public static boolean bridgeShows(PortalPlane exit) {
		BlockPos at = BlockPos.containing(exit.center());
		return bridge != null && bridge.dimension.equals(exit.dimension()) && bridge.chunks.contains(RemoteRegion.pack(at.getX() >> 4, at.getZ() >> 4));
	}

	private static final long FAR_SETTLED_NANOS = 500_000_000L;
	private static final int HAND_OVER_AT_ONCE = 25;
	private static final int HAND_OVER_PER_TICK = 8;
	private static HandOver handOver;

	/** Puts the chunks of a copy into the real level, those next to the exit first, where the server has not sent its own yet. */
	private static final class HandOver {
		final Remote from;
		final int x;
		final int z;
		private final java.util.ArrayDeque<Long> left = new java.util.ArrayDeque<>();

		HandOver(Remote from, int x, int z) {
			this.from = from;
			this.x = x;
			this.z = z;
			int distance = Minecraft.getInstance().options.getEffectiveRenderDistance();
			List<Long> all = new ArrayList<>(from.chunks);
			// only what the server will send as well: it is the server that tells the client when to forget a chunk
			all.removeIf(c -> !net.minecraft.server.level.ChunkTrackingView.isInViewDistance(x, z, distance, RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c)));
			all.sort(java.util.Comparator.comparingInt(c -> {
				int dx = RemoteRegion.unpackX(c) - x;
				int dz = RemoteRegion.unpackZ(c) - z;
				return dx * dx + dz * dz;
			}));
			this.left.addAll(all);
		}

		int run(int max) {
			ClientPacketListener conn = Minecraft.getInstance().getConnection();
			int n = 0;
			while (n < max && conn != null && !this.left.isEmpty()) {
				long c = this.left.poll();
				int cx = RemoteRegion.unpackX(c);
				int cz = RemoteRegion.unpackZ(c);
				var chunk = this.from.level.getChunkSource().getChunk(cx, cz, false);
				if (chunk == null || mainLevel.getChunkSource().hasChunk(cx, cz)) {
					continue;
				}
				conn.handleLevelChunkWithLight(new net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket(chunk, this.from.level.getLightEngine(), null, null));
				n++;
			}
			return n;
		}
	}

	/** True when {@code level} is one of the copies (not a real level). */
	public static boolean isCopy(ClientLevel level) {
		for (Remote r : WORLDS.values()) {
			if (r.level == level) {
				return true;
			}
		}
		return bridge != null && bridge.level == level;
	}

	/** The copy whose packets or queued light are being worked on right now, or null. */
	public static ClientLevel running() {
		return running;
	}

	/** Runs queued light work of a copy with the connection's level swapped for it (the work writes into the connection's level). */
	public static void pollLight(ClientLevel copy) {
		for (Remote r : WORLDS.values()) {
			if (r.level == copy) {
				run(r, conn -> copy.pollLightUpdates());
				return;
			}
		}
		if (bridge != null && bridge.level == copy) {
			run(bridge, conn -> copy.pollLightUpdates());
		}
	}

	/** The real level the copies belong to (null when there is none). */
	public static ClientLevel realLevel() {
		return mainLevel;
	}

	/** Number of chunks the copy of {@code dimension} has (0 when there is none). */
	public static int chunkCount(ResourceKey<Level> dimension) {
		Remote r = WORLDS.get(dimension);
		return r == null ? 0 : r.chunks.size();
	}

	/** Dimensions that have a copy right now. */
	public static List<ResourceKey<Level>> dimensions() {
		return new ArrayList<>(WORLDS.keySet());
	}

	static Map<ResourceKey<Level>, Remote> all() {
		return WORLDS;
	}

	// ---- packets (client thread) ----

	static void onOpen(RemotePayloads.Open p) {
		if (!syncMain()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level.dimension().equals(p.dimension()) || RemoteKey.isFar(p.dimension()) && !mc.level.dimension().equals(RemoteKey.dimension(p.dimension()))) {
			return;
		}
		Remote existing = WORLDS.get(p.dimension());
		if (existing != null) {
			refreshTime(existing, p);
			return;
		}
		try {
			Remote r = create(mc, p);
			WORLDS.put(p.dimension(), r);
			RemoteDiagnostics.opened(r);
			RenderingPortalMod.LOGGER.info("[remote] open {} (copies now: {})", p.dimension().identifier(), WORLDS.size());
		} catch (RuntimeException | LinkageError e) {
			RenderingPortalMod.LOGGER.error("[remote] could not create a copy of {}", p.dimension().identifier(), e);
		}
	}

	static void onChunk(RemotePayloads.Chunk p) {
		Remote r = remoteFor(p.dimension());
		if (r == null) {
			return;
		}
		run(r, conn -> conn.handleLevelChunkWithLight(p.packet()));
		int x = chunkX(p.packet());
		int z = chunkZ(p.packet());
		if (r.level.getChunkSource().hasChunk(x, z)) {
			r.chunks.add(RemoteRegion.pack(x, z));
			r.lastChunkAt = System.nanoTime();
			r.received++;
		} else {
			// outside the copy's storage square: the server keeps inside it, so this should not happen
			RenderingPortalMod.LOGGER.warn("[remote] chunk {},{} of {} did not fit", x, z, r.dimension.identifier());
		}
	}

	static void onForget(RemotePayloads.Forget p) {
		Remote r = remoteFor(p.dimension());
		if (r == null) {
			return;
		}
		run(r, conn -> conn.handleForgetLevelChunk(new net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket(
				new net.minecraft.world.level.ChunkPos(p.chunkX(), p.chunkZ()))));
		r.chunks.remove(RemoteRegion.pack(p.chunkX(), p.chunkZ()));
		r.forgotten++;
	}

	static void onBlock(RemotePayloads.Block p) {
		Remote r = remoteFor(p.dimension());
		if (r == null) {
			return;
		}
		run(r, conn -> conn.handleBlockUpdate(p.packet()));
		r.blockUpdates++;
		RemoteDiagnostics.blockApplied(r, p.packet().getPos());
	}

	static void onLight(RemotePayloads.Light p) {
		Remote r = remoteFor(p.dimension());
		if (r == null) {
			return;
		}
		run(r, conn -> conn.handleLightUpdatePacket(p.packet()));
		r.lightUpdates++;
	}

	static void onEntities(RemotePayloads.Entities p) {
		Remote r = remoteFor(p.dimension());
		if (r == null) {
			return;
		}
		run(r, conn -> {
			for (var packet : p.packets()) {
				if (packet instanceof net.minecraft.network.protocol.game.ClientboundAddEntityPacket add) {
					conn.handleAddEntity(add);
					r.entityAdds++;
				} else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket data) {
					conn.handleSetEntityData(data);
					r.entityDatas++;
				} else if (packet instanceof net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket tp) {
					conn.handleTeleportEntity(tp);
					r.entityMoves++;
				} else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket eq) {
					conn.handleSetEquipment(eq);
				} else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetPassengersPacket pass) {
					conn.handleSetEntityPassengersPacket(pass);
				} else if (packet instanceof net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket rem) {
					conn.handleRemoveEntities(rem);
				} else if (packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket be) {
					// the vanilla handler looks the block entity up in Minecraft.level (not the connection's level): swap it too
					Minecraft mc = Minecraft.getInstance();
					ClientLevel savedLevel = mc.level;
					mc.level = r.level;
					try {
						conn.handleBlockEntityData(be);
					} finally {
						mc.level = savedLevel;
					}
					r.blockEntityPackets++;
					RenderingPortalMod.LOGGER.info("[remote] block entity data at {}: {}", be.getPos(), be.getTag());
					//? if <26.1 {
					if (r.level.getBlockEntity(be.getPos()) instanceof net.minecraft.world.level.block.entity.SignBlockEntity sign) {
						RenderingPortalMod.LOGGER.info("[remote] sign at {} in the copy now reads '{}'", be.getPos(), sign.getFrontText().getMessage(0, false).getString());
					}
					//?}
				}
				r.entityPackets++;
			}
		});
		if (p.packets().stream().anyMatch(x -> x instanceof net.minecraft.network.protocol.game.ClientboundAddEntityPacket)) {
			Map<String, Integer> kinds = new java.util.TreeMap<>();
			for (var e : r.level.entitiesForRendering()) {
				kinds.merge(e.getType().builtInRegistryHolder().key().identifier().getPath(), 1, Integer::sum);
			}
			RenderingPortalMod.LOGGER.info("[remote] entities in the copy of {}: {}", r.dimension.identifier(), kinds);
		}
	}

	/** Number of entities in the copy of {@code dimension} (0 when there is none). */
	public static int entityCount(ResourceKey<Level> dimension) {
		Remote r = WORLDS.get(dimension);
		if (r == null) {
			return 0;
		}
		int n = 0;
		for (var ignored : r.level.entitiesForRendering()) {
			n++;
		}
		return n;
	}

	static void onClose(RemotePayloads.Close p) {
		syncMain();
		Remote r = WORLDS.remove(p.dimension());
		if (r != null) {
			dispose(r, "server closed it");
		}
	}

	// ---- life cycle ----

	/** Throws every copy away (disconnect, join, real level changed). */
	static void dropAll(String reason) {
		if (WORLDS.isEmpty()) {
			mainLevel = null;
			return;
		}
		List<Remote> all = new ArrayList<>(WORLDS.values());
		RenderingPortalMod.LOGGER.info("[remote] drop all ({}): copies={} pendingDest={} realDim={}", reason, WORLDS.keySet(),
				com.renderingportal.client.view.PortalViewContext.pendingDestination(),
				Minecraft.getInstance().level == null ? null : Minecraft.getInstance().level.dimension());
		WORLDS.clear();
		Minecraft mcNow = Minecraft.getInstance();
		ResourceKey<Level> arrived = "the real level changed".equals(reason) && mcNow.level != null
				&& mcNow.level.dimension().equals(com.renderingportal.client.view.PortalViewContext.pendingDestination())
				? mcNow.level.dimension() : null;
		releaseBridge("replaced");
		for (Remote r : all) {
			if (arrived != null && r.name.equals(arrived) && !r.chunks.isEmpty() && bridge == null) {
				bridge = r;
				bridgeSince = System.nanoTime();
				RenderingPortalMod.LOGGER.info("[remote] keep {} as a bridge until the real level has its chunks", r.dimension.identifier());
				continue;
			}
			dispose(r, reason);
		}
		mainLevel = null;
	}

	/** Called every client tick: finishes queued light work of the copies. */
	static void tick() {
		tickCounter++;
		syncMain();
		if (bridge != null && Minecraft.getInstance().level == null) {
			releaseBridge("no level");
		}
		bridge();
		if (handOver != null && (handOver.from != bridge || handOver.run(HAND_OVER_PER_TICK) == 0)) {
			handOver = null;
		}
		for (Remote r : WORLDS.values()) {
			if (RemoteKey.isFar(r.name)) {
				sameWeather(r.level);
			}
			// the queued light tasks read the connection's level when they run, so swap it in
			run(r, conn -> {
				r.level.pollLightUpdates();
				r.level.pollLightUpdates();
				r.level.tickEntities();
			});
		}
		if (bridge != null) {
			Remote b = bridge;
			run(b, conn -> {
				b.level.pollLightUpdates();
				b.level.pollLightUpdates();
			});
		}
		RemoteDiagnostics.tick(tickCounter);
	}

	/** The same dimension has the same time and rain there as here. */
	private static void sameWeather(ClientLevel far) {
		far.setRainLevel(mainLevel.getRainLevel(1.0f));
		far.setThunderLevel(mainLevel.getThunderLevel(1.0f));
		//? if >=26.1 {
		/*far.setTimeFromServer(mainLevel.getGameTime());
		*///?} else {
		far.setTimeFromServer(mainLevel.getGameTime(), mainLevel.getDayTime(), false);
		//?}
	}

	/** Checks that the real level is still the one the copies were made for; drops them if not. */
	private static boolean syncMain() {
		ClientLevel current = Minecraft.getInstance().level;
		if (current == null) {
			dropAll("no level");
			return false;
		}
		if (current != mainLevel && isCopy(current)) {
			return true; // a view is being drawn: Minecraft's level is swapped for the copy it shows, the real one has not changed
		}
		if (current != mainLevel) {
			handOver = null;
			if (bridge != null && RemoteKey.isFar(bridge.name)) {
				releaseBridge("the player went on");
			}
			if (!WORLDS.isEmpty()) {
				dropAll("the real level changed");
			}
			mainLevel = current;
		}
		return true;
	}

	private static Remote remoteFor(ResourceKey<Level> dimension) {
		if (!syncMain()) {
			return null;
		}
		return WORLDS.get(dimension);
	}

	private static void dispose(Remote r, String reason) {
		RenderingPortalMod.LOGGER.info("[remote] drop {} ({} chunks; received {} forgotten {} blocks {} light {}; {})",
				r.name.identifier(), r.chunks.size(), r.received, r.forgotten, r.blockUpdates, r.lightUpdates, reason);
		RemoteDiagnostics.dropped(r);
		// Portal block entities in the copy's chunks registered themselves in PortalRegistry, a weak map whose values
		// (those block entities) point back at the level: they would keep the dropped level alive forever.
		for (var portal : com.renderingportal.portal.PortalRegistry.all(r.level)) {
			com.renderingportal.portal.PortalRegistry.remove(r.level, portal);
		}
		try {
			r.level.close();
		} catch (Exception e) {
			RenderingPortalMod.LOGGER.warn("[remote] closing {} failed", r.dimension.identifier(), e);
		}
	}

	private static Remote create(Minecraft mc, RemotePayloads.Open p) {
		ClientLevel main = mc.level;
		ClientPacketListener conn = mc.getConnection();
		Holder<DimensionType> type = conn.registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE)
				.getOrThrow(ResourceKey.create(Registries.DIMENSION_TYPE, p.dimensionType()));
		// "flat" matters for the look: in a normal world the fog and sky turn black near the bottom of the world, in a flat one they do not
		ClientLevel.ClientLevelData data = new ClientLevel.ClientLevelData(main.getDifficulty(), main.getLevelData().isHardcore(), p.flat());
		data.setGameTime(p.gameTime());
		//? if >=26.1 {
		/*ClientLevel level = new ClientLevel(conn, data, RemoteKey.dimension(p.dimension()), type, VIEW_RADIUS, main.getServerSimulationDistance(),
				mc.levelExtractor, p.seaLevel());
		*///?} else {
		data.setDayTime(p.dayTime());
		ClientLevel level = new ClientLevel(conn, data, RemoteKey.dimension(p.dimension()), type, VIEW_RADIUS, main.getServerSimulationDistance(),
				mc.levelRenderer, main.isDebug(), p.biomeSeed(), p.seaLevel());
		//?}
		level.getChunkSource().updateViewCenter(p.centerChunkX(), p.centerChunkZ());
		//? if >=26.1 {
		/*applyClocks(level, p);
		*///?}
		Remote r = new Remote(p.dimension(), level, p.centerChunkX(), p.centerChunkZ());
		r.openedTick = tickCounter;
		return r;
	}

	private static int chunkX(net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket packet) {
		//? if >=26.1 {
		/*return packet.x();
		*///?} else {
		return packet.getX();
		//?}
	}

	private static int chunkZ(net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket packet) {
		//? if >=26.1 {
		/*return packet.z();
		*///?} else {
		return packet.getZ();
		//?}
	}

	//? if >=26.1 {
	/*// The server's world clocks (the sky of the copy follows the time of day of its own dimension).
	private static void applyClocks(ClientLevel level, RemotePayloads.Open p) {
		if (p.clocks().length == 0) {
			return;
		}
		try {
			net.minecraft.network.RegistryFriendlyByteBuf buf = new net.minecraft.network.RegistryFriendlyByteBuf(
					io.netty.buffer.Unpooled.wrappedBuffer(p.clocks()), Minecraft.getInstance().getConnection().registryAccess());
			var packet = net.minecraft.network.protocol.game.ClientboundSetTimePacket.STREAM_CODEC.decode(buf);
			level.clockManager().handleUpdates(packet.gameTime(), packet.clockUpdates());
		} catch (RuntimeException e) {
			RenderingPortalMod.LOGGER.warn("[remote] could not apply the world clocks of {}", p.dimension().identifier(), e);
		}
	}
	*///?}

	private static void refreshTime(Remote r, RemotePayloads.Open p) {
		//? if >=26.1 {
		/*r.level.setTimeFromServer(p.gameTime());
		applyClocks(r.level, p);
		*///?} else {
		r.level.setTimeFromServer(p.gameTime(), p.dayTime(), false);
		//?}
	}

	/** Runs {@code action} with the connection's level swapped for the copy and the dirty marking muted. */
	private static void run(Remote r, java.util.function.Consumer<ClientPacketListener> action) {
		ClientPacketListener conn = Minecraft.getInstance().getConnection();
		if (conn == null) {
			return;
		}
		ClientPacketListenerAccessor acc = (ClientPacketListenerAccessor) conn;
		ClientLevel original = acc.renderingportal$getLevel();
		acc.renderingportal$setLevel(r.level);
		ClientLevel outer = running;
		running = r.level;
		RemoteGuard.enter();
		try {
			action.accept(conn);
		} catch (RuntimeException e) {
			RenderingPortalMod.LOGGER.error("[remote] handling a packet for {} failed", r.dimension.identifier(), e);
		} finally {
			RemoteGuard.exit();
			running = outer;
			acc.renderingportal$setLevel(original);
		}
	}
}
