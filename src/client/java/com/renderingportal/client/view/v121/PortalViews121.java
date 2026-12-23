package com.renderingportal.client.view.v121;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalPlane;
import com.renderingportal.api.PortalTransformation;
import com.renderingportal.client.PortalClientManager;
import com.renderingportal.client.view.DimensionFallback;
import com.renderingportal.client.view.PortalPerfLog;
import com.renderingportal.client.view.PortalViewContext;
import com.renderingportal.client.view.PortalViewSettings;
import com.renderingportal.client.view.ShaderPackState;
import com.renderingportal.client.world.PortalWorlds;
import com.renderingportal.mixin.client.view121.CameraAccess121;
import com.renderingportal.portal.PortalData;
import com.renderingportal.viewmath.ObliqueClip;
import com.renderingportal.viewmath.PaneGeometry;
import com.renderingportal.viewmath.PortalViewMath;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.PerspectiveProjectionMatrixBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * The portal views of Minecraft 1.21.11 (see {@code docs/portal-view-rendering.md}). Same method as on 26.x: one
 * second {@code LevelRenderer} per pane draws the world behind the portal into a texture, with an oblique projection
 * that clips at the exit plane, and the pane pastes that texture over the picture.
 */
public final class PortalViews121 {
	private record SlotKey(ClientLevel level, int index) {
	}

	private static final class FramePane {
		final PortalData portal;
		final PortalPlane exit;
		final ResourceKey<Level> destination;
		ViewSlot121 slot;
		boolean live;
		/** The camera has passed the plate while the server's answer to a crossing is pending: the view fills the screen. */
		boolean fullscreen;
		boolean bridge;
		boolean ghost;
		com.renderingportal.api.PortalTransformation ghostT;
		int forceSide;

		FramePane(PortalData portal, PortalPlane exit) {
			this.portal = portal;
			this.exit = exit;
			this.destination = exit.dimension();
		}
	}

	private static final Map<SlotKey, ViewSlot121> SLOTS = new HashMap<>();
	private static final List<FramePane> PANES = new ArrayList<>();
	private static final PerspectiveProjectionMatrixBuffer[] PROJECTION_BUFFERS = new PerspectiveProjectionMatrixBuffer[16];
	private static Object lastResourceManager;

	private static RenderTarget activeTarget;
	private static GpuBufferSlice pendingOblique;
	private static boolean inView;

	private static long frame;
	private static int consecutiveFailures;
	private static long disabledUntilFrame;
	private static boolean loggedShaderPack;

	public static int statPanes;
	public static int statLiveViews;
	public static long statViewNanos;
	public static long statDrawNanos;
	public static String statLastError = "";

	private PortalViews121() {
	}

	public static RenderTarget activeTarget() {
		return activeTarget;
	}

	private static net.minecraft.client.renderer.LightTexture activeLight;
	private static net.minecraft.client.Camera lightCamera;

	/** The camera the light texture of a view must read its environment from, or null. */
	public static net.minecraft.client.Camera lightCamera() {
		return lightCamera;
	}

	/** The light texture of the view that is being drawn, or null. */
	public static net.minecraft.client.renderer.LightTexture activeLight() {
		return activeLight;
	}

	public static GpuBufferSlice pendingObliqueProjection() {
		return pendingOblique;
	}

	/** Passes a level change of the main renderer on to the other renderers that draw the same level. */
	public static void forward(LevelRenderer source, Consumer<LevelRenderer> action) {
		Minecraft mc = Minecraft.getInstance();
		if (inView || SLOTS.isEmpty() || source != mc.levelRenderer || com.renderingportal.client.world.RemoteGuard.active()) {
			return;
		}
		for (ViewSlot121 slot : SLOTS.values()) {
			if (slot.level == mc.level) {
				action.accept(slot.renderer);
			}
		}
	}

	/** Passes a change of {@code level} (a copy of another dimension) on to the renderers of the views that draw it. */
	public static void forwardTo(ClientLevel level, Consumer<LevelRenderer> action) {
		for (ViewSlot121 slot : SLOTS.values()) {
			if (slot.level == level) {
				com.renderingportal.client.world.RemoteGuard.passToViews(() -> action.accept(slot.renderer));
			}
		}
	}

	/** Called at the start of the main {@code LevelRenderer.renderLevel}, before it prepares the shared dispatchers. */
	public static void onBeforeMainLevel(LevelRenderer renderer, DeltaTracker deltaTracker, Camera mainCamera, Matrix4f viewRotation, Matrix4f projection) {
		Minecraft mc = Minecraft.getInstance();
		if (inView || renderer != mc.levelRenderer) {
			return;
		}
		frame++;
		PortalPerfLog.frame(statPanes, statLiveViews, statViewNanos, statDrawNanos);
		PANES.clear();
		statPanes = 0;
		statLiveViews = 0;
		if (mc.level == null || mc.player == null) {
			closeAll();
			return;
		}
		if (!PortalViewSettings.enabled() || frame < disabledUntilFrame || !mainCamera.isInitialized()) {
			return;
		}
		checkResourceReload(mc);
		long t0 = System.nanoTime();
		boolean shaderPack = ShaderPackState.shaderPackActive();
		if (shaderPack && !loggedShaderPack) {
			loggedShaderPack = true;
			RenderingPortalMod.LOGGER.info("A shader pack is active: portal panes use flat colours (no live view)");
		} else if (!shaderPack) {
			loggedShaderPack = false;
		}

		Vec3 camPos = mainCamera.position();
		List<FramePane> candidates = selectPanes(mc, camPos, viewRotation, projection);
		if (PortalViewContext.DEBUG_PANES) {
			RenderingPortalMod.LOGGER.info("[pane-debug] candidates={} cam={}", candidates.size(), camPos);
		}
		if (candidates.isEmpty()) {
			releaseUnused();
			return;
		}
		PANES.addAll(candidates);
		statPanes = PANES.size();

		int live = shaderPack ? 0 : Math.min(PortalViewSettings.panes(), PANES.size());
		GpuBufferSlice savedProjection = RenderSystem.getProjectionMatrixBuffer();
		ProjectionType savedProjectionType = RenderSystem.getProjectionType();
		Map<ClientLevel, Integer> usedPerLevel = new HashMap<>();
		try {
			for (int i = 0; i < live; i++) {
				FramePane pane = PANES.get(i);
				ClientLevel dest = pane.bridge ? PortalWorlds.bridge() : PortalWorlds.get(pane.exit);
				if (PortalViewContext.DEBUG_PANES) {
					RenderingPortalMod.LOGGER.info("[pane-debug] i={} dist={} destNull={} chunks={} cam={}", i, com.renderingportal.viewmath.PaneGeometry.distanceToPlate(pane.portal, camPos), dest == null, dest == null ? -1 : dest.getChunkSource().getLoadedChunksCount(), camPos);
				}
				if (dest == null) {
					continue;
				}
				int index = usedPerLevel.merge(dest, 1, Integer::sum) - 1;
				try {
					PortalViewContext.begin(dest);
					if (!pane.bridge) {
						com.renderingportal.client.view.BridgeOthers.watch(mc);
					}
					Runnable undoGhost = pane.ghost ? com.renderingportal.client.view.PortalGhosts.begin(mc, pane.ghostT, com.renderingportal.client.view.PortalGhosts.eye(mainCamera.position())) : () -> { };
					try {
						renderView(mc, deltaTracker, mainCamera, viewRotation, projection, pane, dest, index, i);
					} finally {
						undoGhost.run();
					}
					consecutiveFailures = 0;
				} catch (Throwable e) {
					pane.live = false;
					onViewFailure(e);
					recover();
				} finally {
					PortalViewContext.end();
				}
			}
		} finally {
			inView = false;
			activeLight = null;
			activeTarget = null;
			pendingOblique = null;
			PortalViewSettings.setRenderDistanceOverride(0);
			if (savedProjection != null) {
				RenderSystem.setProjectionMatrix(savedProjection, savedProjectionType);
			}
		}
		releaseUnused();
		statViewNanos = System.nanoTime() - t0;
	}

	/** Called at the end of the main {@code LevelRenderer.renderLevel}, before the hand is drawn. */
	public static void onAfterMainLevel(LevelRenderer renderer, Camera mainCamera, Matrix4f viewRotation) {
		if (inView || PANES.isEmpty() || renderer != Minecraft.getInstance().levelRenderer) {
			return;
		}
		long t0 = System.nanoTime();
		try {
			List<PaneDrawer121.Pane> draw = new ArrayList<>(PANES.size());
			for (FramePane pane : PANES) {
				draw.add(new PaneDrawer121.Pane(pane.portal, pane.live ? pane.slot.target : null, DimensionFallback.color(pane.destination), pane.fullscreen));
			}
			PaneDrawer121.draw(Minecraft.getInstance().getMainRenderTarget(), new Matrix4f(viewRotation), mainCamera.position(), draw);
		} catch (Throwable e) {
			onViewFailure(e);
		}
		statDrawNanos = System.nanoTime() - t0;
	}

	private static List<FramePane> selectPanes(Minecraft mc, Vec3 camPos, Matrix4f viewRotation, Matrix4f projection) {
		List<FramePane> result = new ArrayList<>();
		double range = PortalViewSettings.range();
		net.minecraft.client.renderer.culling.Frustum frustum = new net.minecraft.client.renderer.culling.Frustum(viewRotation, projection);
		frustum.prepare(camPos.x, camPos.y, camPos.z);
		for (PortalData portal : PortalClientManager.getLoadedPortals()) {
			if (portal.link().isEmpty() || !portal.dimension().equals(mc.level.dimension())) {
				continue;
			}
			if (PortalViewContext.hiddenAfterArrival(portal.id(), camPos)) {
				continue;
			}
			double distance = PaneGeometry.distanceToPlate(portal, camPos);
			if (distance > range) {
				continue;
			}
			if (distance > 0.1 && !frustum.isVisible(plateBox(portal))) {
				continue;
			}
			result.add(new FramePane(portal, portal.link().get()));
		}
		PortalViewContext.Crossing phase = PortalViewContext.crossingPhase(mc);
		if (phase != PortalViewContext.Crossing.PENDING) {
			com.renderingportal.client.view.PortalGhosts.notPending();
		}
		if (phase == PortalViewContext.Crossing.PENDING) {
			com.renderingportal.client.view.PortalGhosts.notePending(mc, camPos, viewRotation);
			java.util.UUID pending = PortalViewContext.pendingPortal();
			FramePane pendingPane = null;
			for (FramePane p : result) {
				if (p.portal.id().equals(pending)) {
					pendingPane = p;
				}
			}
			if (pendingPane == null) {
				for (PortalData portal : PortalClientManager.getLoadedPortals()) {
					if (portal.id().equals(pending) && portal.link().isPresent() && portal.dimension().equals(mc.level.dimension())) {
						pendingPane = new FramePane(portal, portal.link().get());
						result.add(pendingPane);
					}
				}
			}
			if (pendingPane != null) {
				PortalViewContext.rememberPendingData(pendingPane.portal);
				double signed = camPos.subtract(pendingPane.portal.center()).dot(pendingPane.portal.normal());
				pendingPane.forceSide = PortalViewContext.pendingSide();
				pendingPane.ghost = true;
				pendingPane.ghostT = com.renderingportal.api.PortalTransformation.between(pendingPane.portal, pendingPane.exit);
				pendingPane.fullscreen = (signed >= 0.0 ? 1 : -1) != pendingPane.forceSide || com.renderingportal.client.view.PortalGhosts.vehicleLost();
			}
		} else if (phase == PortalViewContext.Crossing.BRIDGE && PortalViewContext.pendingData() instanceof PortalData entrance
				&& entrance.link().isPresent()) {
			FramePane bridgePane = new FramePane(entrance, entrance.link().get());
			bridgePane.fullscreen = true;
			bridgePane.bridge = true;
			bridgePane.ghost = true;
			result.add(bridgePane);
		}
		result.sort(Comparator.comparingDouble(p -> p.fullscreen ? -1.0 : PaneGeometry.distanceToPlate(p.portal, camPos)));
		return result;
	}

	private static AABB plateBox(PortalPlane plate) {
		Vec3 r = plate.right().scale(plate.width() * 0.5);
		Vec3 u = plate.up().scale(plate.height() * 0.5);
		return new AABB(plate.center().add(r).add(u), plate.center().subtract(r).subtract(u)).inflate(0.1);
	}

	private static void renderView(Minecraft mc, DeltaTracker deltaTracker, Camera mainCamera, Matrix4f mainViewRotation, Matrix4f mainProjection,
			FramePane pane, ClientLevel dest, int index, int viewNo) {
		RenderTarget mainTarget = mc.getMainRenderTarget();
		int width = Math.max(16, Math.round(mainTarget.width * PortalViewSettings.scale()));
		int height = Math.max(16, Math.round(mainTarget.height * PortalViewSettings.scale()));
		int viewDistance = PortalViewSettings.distance();
		int worldDistance = mc.options.getEffectiveRenderDistance();
		PortalViewSettings.setRenderDistanceOverride(viewDistance);

		ViewSlot121 slot = acquireSlot(mc, new SlotKey(dest, index), dest, width, height);
		slot.lastUsedFrame = frame;
		slot.ensureSize(width, height);
		slot.copyCloudTexture(mc);

		PortalViewMath.View view = pane.bridge ? PortalViewMath.identity(mainCamera.position(), mainViewRotation) : PortalViewMath.compute(pane.portal, pane.exit, com.renderingportal.client.view.PortalGhosts.eye(mainCamera.position()), com.renderingportal.client.view.PortalGhosts.rotation(mainViewRotation), pane.forceSide);
		Vec3 camPos = view.cameraPos();
		if (PortalViewContext.DEBUG_PANES) {
			net.minecraft.core.BlockPos lp = net.minecraft.core.BlockPos.containing(camPos);
			RenderingPortalMod.LOGGER.info("[pane-debug] view cam={} planeDist={} dest={} sky={} block={} skyDown={} chunk={}", camPos, view.planeDistance(), dest.dimension().identifier(), dest.getBrightness(net.minecraft.world.level.LightLayer.SKY, lp), dest.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, lp), dest.getBrightness(net.minecraft.world.level.LightLayer.SKY, lp.below(3)), dest.hasChunk(lp.getX() >> 4, lp.getZ() >> 4));
		}
		float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);

		Matrix4f projection = new Matrix4f(mainProjection);
		boolean nearPlane = view.planeDistance() < 0.3 || pane.fullscreen;
		float[] p = view.eyeClipPlane();
		Matrix4f oblique = nearPlane ? new Matrix4f(projection) : ObliqueClip.apply(projection, p[0], p[1], p[2], p[3], false, false);

		Camera camera = slot.camera;
		CameraAccess121 access = (CameraAccess121) camera;
		Matrix4f viewRotation = view.viewRotation();
		Quaternionf orientation = viewRotation.getNormalizedRotation(new Quaternionf()).conjugate();
		Vector3f forward = new Vector3f(0.0f, 0.0f, -1.0f).rotate(orientation);
		PortalTransformation.Look look = PortalTransformation.toLook(new Vec3(forward.x, forward.y, forward.z), new Vec3(0, 1, 0), 0.0f);
		access.renderingportal$setLevel(dest);
		access.renderingportal$setEntity(mc.player);
		access.renderingportal$setPosition(camPos);
		access.renderingportal$setRotation(look.yaw(), look.pitch());
		camera.rotation().set(orientation);
		access.renderingportal$setInitialized(true);
		access.renderingportal$setDetached(mainCamera.isDetached());
		PortalViewContext.setViewCamera(camera);
		// The camera (eye height, sky and fog probe) follows by real time: a copy of another dimension is never ticked, so its game time stands still.
		long nowNanos = System.nanoTime();
		if (slot.lastProbeNanos == 0L) {
			camera.tick();
			camera.attributeProbe().reset();
			for (int i = 0; i < 40; i++) {
				camera.attributeProbe().tick(dest, camPos);
			}
			slot.lastProbeNanos = nowNanos;
		} else if (nowNanos - slot.lastProbeNanos >= 50_000_000L) {
			camera.tick();
			camera.attributeProbe().tick(dest, camPos);
			slot.lastProbeNanos = nowNanos;
		}

		if (PortalViewContext.DEBUG_PANES && frame % 30 == 0) {
			RenderingPortalMod.LOGGER.info("[pane-debug] atmosphere dest={} dayTime={} fog={} sky={} cloud={} type={}", dest.dimension().identifier(), dest.getDayTime(),
					Integer.toHexString(camera.attributeProbe().getValue(net.minecraft.world.attribute.EnvironmentAttributes.FOG_COLOR, 1.0f)),
					Integer.toHexString(camera.attributeProbe().getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_COLOR, 1.0f)),
					Integer.toHexString(camera.attributeProbe().getValue(net.minecraft.world.attribute.EnvironmentAttributes.CLOUD_COLOR, 1.0f)),
					dest.dimensionType().hasSkyLight());
		}

		float depthFar = Math.max(viewDistance * 16.0f * 4.0f, 256.0f);
		float fov = Math.max(mc.options.fov().get().floatValue(), 70.0f);
		Matrix4f cullProjection = new Matrix4f().perspective((float) Math.toRadians(fov), (float) width / height, 0.05f, depthFar);

		CameraRenderState cs = slot.state.cameraRenderState;
		cs.initialized = true;
		cs.pos = camPos;
		cs.blockPos = BlockPos.containing(camPos);
		cs.entityPos = camPos;
		cs.orientation = new Quaternionf(orientation);

		slot.fog.endFrame();
		// the colours of the sky depend on the view distance: those of the world itself, or they would jump when the player comes out. Only
		// the terrain ends earlier (FogDistanceMixin121).
		PortalViewSettings.setTerrainFog(viewDistance);
		Vector4f fogColor;
		try {
			fogColor = slot.fog.setupFog(camera, worldDistance, deltaTracker, 0.0f, dest);
		} finally {
			PortalViewSettings.setTerrainFog(0);
		}
		GpuBufferSlice fogBuffer = slot.fog.getBuffer(FogRenderer.FogMode.WORLD);

		GpuBufferSlice plainSlice = projectionBuffer(viewNo * 2).getBuffer(projection);
		GpuBufferSlice obliqueSlice = projectionBuffer(viewNo * 2 + 1).getBuffer(oblique);
		pendingOblique = obliqueSlice;
		RenderSystem.setProjectionMatrix(plainSlice, ProjectionType.PERSPECTIVE);
		// the destination has its own sky / ambient light: update this view's light texture with Minecraft.level switched to it
		slot.lightTexture.tick();
		// the light texture reads the sky and ambient light of "the main camera": that must be the view's camera while it is updated
		lightCamera = camera;
		try {
			slot.lightTexture.updateLightTexture(partialTick);
		} finally {
			lightCamera = null;
		}
		if (PortalViewContext.DEBUG_PANES && (frame % 30 == 0 || (!dest.dimension().equals(net.minecraft.world.level.Level.NETHER) && frame % 6 == 0))) {
			var pr = camera.attributeProbe();
			var mp = mc.gameRenderer.getMainCamera().attributeProbe();
			RenderingPortalMod.LOGGER.info("[pane-debug] light dest={} hits={} view skyFactor={} skyColor={} skyLevel={} | main skyFactor={} skyLevel={} | dimAmbient={} dayTime={}", dest.dimension().identifier(), PortalViewContext.viewCameraHits,
					pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_FACTOR, 1.0f), Integer.toHexString(pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_COLOR, 1.0f)), pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_LEVEL, 1.0f),
					mp.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_FACTOR, 1.0f), mp.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_LEVEL, 1.0f), dest.dimensionType().ambientLight(), dest.getDayTime());
		}
		// The terrain shader subtracts the camera position of the shared "Globals" buffer. With the player's position in it the blocks of
		// the destination end up shifted by the distance between the two portals (in the Nether usually out of sight).
		GpuBuffer mainGlobals = RenderSystem.getGlobalSettingsUniform();
		slot.globals.update(slot.target.width, slot.target.height, mc.options.glintStrength().get(), dest.getGameTime(), deltaTracker,
				mc.options.getMenuBackgroundBlurriness(), camera, mc.options.textureFiltering().get() == net.minecraft.client.TextureFilteringMethod.RGSS);
		activeLight = slot.lightTexture;
		activeTarget = slot.target;
		inView = true;
		try {
			slot.renderer.renderLevel(slot.pool, deltaTracker, false, camera, viewRotation, projection, cullProjection, fogBuffer, fogColor, true);
		} finally {
			inView = false;
			activeLight = null;
			activeTarget = null;
			pendingOblique = null;
			if (mainGlobals != null) {
				RenderSystem.setGlobalSettingsUniform(mainGlobals);
			}
			slot.pool.endFrame();
			slot.storage.endFrame();
			slot.features.endFrame();
		}
		drawNestedPanes(mc, slot, pane, dest, viewRotation, camPos, obliqueSlice);
		pane.slot = slot;
		if (pane.bridge) {
			PortalViewContext.noteBridgeDrawn(slot.renderer, mc.levelRenderer);
		}
		pane.live = true;
		statLiveViews++;
	}

	/** Depth 1: the other portals seen inside a view are drawn as flat colours (no view inside a view). */
	private static void drawNestedPanes(Minecraft mc, ViewSlot121 slot, FramePane pane, ClientLevel dest, Matrix4f viewRotation, Vec3 camPos, GpuBufferSlice projection) {
		if (PortalViewSettings.maxNesting() < 1 || !dest.dimension().equals(PortalViewContext.playerLevel().dimension())) {
			return;
		}
		List<PaneDrawer121.Pane> nested = new ArrayList<>();
		for (PortalData portal : PortalClientManager.getLoadedPortals()) {
			if (portal.link().isEmpty() || portal.id().equals(pane.exit.id()) || !portal.dimension().equals(dest.dimension())
					|| PaneGeometry.distanceToPlate(portal, camPos) > PortalViewSettings.range()) {
				continue;
			}
			nested.add(new PaneDrawer121.Pane(portal, null, DimensionFallback.color(portal.link().get().dimension())));
		}
		if (nested.isEmpty()) {
			return;
		}
		RenderSystem.setProjectionMatrix(projection, ProjectionType.PERSPECTIVE);
		PaneDrawer121.draw(slot.target, new Matrix4f(viewRotation), camPos, nested);
	}

	private static PerspectiveProjectionMatrixBuffer projectionBuffer(int i) {
		if (PROJECTION_BUFFERS[i] == null) {
			PROJECTION_BUFFERS[i] = new PerspectiveProjectionMatrixBuffer("Portal view projection " + i);
		}
		return PROJECTION_BUFFERS[i];
	}

	private static ViewSlot121 acquireSlot(Minecraft mc, SlotKey key, ClientLevel level, int width, int height) {
		ViewSlot121 slot = SLOTS.get(key);
		if (slot == null) {
			// make room: the views of worlds that are gone
			SLOTS.values().removeIf(old -> {
				boolean gone = old.level != PortalViewContext.playerLevel() && !com.renderingportal.client.world.RemoteWorlds.isCopy(old.level);
				if (gone) {
					old.close();
				}
				return gone;
			});
			slot = new ViewSlot121(mc, level, width, height);
			SLOTS.put(key, slot);
		}
		return slot;
	}

	private static void releaseUnused() {
		Iterator<ViewSlot121> it = SLOTS.values().iterator();
		while (it.hasNext()) {
			ViewSlot121 slot = it.next();
			if (frame - slot.lastUsedFrame > 600) {
				slot.close();
				it.remove();
			}
		}
	}

	public static void closeAll() {
		inView = false;
		for (ViewSlot121 slot : SLOTS.values()) {
			slot.close();
		}
		SLOTS.clear();
		for (int i = 0; i < PROJECTION_BUFFERS.length; i++) {
			if (PROJECTION_BUFFERS[i] != null) {
				PROJECTION_BUFFERS[i].close();
				PROJECTION_BUFFERS[i] = null;
			}
		}
	}

	private static void checkResourceReload(Minecraft mc) {
		Object current = mc.getResourceManager();
		if (lastResourceManager != null && lastResourceManager != current) {
			closeAll();
		}
		lastResourceManager = current;
	}

	private static void onViewFailure(Throwable e) {
		consecutiveFailures++;
		statLastError = e.toString();
		if (consecutiveFailures <= 3) {
			RenderingPortalMod.LOGGER.error("Portal view failed ({} in a row)", consecutiveFailures, e);
		}
		if (consecutiveFailures >= 3) {
			disabledUntilFrame = frame + 600;
			consecutiveFailures = 0;
			RenderingPortalMod.LOGGER.error("Portal views paused for 600 frames after repeated failures");
		}
	}

	private static void recover() {
		PortalViewContext.reset();
		inView = false;
		activeTarget = null;
		pendingOblique = null;
		PortalViewSettings.setRenderDistanceOverride(0);
	}
}
