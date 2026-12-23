package com.renderingportal.client.view;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * For other mods' render hooks: tells which world is being drawn right now.
 *
 * <p>Fabric's render events (LevelRenderEvents on 26.x, WorldRenderEvents on 1.21.11) are fired for every portal
 * view with that view's own camera, matrices and submit collector, exactly as for the main view. While a view is
 * drawn, {@code Minecraft.level} is switched to the world the view shows (the switch is undone when the view is
 * done), so a hook that looks at {@code Minecraft.level} sees the right dimension on its own. Use
 * {@link #currentLevel()} or {@link #inPortalView()} when a hook needs to know more (for example to skip work that
 * belongs to the player's own view).
 *
 * <p>{@code Minecraft.level} is the view's world while a view is drawn; switch that off with {@code -Drenderingportal.view.swapLevel=false}.
 */
public final class PortalViewContext {
	/** Dev only: -Drenderingportal.debugPanes=true logs one line per frame about every pane. */
	public static final boolean DEBUG_NODEPTH = "true".equals(System.getProperty("renderingportal.debugNoDepth"));
	public static final boolean DEBUG_PANES = "true".equals(System.getProperty("renderingportal.debugPanes"));
	/** One line in the log at the end of each crossing: what the copy waited for. */
	private static final boolean DEBUG_CROSSING = "true".equals(System.getProperty("renderingportal.debugCrossing"));

	private static final boolean SWAP = !"false".equals(System.getProperty("renderingportal.view.swapLevel"));
	private static ClientLevel viewLevel;
	private static ClientLevel mainLevel;
	private static boolean swapped;
	private static int depth;

	// ---- a crossing to another dimension that the server has not answered yet ----

	private static final long PENDING_MAX_NANOS = 5_000_000_000L;
	private static final long BRIDGE_MAX_NANOS = 10_000_000_000L;
	/** The copy stands in until this part of the terrain it shows is there in the real world too, but not longer than the time below. */
	private static final float TERRAIN_ENOUGH = 0.97f;
	private static final long TERRAIN_MAX_NANOS = 4_000_000_000L;
	private static float terrainReady;
	private static java.util.UUID pendingPortal;
	private static int pendingSide;
	private static ClientLevel pendingLevel;
	private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> pendingDest;
	private static long pendingSince;
	private static boolean pendingSwitched;
	private static int framesSinceSwitch;
	private static Object pendingData;
	private static com.renderingportal.api.PortalTransformation pendingTransformation;
	private static net.minecraft.client.player.LocalPlayer pendingPlayer;
	/** Where the player was in the last frame of the old world, and one tick before (Minecraft takes it off its vehicle, and moves it, before the new one exists). */
	private static net.minecraft.world.phys.Vec3 pendingPos;
	private static net.minecraft.world.phys.Vec3 pendingOldPos;
	private static com.renderingportal.api.PortalPlane pendingEntrance;
	private static com.renderingportal.api.PortalPlane pendingExit;
	private static boolean pendingTouched;
	/** To a far part of the player's own dimension: the player is there already, only the terrain is not. */
	private static boolean pendingFar;

	private static void notePlayer() {
		if (pendingPlayer != null) {
			pendingPos = pendingPlayer.position();
			pendingOldPos = new net.minecraft.world.phys.Vec3(pendingPlayer.xo, pendingPlayer.yo, pendingPlayer.zo);
		}
	}

	/** What the portal renderer does about a crossing in progress. */
	public enum Crossing {
		NONE,
		/** The server has not answered yet: the camera may have passed the portal while the world is still the old one. */
		PENDING,
		/** The new world has arrived but is still empty: the copy of it that was behind the portal stands in. */
		BRIDGE
	}

	private PortalViewContext() {
	}

	/**
	 * Called when the player's vehicle has been sent through a portal into another dimension. Until the server's answer
	 * (the new level) arrives, the portal views keep showing the destination, also when the camera has already passed
	 * the portal plane, so the old world never shows up behind the portal. After the answer, the copy of the destination
	 * stands in until the real chunks have arrived.
	 *
	 * @param approachSide +1 or -1: the side of the entrance plane the entity came from
	 * @param transformation from the entrance to the exit
	 * @param touched see {@link com.renderingportal.portal.PortalTouch}
	 */
	public static void markPendingCrossing(com.renderingportal.api.PortalInfo entrance, com.renderingportal.api.PortalPlane exit, int approachSide,
			net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> destination,
			com.renderingportal.api.PortalTransformation transformation, boolean touched) {
		pendingTouched = touched;
		pendingFar = false;
		pendingPortal = entrance.id();
		pendingEntrance = entrance;
		pendingExit = exit;
		pendingTransformation = transformation;
		pendingPlayer = Minecraft.getInstance().player;
		notePlayer();
		pendingSide = approachSide;
		pendingLevel = Minecraft.getInstance().level;
		pendingDest = destination;
		pendingSince = System.nanoTime();
		pendingSwitched = false;
		framesSinceSwitch = 0;
		pendingData = null;
	}

	/**
	 * The player has come out in a far part of its own dimension: after {@link #markPendingCrossing} there is no answer to wait for, the
	 * copy of that part stands in at once.
	 */
	public static void markFarArrival() {
		pendingFar = true;
		pendingLevel = null;
		pendingPlayer = null;
	}

	/** The player has gone through another portal. If the copy that stands in does not show that place, there is nothing to stand in. */
	public static void wentOnTo(com.renderingportal.api.PortalPlane exit) {
		if (pendingPortal != null && pendingSwitched && !com.renderingportal.client.world.RemoteWorlds.bridgeShows(exit)) {
			clearPending();
		}
	}

	/** True from the moment the player went into a portal to this other dimension until the new world has taken over. */
	public static boolean isCrossingTo(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
		return pendingPortal != null && !pendingFar && dimension.equals(pendingDest) && System.nanoTime() - pendingSince <= PENDING_MAX_NANOS;
	}

	/**
	 * Called right after the client has made its new player for the destination. That player stands at 0, 0, 0 until the server's position
	 * packet has been handled; a frame drawn in between would show the world from there. The old player kept moving in the old world while
	 * we waited, so the new one is put where that is on the other side of the portal.
	 */
	public static void placeNewPlayer(net.minecraft.client.player.LocalPlayer player) {
		net.minecraft.client.player.LocalPlayer old = pendingPlayer;
		if (pendingPortal == null || old == null || player == null || player == old || pendingTransformation == null
				|| !player.level().dimension().equals(pendingDest) || System.nanoTime() - pendingSince > PENDING_MAX_NANOS) {
			return;
		}
		var look = pendingTransformation.look(old.getYRot(), old.getXRot());
		net.minecraft.world.phys.Vec3 at = pendingTransformation.point(pendingPos);
		if (!PortalGhosts.heldVehicle()) {
			// on foot: where the server puts them, see PortalPlacement
			var box = old.getBoundingBox();
			net.minecraft.world.phys.Vec3 offset = box.getCenter().subtract(old.position());
			at = com.renderingportal.portal.PortalPlacement.center(pendingEntrance, pendingExit, pendingTransformation, pendingPos.add(offset),
					new net.minecraft.world.phys.Vec3(box.getXsize(), box.getYsize(), box.getZsize()), pendingTouched).subtract(offset);
		}
		player.snapTo(at, look.yaw(), look.pitch());
		player.setYHeadRot(look.yaw());
		net.minecraft.world.phys.Vec3 before = at.add(pendingTransformation.vector(pendingOldPos.subtract(pendingPos)));
		player.xo = player.xOld = before.x;
		player.yo = player.yOld = before.y;
		player.zo = player.zOld = before.z;
		carryHands(old, player, look.yaw());
		// a rider: the server took it off its vehicle first, its position packet tells where it got off (up to a block higher)
		placed = player;
		placedRiding = PortalGhosts.heldVehicle();
		//? if <26.1 {
		// the light map is only worked out once per tick: until then the hand would be lit by the colours of the old world
		Minecraft.getInstance().gameRenderer.lightTexture().tick();
		//?}
		pendingPlayer = null;
		if (DEBUG_PANES) {
			com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] new player placed at {} (was {} in the old world)", player.position(), pendingPos);
		}
	}

	/** The player placed by {@link #placeNewPlayer} whose first position packet has not come yet. */
	private static net.minecraft.client.player.LocalPlayer placed;
	private static boolean placedRiding;
	private static double[] beforeServer;

	/** The hands go on as they were: what they hold, how far they are raised, how far they lag behind the look. */
	private static void carryHands(net.minecraft.client.player.LocalPlayer old, net.minecraft.client.player.LocalPlayer player, float yaw) {
		player.getInventory().replaceWith(old.getInventory());
		var oldHand = (com.renderingportal.mixin.client.PlayerHandAccess) old;
		((com.renderingportal.mixin.client.PlayerHandAccess) player).renderingportal$setLastItemInMainHand(oldHand.renderingportal$getLastItemInMainHand());
		var oldTicks = (com.renderingportal.mixin.client.LivingHandAccess) old;
		var ticks = (com.renderingportal.mixin.client.LivingHandAccess) player;
		ticks.renderingportal$setAttackStrengthTicker(oldTicks.renderingportal$getAttackStrengthTicker());
		ticks.renderingportal$setItemSwapTicker(oldTicks.renderingportal$getItemSwapTicker());
		float turn = yaw - old.getYRot();
		player.xBob = old.xBob;
		player.xBobO = old.xBobO;
		player.yBob = old.yBob + turn;
		player.yBobO = old.yBobO + turn;
		//? if >=26.1 {
		/*var from = (com.renderingportal.mixin.client.view26.FirstPersonHandsAccess) old.firstPersonHandsAndItems();
		var to = (com.renderingportal.mixin.client.view26.FirstPersonHandsAccess) player.firstPersonHandsAndItems();
		to.renderingportal$setMainHandItem(from.renderingportal$getMainHandItem());
		to.renderingportal$setOffHandItem(from.renderingportal$getOffHandItem());
		to.renderingportal$setMainHandHeight(from.renderingportal$getMainHandHeight());
		to.renderingportal$setOMainHandHeight(from.renderingportal$getOMainHandHeight());
		to.renderingportal$setOffHandHeight(from.renderingportal$getOffHandHeight());
		to.renderingportal$setOOffHandHeight(from.renderingportal$getOOffHandHeight());
		*///?}
	}

	/** The server's position packet is about to be handled. */
	public static void beforeServerPlace() {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.isSameThread()) {
			return; // the network thread only hands the packet over
		}
		net.minecraft.client.player.LocalPlayer p = mc.player;
		beforeServer = p != null && p == placed && !p.isPassenger()
				? new double[]{p.getX(), p.getY(), p.getZ(), p.xo, p.yo, p.zo, p.getYRot() - p.yBob, p.getYRot() - p.yBobO} : null;
	}

	/** ... and has been answered: the server knows its own position is confirmed, the rider stays in its seat. */
	public static void afterServerPlace() {
		double[] b = beforeServer;
		net.minecraft.client.player.LocalPlayer p = placed;
		beforeServer = null;
		placed = null;
		if (b == null || p == null) {
			return;
		}
		// the same direction may come as another number (-90, 270): the hand must not swing round for it
		p.yBob = p.getYRot() - (float) b[6];
		p.yBobO = p.getYRot() - (float) b[7];
		if (!placedRiding || p.position().distanceToSqr(b[0], b[1], b[2]) > 16.0) {
			return; // somewhere else entirely: the server means it
		}
		if (DEBUG_PANES) {
			com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] rider keeps its seat: server {} kept ({}, {}, {})", p.position(), b[0], b[1], b[2]);
		}
		p.setPos(b[0], b[1], b[2]);
		p.xo = p.xOld = b[3];
		p.yo = p.yOld = b[4];
		p.zo = p.zOld = b[5];
	}

	/** The level to read the light of the own player from while the new level is still empty, or null (its own). */
	public static net.minecraft.world.level.Level arrivalLight(net.minecraft.world.entity.Entity e) {
		Minecraft mc = Minecraft.getInstance();
		if (pendingPortal == null || e != mc.player || mc.level == null || mc.level == pendingLevel || e.level() != mc.level) {
			return null;
		}
		net.minecraft.client.multiplayer.ClientLevel copy = com.renderingportal.client.world.PortalWorlds.bridge();
		return copy != null && copy.dimension().equals(mc.level.dimension()) ? copy : null;
	}

	/** After the copy of the new world has been drawn: looks how far the real one is. */
	public static void noteBridgeDrawn(net.minecraft.client.renderer.LevelRenderer copy, net.minecraft.client.renderer.LevelRenderer real) {
		if (System.nanoTime() - switchedAt > 300_000_000L) {
			terrainReady = ArrivalTerrain.ready(copy, real);
		}
	}

	/** For the test script: what the copy that stands in is still waiting for, or "none" when it does not stand in. */
	public static String bridgeState(Minecraft mc) {
		return pendingPortal == null || !pendingSwitched ? "none" : String.format(java.util.Locale.ROOT, "%dms,terrain=%.2f,settled=%b,chunks=%d,vehicle=%b,others=%b",
				(System.nanoTime() - switchedAt) / 1_000_000L, terrainReady, ArrivalTerrain.settled(), mc.level.getChunkSource().getLoadedChunksCount(),
				PortalGhosts.waitingForVehicle(mc), BridgeOthers.waiting());
	}

	/** Once per frame: which phase of a crossing the portal renderer is in. */
	public static Crossing crossingPhase(Minecraft mc) {
		if (pendingPortal == null) {
			return Crossing.NONE;
		}
		long elapsed = System.nanoTime() - pendingSince;
		if (mc.level == null) {
			// the level is being replaced: keep waiting
			return Crossing.NONE;
		}
		if (!pendingSwitched && mc.level == pendingLevel && elapsed > PENDING_MAX_NANOS) {
			clearPending();
			return Crossing.NONE;
		}
		if (!pendingSwitched && mc.level != pendingLevel) {
			pendingSwitched = true;
			framesSinceSwitch = 0;
			switchedAt = System.nanoTime();
			terrainReady = 0.0f;
			ArrivalTerrain.begin();
		}
		if (!pendingSwitched) {
			notePlayer();
			return Crossing.PENDING;
		}
		framesSinceSwitch++;
		boolean enough = framesSinceSwitch >= 8 && mc.level.getChunkSource().getLoadedChunksCount() >= 30
				&& (!PortalGhosts.waitingForVehicle(mc) || elapsed > 3_000_000_000L)
				// the new level has not compiled its sections yet, so the real vehicle would not be drawn: keep the copy a little longer
				&& System.nanoTime() - switchedAt > 700_000_000L
				&& (!BridgeOthers.waiting() || System.nanoTime() - switchedAt > 1_500_000_000L)
				// or there would be nothing but fog until the terrain is built
				&& (terrainReady >= TERRAIN_ENOUGH || System.nanoTime() - switchedAt > TERRAIN_MAX_NANOS);
		if (enough || elapsed > BRIDGE_MAX_NANOS || !mc.level.dimension().equals(pendingDest)) {
			if (DEBUG_PANES || DEBUG_CROSSING) {
				com.renderingportal.RenderingPortalMod.LOGGER.info("[portal-crossing] over: enough={} elapsedMs={} frames={} {}", enough, elapsed / 1_000_000L, framesSinceSwitch, bridgeState(mc));
			}
			clearPending();
			return Crossing.NONE;
		}
		return Crossing.BRIDGE;
	}

	// ---- the portal the player just came out of ----

	private static final long ARRIVAL_MAX_NANOS = 5_000_000_000L;
	private static final double ARRIVAL_NEAR = 16.0;
	/** How far (blocks) the camera must be past the plate before the plate may be drawn again. */
	private static final double ARRIVAL_CLEAR = 0.5;
	private static java.util.UUID arrivalPortal;
	private static com.renderingportal.api.PortalPlane arrivalPlane;
	private static int arrivalSide;
	private static long arrivalSince;

	/**
	 * Called when the player's vehicle goes through a portal. With a camera behind the vehicle the camera is still in front of the
	 * exit's plate for a few frames, on the side nobody came from: the plate would cover the screen with whatever is behind it (another
	 * dimension that is not loaded yet: one flat colour), although the camera has to look at the world the vehicle is in.
	 *
	 * @param travel the direction of travel after the crossing
	 */
	public static void markArrival(java.util.UUID exitId, com.renderingportal.api.PortalPlane exit, net.minecraft.world.phys.Vec3 travel) {
		arrivalPortal = exitId;
		arrivalPlane = exit;
		arrivalSide = travel.dot(exit.normal()) >= 0.0 ? 1 : -1;
		arrivalSince = System.nanoTime();
	}

	/** True while the plate of this portal must not be drawn because the camera has not followed the player out of it yet. */
	public static boolean hiddenAfterArrival(java.util.UUID portalId, net.minecraft.world.phys.Vec3 camPos) {
		if (arrivalPortal == null || !arrivalPortal.equals(portalId)) {
			return false;
		}
		net.minecraft.world.phys.Vec3 d = camPos.subtract(arrivalPlane.center());
		// not in the very frame the camera passes the plate: a plate that touches the camera is drawn whatever the camera looks at, and for
		// that one frame it would cover the screen with the world the player just left
		boolean followed = d.length() < ARRIVAL_NEAR && d.dot(arrivalPlane.normal()) * arrivalSide > ARRIVAL_CLEAR;
		if (followed || System.nanoTime() - arrivalSince > ARRIVAL_MAX_NANOS) {
			arrivalPortal = null;
			arrivalPlane = null;
			return false;
		}
		return true;
	}

	private static long switchedAt;

	private static void clearPending() {
		PortalGhosts.clearHeld();
		pendingPortal = null;
		pendingLevel = null;
		pendingData = null;
		pendingTransformation = null;
		pendingPlayer = null;
		placed = null;
		pendingSwitched = false;
	}

	/** The destination dimension of the crossing in progress. */
	public static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> pendingDestination() {
		return pendingDest;
	}

	/** The entrance of the crossing in progress, or {@code null}. */
	public static java.util.UUID pendingPortal() {
		return pendingPortal;
	}

	/** +1 or -1: the side of the entrance plane the pending crossing started from. */
	public static int pendingSide() {
		return pendingSide;
	}

	/** The portal data of the entrance, remembered by the renderer while it is known. */
	public static Object pendingData() {
		return pendingData;
	}

	public static void rememberPendingData(Object data) {
		pendingData = data;
	}

	/** True while a portal view (not the main view) is being extracted or rendered. */
	public static boolean inPortalView() {
		return depth > 0;
	}

	/** The world a portal view shows, or {@code null} while the main view is drawn. */
	public static ClientLevel viewLevel() {
		return depth > 0 ? viewLevel : null;
	}

	/** The world being drawn: the view's world inside a portal view, the player's world otherwise. */
	public static ClientLevel currentLevel() {
		return depth > 0 && viewLevel != null ? viewLevel : Minecraft.getInstance().level;
	}

	/** The portal of the crossing that is going on, or {@code null}. */
	static com.renderingportal.api.PortalTransformation crossingTransformation() {
		return pendingTransformation;
	}

	/** The player's own world (the same as {@code Minecraft.level} outside a portal view). */
	public static ClientLevel playerLevel() {
		return depth > 0 && mainLevel != null ? mainLevel : Minecraft.getInstance().level;
	}

	/** True when the world being drawn is not the player's own world. */
	public static boolean drawingOtherWorld() {
		return depth > 0 && viewLevel != null && viewLevel != mainLevel;
	}

	/** Internal: a view of {@code level} starts. */
	public static void begin(ClientLevel level) {
		if (depth == 0) {
			Minecraft mc = Minecraft.getInstance();
			mainLevel = mc.level;
			viewLevel = level;
			if (SWAP && level != mainLevel) {
				mc.level = level;
				swapped = true;
			}
		}
		depth++;
	}

	/** Internal: the view ends (always call it in a finally). */
	public static void end() {
		if (depth > 0 && --depth == 0) {
			restore();
		}
	}

	/** Internal: back to the main view whatever happened. */
	public static void reset() {
		depth = 0;
		restore();
	}

	/** True when the block the player looks at is a portal block and the player rides something (the selection box would float around the head of the rider approaching the gate). */
	public static boolean hidesBlockOutline(Minecraft mc) {
		if (mc.player == null || mc.level == null || !mc.player.isPassenger()) {
			return false;
		}
		if (!(mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit)) {
			return false;
		}
		net.minecraft.world.level.block.Block block = mc.level.getBlockState(hit.getBlockPos()).getBlock();
		return block instanceof com.renderingportal.block.PortalBlock || block instanceof com.renderingportal.block.PortalSurfaceBlock;
	}

	private static net.minecraft.client.Camera viewCamera;

	/** The camera of the portal view being drawn (for code that asks for "the main camera"), or null. */
	public static net.minecraft.client.Camera viewCamera() {
		return viewCamera;
	}

	public static int viewCameraHits;

	public static void setViewCamera(net.minecraft.client.Camera camera) {
		viewCamera = camera;
	}

	private static void restore() {
		viewCamera = null;
		if (swapped) {
			Minecraft.getInstance().level = mainLevel;
			swapped = false;
		}
		viewLevel = null;
		mainLevel = null;
	}
}
