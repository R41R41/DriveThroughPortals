package com.renderingportal.client.view.v26;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.CrossFrameResourcePool;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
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
import com.renderingportal.mixin.client.view26.CameraAccess;
import com.renderingportal.mixin.client.view26.GameRendererAccess;
import com.renderingportal.mixin.client.view26.LevelExtractorAccess;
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
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * The portal views of Minecraft 26.x (see {@code docs/portal-view-rendering.md}).
 *
 * <p>Per frame: (1) after the main camera is extracted and before the main level is extracted, every visible pane
 * gets a virtual camera behind the linked portal and its own {@code LevelExtractor} + {@code LevelRenderer} draw the
 * world there into a texture target, with an oblique projection that clips at the exit plane; (2) after the main
 * {@code LevelRenderer.render} (so after the final pass of a shader pack) the panes are drawn over the picture.
 */
public final class PortalViews26 {
	private record SlotKey(ClientLevel level, int index) {
	}

	/** One pane of this frame. */
	private static final class FramePane {
		final PortalData portal;
		final PortalPlane exit;
		final ResourceKey<Level> destination;
		ViewSlot26 slot;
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

	private static final Map<SlotKey, ViewSlot26> SLOTS = new HashMap<>();
	private static final List<FramePane> PANES = new ArrayList<>();
	private static CrossFrameResourcePool pool;
	private static final ProjectionMatrixBuffer[] PROJECTION_BUFFERS = new ProjectionMatrixBuffer[16];
	private static Object lastResourceManager;

	private static RenderTarget activeTarget;
	private static GpuBufferSlice pendingOblique;
	private static ClientLevel extractingLevel;

	private static long frame;
	private static int consecutiveFailures;
	private static long disabledUntilFrame;
	private static boolean loggedShaderPack;

	// statistics for /portalview status
	public static int statPanes;
	public static int statLiveViews;
	public static long statViewNanos;
	public static long statDrawNanos;
	public static String statLastError = "";

	private PortalViews26() {
	}

	// ---- accessors for the mixins ----

	public static RenderTarget activeTarget() {
		return activeTarget;
	}

	private static com.mojang.renderpearl.api.textures.GpuTextureView activeLightmap;

	/** The light texture of the view that is being drawn, or null. */
	public static com.mojang.renderpearl.api.textures.GpuTextureView activeLightmap() {
		return activeLightmap;
	}

	/** Renders the destination's light texture: its own sky light, ambient light and block light tint. */
	private static void updateLightmap(Minecraft mc, ViewSlot26 slot, float partialTick) {
		var probe = slot.camera.attributeProbe();
		var s = slot.lightState;
		s.needsUpdate = true;
		s.blockFactor = 1.5f;
		s.blockLightTint = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.BLOCK_LIGHT_TINT, partialTick);
		s.skyFactor = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_FACTOR, partialTick);
		s.skyLightColor = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_COLOR, partialTick);
		s.ambientColor = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.AMBIENT_LIGHT_COLOR, partialTick);
		s.brightness = mc.options.gamma().get().floatValue();
		s.darknessEffectScale = 0.0f;
		s.nightVisionEffectIntensity = 0.0f;
		s.nightVisionColor = net.minecraft.client.renderer.LightmapRenderStateExtractor.WHITE;
		s.bossOverlayWorldDarkening = 0.0f;
		slot.lightmap.render(s);
	}

	public static GpuBufferSlice pendingObliqueProjection() {
		return pendingOblique;
	}

	/** True while a view extracts {@code level}: its chunk change sets have more readers, see {@link #flipChunkChanges}. */
	public static boolean extractingViewOf(ClientLevel level) {
		return extractingLevel != null && extractingLevel == level;
	}

	// ---- dirty forwarding: other extractors of the same level learn about changes ----

	public static void forwardBlockChanged(ClientLevel level, BlockPos pos, int flags) {
		for (ViewSlot26 slot : SLOTS.values()) {
			if (slot.level == level) {
				com.renderingportal.client.world.RemoteGuard.passToViews(() -> slot.extractor.blockChanged(pos, flags));
			}
		}
	}

	public static void forwardBlockDirty(ClientLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState oldState,
			net.minecraft.world.level.block.state.BlockState newState) {
		for (ViewSlot26 slot : SLOTS.values()) {
			if (slot.level == level) {
				com.renderingportal.client.world.RemoteGuard.passToViews(() -> slot.extractor.setBlockDirty(pos, oldState, newState));
			}
		}
	}

	public static void forwardSectionDirty(ClientLevel level, int x, int y, int z) {
		for (ViewSlot26 slot : SLOTS.values()) {
			if (slot.level == level) {
				com.renderingportal.client.world.RemoteGuard.passToViews(() -> slot.extractor.setSectionDirtyWithNeighbors(x, y, z));
			}
		}
	}

	public static void forwardSectionDirtySingle(ClientLevel level, int x, int y, int z) {
		for (ViewSlot26 slot : SLOTS.values()) {
			if (slot.level == level) {
				com.renderingportal.client.world.RemoteGuard.passToViews(() -> slot.extractor.setSectionDirty(x, y, z));
			}
		}
	}

	public static void forwardRangeDirty(ClientLevel level, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		for (ViewSlot26 slot : SLOTS.values()) {
			if (slot.level == level) {
				com.renderingportal.client.world.RemoteGuard.passToViews(() -> slot.extractor.setSectionRangeDirty(minX, minY, minZ, maxX, maxY, maxZ));
			}
		}
	}

	// ---- frame hooks ----

	/** Hook 1: after {@code extractCamera}, before the main {@code LevelExtractor.extract}. */
	public static void onBeforeMainExtract(GameRenderer gameRenderer, DeltaTracker deltaTracker, boolean advanceGameTime) {
		Minecraft mc = Minecraft.getInstance();
		frame++;
		PortalPerfLog.frame(statPanes, statLiveViews, statViewNanos, statDrawNanos);
		PaneDrawer26.endFrame();
		PANES.clear();
		statPanes = 0;
		statLiveViews = 0;
		if (pool != null) {
			pool.endFrame();
		}
		if (!advanceGameTime || mc.level == null || mc.player == null || !mc.isGameLoadFinished()) {
			if (PortalViewContext.DEBUG_PANES) {
				RenderingPortalMod.LOGGER.info("[pane-debug] hook1 skipped advance={} level={} player={} loaded={}", advanceGameTime, mc.level != null, mc.player != null, mc.isGameLoadFinished());
			}
			if (mc.level == null) {
				closeAll();
			}
			return;
		}
		if (!PortalViewSettings.enabled() || frame < disabledUntilFrame) {
			return;
		}
		checkResourceReload(mc);

		CameraRenderState main = gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
		if (!main.initialized) {
			if (PortalViewContext.DEBUG_PANES) {
				RenderingPortalMod.LOGGER.info("[pane-debug] hook1 camera not initialized");
			}
			return;
		}
		long t0 = System.nanoTime();
		boolean shaderPack = ShaderPackState.shaderPackActive();
		if (shaderPack && !loggedShaderPack) {
			loggedShaderPack = true;
			RenderingPortalMod.LOGGER.info("A shader pack is active: portal panes use flat colours (no live view)");
		} else if (!shaderPack) {
			loggedShaderPack = false;
		}

		List<FramePane> candidates = selectPanes(mc, main);
		if (PortalViewContext.DEBUG_PANES) {
			RenderingPortalMod.LOGGER.info("[pane-debug] candidates={} cam={} proj m22={} m32={} m23={} m00={} m11={}", candidates.size(), main.pos, main.projectionMatrix.m22(), main.projectionMatrix.m32(), main.projectionMatrix.m23(), main.projectionMatrix.m00(), main.projectionMatrix.m11());
		}
		if (candidates.isEmpty()) {
			releaseUnused();
			return;
		}
		PANES.addAll(candidates);
		statPanes = PANES.size();

		int live = shaderPack ? 0 : Math.min(PortalViewSettings.panes(), PANES.size());
		CameraRenderState saved = copy(main);
		GpuBufferSlice savedProjection = RenderSystem.getProjectionMatrixBuffer();
		ProjectionType savedProjectionType = RenderSystem.getProjectionType();
		Map<ClientLevel, Integer> usedPerLevel = new HashMap<>();
		try {
			for (int i = 0; i < live; i++) {
				FramePane pane = PANES.get(i);
				ClientLevel dest = pane.bridge ? PortalWorlds.bridge() : PortalWorlds.get(pane.exit);
				if (PortalViewContext.DEBUG_PANES) {
					RenderingPortalMod.LOGGER.info("[pane-debug] i={} dist={} destNull={} chunks={} cam={}", i, PaneGeometry.distanceToPlate(pane.portal, main.pos), dest == null, dest == null ? -1 : dest.getChunkSource().getLoadedChunksCount(), main.pos);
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
					Runnable undoGhost = pane.ghost ? com.renderingportal.client.view.PortalGhosts.begin(mc, pane.ghostT, com.renderingportal.client.view.PortalGhosts.eye(saved.pos)) : () -> { };
					try {
						renderView(mc, gameRenderer, deltaTracker, saved, pane, dest, index, i);
					} finally {
						undoGhost.run();
					}
					if (PortalViewContext.DEBUG_PANES && pane.bridge) {
						RenderingPortalMod.LOGGER.info("[pane-debug] bridge view rendered live={} dest={}", pane.live, dest.dimension().identifier());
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
			activeTarget = null;
			pendingOblique = null;
			extractingLevel = null;
			PortalViewSettings.setRenderDistanceOverride(0);
			copyInto(saved, main);
			if (savedProjection != null) {
				RenderSystem.setProjectionMatrix(savedProjection, savedProjectionType);
			}
		}
		flipChunkChanges();
		releaseUnused();
		statViewNanos = System.nanoTime() - t0;
	}

	/** Hook 2: after the main level is rendered, before the hand. */
	public static void onAfterMainLevelRender(GameRenderer gameRenderer) {
		if (PANES.isEmpty()) {
			return;
		}
		long t0 = System.nanoTime();
		try {
			CameraRenderState main = gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
			List<PaneDrawer26.Pane> draw = new ArrayList<>(PANES.size());
			for (FramePane pane : PANES) {
				draw.add(new PaneDrawer26.Pane(pane.portal, pane.live ? pane.slot.target : null, DimensionFallback.color(pane.destination), pane.fullscreen));
			}
			PaneDrawer26.draw(gameRenderer.mainRenderTarget(), new Matrix4f(main.viewRotationMatrix), main.pos, draw);
		} catch (Throwable e) {
			onViewFailure(e);
		}
		statDrawNanos = System.nanoTime() - t0;
	}

	// ---- selection ----

	private static List<FramePane> selectPanes(Minecraft mc, CameraRenderState main) {
		List<FramePane> result = new ArrayList<>();
		Vec3 camPos = main.pos;
		double range = PortalViewSettings.range();
		Frustum frustum = main.cullFrustum;
		for (PortalData portal : PortalClientManager.getLoadedPortals()) {
			if (portal.link().isEmpty() || !portal.dimension().equals(mc.level.dimension())) {
				continue;
			}
			if (PortalViewContext.hiddenAfterArrival(portal.id(), camPos)) {
				continue;
			}
			if (PaneGeometry.distanceToPlate(portal, camPos) > range) {
				continue;
			}
			if (PaneGeometry.distanceToPlate(portal, camPos) > 0.1 && !frustum.isVisible(plateBox(portal))) {
				continue;
			}
			result.add(new FramePane(portal, portal.link().get()));
		}
		PortalViewContext.Crossing phase = PortalViewContext.crossingPhase(mc);
		if (PortalViewContext.DEBUG_PANES && phase != PortalViewContext.Crossing.NONE) {
			RenderingPortalMod.LOGGER.info("[pane-debug] crossing phase={} cam={} bridgeLevel={}", phase, camPos, PortalWorlds.bridge() != null);
		}
		if (phase != PortalViewContext.Crossing.PENDING) {
			com.renderingportal.client.view.PortalGhosts.notPending();
		}
		if (phase == PortalViewContext.Crossing.PENDING) {
			com.renderingportal.client.view.PortalGhosts.notePending(mc, camPos, main.viewRotationMatrix);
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
		Vec3 a = plate.center().add(r).add(u);
		Vec3 b = plate.center().subtract(r).subtract(u);
		return new AABB(a, b).inflate(0.1);
	}

	// ---- one view ----

	private static void renderView(Minecraft mc, GameRenderer gameRenderer, DeltaTracker deltaTracker, CameraRenderState mainState, FramePane pane,
			ClientLevel dest, int index, int viewNo) {
		RenderTarget mainTarget = gameRenderer.mainRenderTarget();
		int width = Math.max(16, Math.round(mainTarget.width * PortalViewSettings.scale()));
		int height = Math.max(16, Math.round(mainTarget.height * PortalViewSettings.scale()));
		int viewDistance = PortalViewSettings.distance();
		int worldDistance = mc.options.getEffectiveRenderDistance();
		PortalViewSettings.setRenderDistanceOverride(viewDistance);

		ViewSlot26 slot = acquireSlot(mc, new SlotKey(dest, index), dest, width, height);
		slot.lastUsedFrame = frame;
		slot.ensureSize(width, height);
		slot.copyCloudTexture(mc);
		if (pool == null) {
			pool = new CrossFrameResourcePool(3);
		}

		PortalViewMath.View view = pane.bridge ? PortalViewMath.identity(mainState.pos, mainState.viewRotationMatrix) : PortalViewMath.compute(pane.portal, pane.exit, com.renderingportal.client.view.PortalGhosts.eye(mainState.pos), com.renderingportal.client.view.PortalGhosts.rotation(mainState.viewRotationMatrix), pane.forceSide);
		Vec3 camPos = view.cameraPos();
		if (PortalViewContext.DEBUG_PANES) {
			net.minecraft.core.BlockPos lp = net.minecraft.core.BlockPos.containing(camPos);
			RenderingPortalMod.LOGGER.info("[pane-debug] view cam={} planeDist={} dest={} slotLevelOk={} sky={} block={} skyDown={} chunk={}", camPos, view.planeDistance(), dest.dimension().identifier(), slot.level == dest, dest.getBrightness(net.minecraft.world.level.LightLayer.SKY, lp), dest.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, lp), dest.getBrightness(net.minecraft.world.level.LightLayer.SKY, lp.below(3)), dest.hasChunk(lp.getX() >> 4, lp.getZ() >> 4));
		}
		float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);

		// projection: the main projection with the screen effects (hurt tilt, view bobbing, nausea) of the main view
		Matrix4f projection = applyScreenEffects(gameRenderer, mainState, mc, partialTick, new Matrix4f(mainState.projectionMatrix));
		boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
		// With the camera almost on the plane the oblique frustum degenerates; only a sliver of the exit is in front of it then.
		boolean nearPlane = view.planeDistance() < 0.3 || pane.fullscreen;
		float[] p = view.eyeClipPlane();
		Matrix4f oblique = nearPlane ? new Matrix4f(projection) : ObliqueClip.apply(projection, p[0], p[1], p[2], p[3], true, zZeroToOne);

		// camera
		Camera camera = slot.camera;
		CameraAccess access = (CameraAccess) camera;
		Matrix4f viewRotation = view.viewRotation();
		Quaternionf orientation = viewRotation.getNormalizedRotation(new Quaternionf()).conjugate();
		Vector3f forward = new Vector3f(0.0f, 0.0f, -1.0f).rotate(orientation);
		PortalTransformation.Look look = PortalTransformation.toLook(new Vec3(forward.x, forward.y, forward.z), new Vec3(0, 1, 0), 0.0f);
		camera.setLevel(dest);
		camera.setEntity(mc.player);
		access.renderingportal$setPosition(camPos);
		access.renderingportal$setRotation(look.yaw(), look.pitch());
		camera.rotation().set(orientation);
		access.renderingportal$setInitialized(true);
		access.renderingportal$setDetached(!mainState.isFirstPerson);
		access.renderingportal$setFogType(FogType.NONE);
		float depthFar = Math.max(viewDistance * 16.0f * 4.0f, 256.0f);
		access.renderingportal$setDepthFar(depthFar);
		Matrix4f cullProjection = new Matrix4f().perspective(
				(float) Math.toRadians(Math.max(camera.getFov() > 1.0f ? camera.getFov() : 70.0f, 70.0f)),
				(float) width / height, 0.05f, depthFar, false);
		Frustum frustum = new Frustum(viewRotation, cullProjection);
		frustum.prepare(camPos.x, camPos.y, camPos.z);
		access.renderingportal$setCullFrustum(frustum);
		// The probe (fog, sky and light attributes by biome) follows the camera: tick it every 50 ms of real time. A copy
		// of another dimension is never ticked, so its game time stands still and cannot drive it.
		long nowNanos = System.nanoTime();
		if (slot.lastProbeNanos == 0L) {
			camera.attributeProbe().reset();
			for (int i = 0; i < 40; i++) {
				camera.attributeProbe().tick(dest, camPos);
			}
			slot.lastProbeNanos = nowNanos;
		} else if (nowNanos - slot.lastProbeNanos >= 50_000_000L) {
			camera.attributeProbe().tick(dest, camPos);
			slot.lastProbeNanos = nowNanos;
		}

		// the colours of the sky depend on the view distance: those of the world itself, or they would jump when the player comes out. Only
		// the terrain ends earlier.
		FogData fogData = slot.fog.setupFog(camera, worldDistance, deltaTracker, 0.0f, dest, false);
		fogData.renderDistanceEnd = viewDistance * 16.0f;
		fogData.renderDistanceStart = PortalViewSettings.terrainFogStart(viewDistance);
		if (PortalViewContext.DEBUG_PANES && (pane.bridge || frame % 30 == 0)) {
			var pr = camera.attributeProbe();
			RenderingPortalMod.LOGGER.info("[pane-debug] fog bridge={} dest={} envStart={} envEnd={} rdStart={} rdEnd={} color={} probeFog={} probeStart={} probeEnd={} sky={} vd={} void={} minY={} camY={} realVoid={} realMinY={} realDim={}", pane.bridge, dest.dimension().identifier(),
					fogData.environmentalStart, fogData.environmentalEnd, fogData.renderDistanceStart, fogData.renderDistanceEnd, fogData.color,
					pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.FOG_COLOR, 1.0f), pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.FOG_START_DISTANCE, 1.0f), pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.FOG_END_DISTANCE, 1.0f),
					pr.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_COLOR, 1.0f), viewDistance, dest.getLevelData().voidDarknessOnsetRange(), dest.getMinY(), camPos.y, mc.level.getLevelData().voidDarknessOnsetRange(), mc.level.getMinY(), mc.level.dimension().identifier());
		}

		// fill the shared camera state (read while rendering) and an unshared snapshot (read by background threads)
		CameraRenderState shared = gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
		fillCameraState(shared, camera, deltaTracker, camPos, viewRotation, oblique, frustum, fogData, depthFar);

		// the extractor must apply the new frustum, and it must read (not flip) the chunk change sets of the main level
		LevelExtractorAccess extractorAccess = (LevelExtractorAccess) slot.extractor;
		extractorAccess.renderingportal$setPrevCamRotX(Double.NaN);
		extractorAccess.renderingportal$setPrevCamRotY(Double.NaN);
		extractingLevel = dest;
		try {
			slot.extractor.extract(deltaTracker, camera, partialTick);
		} finally {
			extractingLevel = null;
		}
		slot.syncChunks(frame);
		shared = gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
		shared.viewRotationMatrix.set(viewRotation);
		shared.projectionMatrix.set(oblique);
		gameRenderer.gameRenderState().levelRenderState.playerCompiledSectionCallback = null;
		if (PortalViewContext.drawingOtherWorld()) {
			// particles live in the main level's particle engine
			gameRenderer.gameRenderState().levelRenderState.particlesRenderState.reset();
		}
		CameraRenderState snapshot = copy(shared);

		// render
		GameRendererAccess grAccess = (GameRendererAccess) gameRenderer;
		var options = gameRenderer.gameRenderState().optionsRenderState;
		grAccess.renderingportal$globalSettingsUniform().update(
				slot.target.width, slot.target.height, options.glintStrength, dest.getGameTime(), partialTick,
				options.menuBackgroundBlurriness, camPos,
				options.textureFiltering == net.minecraft.client.TextureFilteringMethod.RGSS);
		slot.fog.updateBuffer(fogData);
		GpuBufferSlice fogBuffer = slot.fog.getBuffer(FogRenderer.FogMode.WORLD);

		GpuBufferSlice plainSlice = projectionBuffer(viewNo * 2).getBuffer(projection);
		GpuBufferSlice obliqueSlice = projectionBuffer(viewNo * 2 + 1).getBuffer(oblique);
		pendingOblique = obliqueSlice;
		RenderSystem.setProjectionMatrix(plainSlice, ProjectionType.PERSPECTIVE);
		updateLightmap(mc, slot, partialTick);
		activeLightmap = slot.lightmap.getTextureView();
		activeTarget = slot.target;
		try {
			slot.renderer.render(pool, false, snapshot, fogBuffer, false);
		} finally {
			activeTarget = null;
			activeLightmap = null;
			pendingOblique = null;
		}
		drawNestedPanes(mc, slot, pane, dest, viewRotation, camPos, obliqueSlice);
		slot.framesRendered++;
		pane.slot = slot;
		if (pane.bridge) {
			PortalViewContext.noteBridgeDrawn(slot.renderer, mc.levelRenderer);
		}
		pane.live = true;
		statLiveViews++;
	}

	private static ProjectionMatrixBuffer projectionBuffer(int i) {
		if (PROJECTION_BUFFERS[i] == null) {
			PROJECTION_BUFFERS[i] = new ProjectionMatrixBuffer("Portal view projection " + i);
		}
		return PROJECTION_BUFFERS[i];
	}

	/** The same screen effects the main view puts into its projection ({@code GameRenderer.renderLevel}). */
	private static Matrix4f applyScreenEffects(GameRenderer gameRenderer, CameraRenderState cameraState, Minecraft mc, float partialTick, Matrix4f projection) {
		var gameState = gameRenderer.gameRenderState();
		var optionsState = gameState.optionsRenderState;
		var playerState = gameState.levelRenderState.playerRenderState;
		GameRendererAccess access = (GameRendererAccess) gameRenderer;
		PoseStack bobStack = new PoseStack();
		access.renderingportal$bobHurt(cameraState, bobStack);
		if (optionsState.bobView) {
			access.renderingportal$bobView(cameraState, bobStack);
		}
		projection.mul(bobStack.last().pose());
		float screenEffectScale = optionsState.screenEffectScale;
		float spin = Math.max(playerState.portalEffectIntensity, playerState.nauseaEffectIntensity) * (screenEffectScale * screenEffectScale);
		if (spin > 0.0f) {
			float skew = 5.0f / (spin * spin + 5.0f) - spin * 0.04f;
			skew *= skew;
			Vector3f axis = new Vector3f(0.0f, net.minecraft.util.Mth.SQRT_OF_TWO / 2.0f, net.minecraft.util.Mth.SQRT_OF_TWO / 2.0f);
			float angle = playerState.spinningEffectAngle * (float) (Math.PI / 180.0);
			projection.rotate(angle, axis);
			projection.scale(1.0f / skew, 1.0f, 1.0f);
			projection.rotate(-angle, axis);
		}
		return projection;
	}

	private static void fillCameraState(CameraRenderState state, Camera camera, DeltaTracker deltaTracker, Vec3 camPos, Matrix4f viewRotation,
			Matrix4f projection, Frustum frustum, FogData fogData, float depthFar) {
		camera.extractRenderState(state, deltaTracker);
		// cave culling assumes the camera is in open space; a virtual camera can sit inside terrain
		state.smartCull = false;
		state.pos = camPos;
		state.blockPos = BlockPos.containing(camPos);
		state.viewRotationMatrix.set(viewRotation);
		state.projectionMatrix.set(projection);
		state.cullFrustum.set(frustum);
		state.fogType = FogType.NONE;
		state.fogData = fogData;
		state.depthFar = depthFar;
	}

	/** Depth 1: the other portals seen inside a view are drawn as flat colours (no view inside a view). */
	private static void drawNestedPanes(Minecraft mc, ViewSlot26 slot, FramePane pane, ClientLevel dest, Matrix4f viewRotation, Vec3 camPos, GpuBufferSlice projection) {
		if (PortalViewSettings.maxNesting() < 1 || !dest.dimension().equals(PortalViewContext.playerLevel().dimension())) {
			return;
		}
		List<PaneDrawer26.Pane> nested = new ArrayList<>();
		for (PortalData portal : PortalClientManager.getLoadedPortals()) {
			if (portal.link().isEmpty() || portal.id().equals(pane.exit.id()) || !portal.dimension().equals(dest.dimension())
					|| PaneGeometry.distanceToPlate(portal, camPos) > PortalViewSettings.range()) {
				continue;
			}
			nested.add(new PaneDrawer26.Pane(portal, null, DimensionFallback.color(portal.link().get().dimension())));
		}
		if (nested.isEmpty()) {
			return;
		}
		RenderSystem.setProjectionMatrix(projection, ProjectionType.PERSPECTIVE);
		PaneDrawer26.draw(slot.target, new Matrix4f(viewRotation), camPos, nested);
	}

	// ---- camera state copy ----

	private static CameraRenderState copy(CameraRenderState src) {
		CameraRenderState dst = new CameraRenderState();
		copyInto(src, dst);
		return dst;
	}

	private static void copyInto(CameraRenderState src, CameraRenderState dst) {
		dst.blockPos = src.blockPos.immutable();
		dst.pos = src.pos;
		dst.xRot = src.xRot;
		dst.yRot = src.yRot;
		dst.initialized = src.initialized;
		dst.isPanoramicMode = src.isPanoramicMode;
		dst.isFrustumCaptured = src.isFrustumCaptured;
		dst.isFirstPerson = src.isFirstPerson;
		dst.smartCull = src.smartCull;
		dst.orientation.set(src.orientation);
		dst.cameraEntityPartialTicks = src.cameraEntityPartialTicks;
		dst.cullFrustum.set(src.cullFrustum);
		dst.fogType = src.fogType;
		FogData fog = new FogData();
		fog.environmentalStart = src.fogData.environmentalStart;
		fog.renderDistanceStart = src.fogData.renderDistanceStart;
		fog.environmentalEnd = src.fogData.environmentalEnd;
		fog.renderDistanceEnd = src.fogData.renderDistanceEnd;
		fog.skyEnd = src.fogData.skyEnd;
		fog.cloudEnd = src.fogData.cloudEnd;
		fog.shouldCreateBossFog = src.fogData.shouldCreateBossFog;
		fog.color.set(src.fogData.color);
		dst.fogData = fog;
		dst.hudFov = src.hudFov;
		dst.depthFar = src.depthFar;
		dst.projectionMatrix.set(src.projectionMatrix);
		dst.viewRotationMatrix.set(src.viewRotationMatrix);
		var s = src.entityRenderState;
		var d = dst.entityRenderState;
		d.isLiving = s.isLiving;
		d.isSleeping = s.isSleeping;
		d.doesMobEffectBlockSky = s.doesMobEffectBlockSky;
		d.isDeadOrDying = s.isDeadOrDying;
		d.hurtDir = s.hurtDir;
		d.hurtTime = s.hurtTime;
		d.deathTime = s.deathTime;
		d.hurtDuration = s.hurtDuration;
		d.isPlayer = s.isPlayer;
		d.backwardsInterpolatedWalkDistance = s.backwardsInterpolatedWalkDistance;
		d.bob = s.bob;
	}

	// ---- slots ----

	private static ViewSlot26 acquireSlot(Minecraft mc, SlotKey key, ClientLevel level, int width, int height) {
		ViewSlot26 slot = SLOTS.get(key);
		if (slot == null) {
			// make room: the views of worlds that are gone
			SLOTS.values().removeIf(old -> {
				boolean gone = old.level != PortalViewContext.playerLevel() && !com.renderingportal.client.world.RemoteWorlds.isCopy(old.level);
				if (gone) {
					old.close();
				}
				return gone;
			});
			slot = new ViewSlot26(mc, level, width, height);
			SLOTS.put(key, slot);
		}
		return slot;
	}

	/** Every view of this frame has read the chunk changes of the copied levels now; the player's level is flipped by the main view. */
	private static void flipChunkChanges() {
		java.util.Set<ClientLevel> done = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		for (ViewSlot26 slot : SLOTS.values()) {
			if (slot.lastUsedFrame == frame && slot.level != PortalViewContext.playerLevel() && done.add(slot.level)) {
				slot.level.getChunkSource().flipUpdateTrackingSets();
			}
		}
	}

	/** Slots that were not used for a while give their memory back. */
	private static void releaseUnused() {
		Iterator<ViewSlot26> it = SLOTS.values().iterator();
		while (it.hasNext()) {
			ViewSlot26 slot = it.next();
			if (frame - slot.lastUsedFrame > 600) {
				slot.close();
				it.remove();
			}
		}
	}

	public static void closeAll() {
		for (ViewSlot26 slot : SLOTS.values()) {
			slot.close();
		}
		SLOTS.clear();
		if (pool != null) {
			pool.close();
			pool = null;
		}
		for (int i = 0; i < PROJECTION_BUFFERS.length; i++) {
			if (PROJECTION_BUFFERS[i] != null) {
				PROJECTION_BUFFERS[i].close();
				PROJECTION_BUFFERS[i] = null;
			}
		}
		PaneDrawer26.close();
	}

	private static void checkResourceReload(Minecraft mc) {
		Object current = mc.getResourceManager();
		if (lastResourceManager != null && lastResourceManager != current) {
			closeAll();
		}
		lastResourceManager = current;
	}

	// ---- failure handling ----

	private static void onViewFailure(Throwable e) {
		consecutiveFailures++;
		statLastError = e.toString();
		if (consecutiveFailures <= 3) {
			RenderingPortalMod.LOGGER.error("Portal view failed ({} in a row)", consecutiveFailures, e);
		}
		if (consecutiveFailures >= 3) {
			// stop for a while; panes fall back to flat colours, the crossing itself is not affected
			disabledUntilFrame = frame + 600;
			consecutiveFailures = 0;
			RenderingPortalMod.LOGGER.error("Portal views paused for 600 frames after repeated failures");
		}
	}

	private static void recover() {
		PortalViewContext.reset();
		activeTarget = null;
		pendingOblique = null;
		extractingLevel = null;
		PortalViewSettings.setRenderDistanceOverride(0);
		// views of a failed frame may hold half-built state; start over next frame
		for (ViewSlot26 slot : SLOTS.values()) {
			slot.ready = false;
		}
	}
}
