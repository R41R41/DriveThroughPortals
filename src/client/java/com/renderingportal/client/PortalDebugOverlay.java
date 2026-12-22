package com.renderingportal.client;

import com.renderingportal.client.compat.IrisCompatHelper;
import com.renderingportal.client.render.PortalRenderer;
import com.renderingportal.client.render.WorldRendererArgsCache;
import com.renderingportal.client.render.simple.PortalCelestialRenderer;
import com.renderingportal.client.render.simple.PortalEntityRenderer;
import com.renderingportal.client.render.simple.PortalSkyRenderer;
import com.renderingportal.client.render.simple.PortalTextureManager;
import com.renderingportal.client.render.simple.SimplePortalChunkBatcher;
import com.renderingportal.client.render.simple.SimplePortalPipeline;
import com.renderingportal.client.render.simple.SimplePortalWorldRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Portal 描画パイプラインの状態を HUD に表示する debug overlay。
 *
 * <p>
 * F8 でトグル。表示項目：
 * <ul>
 * <li>Linked portals 数</li>
 * <li>キャプチャ済 portal texture 数</li>
 * <li>Vanilla render frame counter（Mixin が capture できているか）</li>
 * <li>再帰深さ（現在常に 0、portal 描画中は 1+）</li>
 * </ul>
 */
public final class PortalDebugOverlay {
	private static final int PADDING = 6;
	private static final int LINE_HEIGHT = 11;

	private PortalDebugOverlay() {
	}

	public static void render(GuiGraphics context) {
		Minecraft client = Minecraft.getInstance();

		boolean argsReady = WorldRendererArgsCache.isReady();
		int statusColor = argsReady ? 0xFF44DD44 : 0xFFFFAA22;

		int linkedCount = PortalClientManager.getLinkedPortals().size();
		int activeTargets = PortalRenderer.activePortalCount();
		int readyTextures = PortalRenderer.readyPortalCount();

		String mode;
		if (PortalRenderer.RECURSIVE_VANILLA_RENDER_ENABLED) {
			mode = "vanilla-recursive";
		} else {
			mode = switch (SimplePortalWorldRenderer.RENDER_VARIANT) {
				case SimplePortalWorldRenderer.VARIANT_SOLID_CLEAR -> "simple-clear";
				case SimplePortalWorldRenderer.VARIANT_SKY_GROUND -> "simple-sky-ground";
				case SimplePortalWorldRenderer.VARIANT_SOLID_BLOCKS -> "simple-solid-blocks";
				default -> "simple-unknown";
			};
		}
		int textureRegistered = PortalTextureManager.registeredCount();
		int blocksRendered = SimplePortalWorldRenderer.lastBlocksRendered();
		boolean solidOk = SimplePortalWorldRenderer.lastSolidBlocksOk();
		String reason = SimplePortalWorldRenderer.lastFailureReason();
		int solidCnt = SimplePortalChunkBatcher.lastSolidCount();
		int cutoutCnt = SimplePortalChunkBatcher.lastCutoutCount();
		int skipT = SimplePortalChunkBatcher.lastSkippedTranslucent();
		int scanned = SimplePortalChunkBatcher.lastScannedBlocks();
		int culledFrust = SimplePortalChunkBatcher.lastCulledFrustum();
		int culledSph = SimplePortalChunkBatcher.lastCulledSphere();
		int skyArgb = SimplePortalWorldRenderer.lastSkyColor();
		int horizonArgb = SimplePortalWorldRenderer.lastHorizonColor();
		String skyHex = String.format("#%08X", skyArgb);
		String horizonHex = String.format("#%08X", horizonArgb);
		float skyAngle = PortalCelestialRenderer.lastSkyAngle();
		boolean sunOk = PortalCelestialRenderer.lastSunRendered();
		String sunReason = PortalCelestialRenderer.lastFailReason();
		if (PortalCelestialRenderer.DEBUG_FORCE_VISIBLE) {
			sunReason = "DEBUG-FORCE/" + sunReason;
		}
		boolean moonOk = PortalCelestialRenderer.lastMoonRendered();
		String moonReason = PortalCelestialRenderer.lastMoonFailReason();
		String moonPhase = PortalCelestialRenderer.lastMoonPhase();
		boolean starsOk = PortalCelestialRenderer.lastStarsRendered();
		String starsReason = PortalCelestialRenderer.lastStarsFailReason();
		float starsBrightness = PortalCelestialRenderer.lastStarsBrightness();
		boolean entitiesOk = PortalEntityRenderer.lastOk();
		int entitiesSubmitted = PortalEntityRenderer.lastSubmitted();
		int entitiesScanned = PortalEntityRenderer.lastScanned();
		int entitiesCulledDist = PortalEntityRenderer.lastCulledDist();
		int entitiesCulledFrust = PortalEntityRenderer.lastCulledFrust();
		String entitiesReason = PortalEntityRenderer.lastReason();
		long timeOfDay = PortalCelestialRenderer.lastTimeOfDay();
		long todMod = ((timeOfDay % 24000L) + 24000L) % 24000L;
		double hour24 = ((todMod / 1000.0) + 6.0) % 24.0;
		String solidMode = SimplePortalPipeline.isStrategyXSolidEnabled() ? "X" : "Y";
		String cutoutMode = SimplePortalPipeline.isStrategyXCutoutEnabled() ? "X" : "Y";
		boolean irisAvailable = IrisCompatHelper.isAvailable();
		boolean shaderPackOn = IrisCompatHelper.isShaderPackInUse();
		String irisStatus;
		if (!irisAvailable) {
			irisStatus = "off";
		} else if (shaderPackOn) {
			irisStatus = "ON+pack";
		} else {
			irisStatus = "ON-no-pack";
		}
		boolean backupOk = PortalRenderer.mainFbBackupAvailable();
		String backupStatus = PortalRenderer.mainFbBackupStatus();
		int backupW = PortalRenderer.mainFbBackupWidth();
		int backupH = PortalRenderer.mainFbBackupHeight();
		String restoreStatus = PortalRenderer.mainFbRestoreStatus();
		String depthClearStatus = PortalRenderer.mainFbDepthClearStatus();
		String depthRestoreStatus = PortalRenderer.mainFbDepthRestoreStatus();
		boolean skyLOk = PortalSkyRenderer.lastOk();
		String skyLReason = PortalSkyRenderer.lastReason();
		boolean ndcValid = PortalRenderer.cornerNdcValid();
		String ndcReason = PortalRenderer.cornerNdcReason();
		float[] ndcA = PortalRenderer.cornerNdcA();
		float[] ndcB = PortalRenderer.cornerNdcB();
		float[] ndcDelta = PortalRenderer.cornerNdcDelta();
		String polyMaskStatus = PortalRenderer.portalPolygonMaskStatus();
		int polyMaskTris = PortalRenderer.portalPolygonMaskTrianglesEmitted();
		int polyMaskCovered = PortalRenderer.portalPolygonMaskPortalsCovered();
		boolean polyMaskFallback = PortalRenderer.portalPolygonMaskFallbackUsed();
		int rectX = PortalRenderer.lastPortalRectX();
		int rectY = PortalRenderer.lastPortalRectY();
		int rectW = PortalRenderer.lastPortalRectW();
		int rectH = PortalRenderer.lastPortalRectH();
		String unionMvpSrc = PortalRenderer.screenUnionMvpSource();
		int unionVisible = PortalRenderer.screenUnionVisibleCorners();
		int unionTotal = PortalRenderer.screenUnionTotalCorners();
		float unionSampleW = PortalRenderer.screenUnionSampleClipW();
		int unionVisWorld = PortalRenderer.screenUnionVisibleWorld();
		int unionVisLocal = PortalRenderer.screenUnionVisibleLocal();
		float unionSampleWWorld = PortalRenderer.screenUnionSampleClipWWorld();
		String unionGeom = PortalRenderer.screenUnionPortalGeom();
		int offL = PortalRenderer.screenUnionOffLeft();
		int offR = PortalRenderer.screenUnionOffRight();
		int offT = PortalRenderer.screenUnionOffTop();
		int offB = PortalRenderer.screenUnionOffBottom();
		// 行を圧縮して画面高に収める。 関連する情報は同じ行にまとめる。
		String[] lines = new String[] {
				"PortalRenderer: " + (argsReady ? "ARMED" : "warming"),
				"mode:     K-δ main-fb / " + mode + "  layer=" + PortalRenderContext.layer()
						+ "  frames=" + WorldRendererArgsCache.frameCounter(),
				"recurse:  " + (PortalRenderer.RECURSIVE_DRAW_ENABLED ? "ON" : "off")
						+ "  maxD=" + PortalRenderer.lastFrameMaxRecursionDepth()
						+ "/" + PortalRenderContext.maxLayer()
						+ "  draws=" + PortalRenderer.lastFrameRecursiveDraws()
						+ "  norm=" + PortalRenderer.lastFrameNormalRenders()
						+ "/" + PortalRenderer.FRAME_NORMAL_RENDER_BUDGET
						+ "  leaf=" + PortalRenderer.lastFrameLeafFallbacks()
						+ (PortalRenderer.lastFrameBudgetExceeded() > 0
								? "  BUDGET-X=" + PortalRenderer.lastFrameBudgetExceeded()
								: ""),
				"ringclr:  " + (PortalRenderer.INVERTED_RING_CLEAR_ENABLED ? "ON" : "off")
						+ "  ring=" + PortalRenderer.lastFrameInvertedRingDraws()
						+ "  skip=" + PortalRenderer.lastFrameInvertedRingSkips()
						+ String.format("  inset=%.3f", PortalRenderer.INVERTED_RING_INNER_INSET_RATIO)
						+ (PortalRenderer.INVERTED_RING_DEBUG_VISUALIZE ? "  DEBUG-VIZ" : ""),
				"depthMsk: " + (PortalRenderer.DEPTH_MASK_CLEAR_ENABLED ? "ON" : "off")
						+ (PortalRenderer.DEPTH_MASK_DEBUG_VIZ ? " VIZ" : "")
						+ "  [" + PortalRenderer.depthMaskClearStatus() + "]",
				"snapDpth: [" + PortalRenderer.portalDepthSnapshotStatus() + "]"
						+ "  src=" + PortalRenderer.depthSnapshotSourceTag(),
				"rtComp:   " + (PortalRenderer.RT_COMPOSITE_ENABLED ? "ON" : "off")
						+ "  [" + PortalRenderer.compositeStatus() + "]"
						+ "  (Plan B Phase 2)",
				"blockMesh:" + (PortalRenderer.shouldRenderPortalBlockMesh() ? "ON" : "off")
						+ "  (force=" + (PortalRenderer.BLOCK_ENTITY_RENDERER_FORCE_ON ? "ON" : "off")
						+ ", Plan B Phase 3.2)",
				"pipe:     solid=" + solidMode + "  cutout=" + cutoutMode + "  X-regd=ok",
				"iris:     " + irisStatus + " (override pass-through)",
				"backup:   " + (backupOk ? "ok" : "FAIL")
						+ " " + backupW + "x" + backupH
						+ " [" + backupStatus + "]",
				"depthClr: [" + depthClearStatus + "]  depthRst: [" + depthRestoreStatus + "]",
				"skyL:     " + (skyLOk ? "ok" : "FAIL") + " (" + skyLReason + ")",
				"ndc[" + (ndcValid ? "ok" : "?") + " " + ndcReason + "]",
				String.format("ndcA TL=(%+.3f,%+.3f) TR=(%+.3f,%+.3f) BL=(%+.3f,%+.3f) BR=(%+.3f,%+.3f)",
						ndcA[0], ndcA[1], ndcA[2], ndcA[3], ndcA[4], ndcA[5], ndcA[6], ndcA[7]),
				String.format("ndcB TL=(%+.3f,%+.3f) TR=(%+.3f,%+.3f) BL=(%+.3f,%+.3f) BR=(%+.3f,%+.3f)",
						ndcB[0], ndcB[1], ndcB[2], ndcB[3], ndcB[4], ndcB[5], ndcB[6], ndcB[7]),
				String.format("ndcD TL=(%+.3f,%+.3f) TR=(%+.3f,%+.3f) BL=(%+.3f,%+.3f) BR=(%+.3f,%+.3f)",
						ndcDelta[0], ndcDelta[1], ndcDelta[2], ndcDelta[3],
						ndcDelta[4], ndcDelta[5], ndcDelta[6], ndcDelta[7]),
				"polyMask: [" + polyMaskStatus + "]"
						+ " tris=" + polyMaskTris + " covered=" + polyMaskCovered
						+ (polyMaskFallback ? " (fallback)" : ""),
				"restore:  [" + restoreStatus + "]"
						+ " rect=" + rectX + "," + rectY + " " + rectW + "x" + rectH,
				String.format("union:    mvp=%s vis=%d/%d (W=%d L=%d)",
						unionMvpSrc, unionVisible, unionTotal, unionVisWorld, unionVisLocal),
				String.format("u-clipW:  W=%.3f  L=%.3f",
						unionSampleWWorld, unionSampleW),
				String.format("u-off:    L=%d R=%d T=%d B=%d", offL, offR, offT, offB),
				"u-geom:   " + unionGeom,
				"portals:  link=" + linkedCount + " tgt=" + activeTargets
						+ " cap=" + readyTextures + " tex=" + textureRegistered,
				"blocks:   " + blocksRendered + (solidOk ? " ok" : " FAIL")
						+ " (s" + solidCnt + " c" + cutoutCnt + " skip" + skipT + ")",
				"scan:     " + scanned + "  cull F/S=" + culledFrust + "/" + culledSph,
				"sky/hor:  " + skyHex + " / " + horizonHex,
				String.format("sun:      %s a=%.3f  moon: %s p=%s",
						sunOk ? "ok" : "FAIL", skyAngle,
						moonOk ? "ok" : "FAIL", moonPhase),
				String.format("stars:    %s b=%.3f (%s)",
						starsOk ? "ok" : "FAIL", starsBrightness, starsReason),
				String.format("entities: %s n=%d/%d cull D/F=%d/%d (%s)",
						entitiesOk ? "ok" : "FAIL", entitiesSubmitted, entitiesScanned,
						entitiesCulledDist, entitiesCulledFrust, entitiesReason),
				String.format("time:     %d (%.1fh)", todMod, hour24),
				"reason:   " + reason + "  sun:" + sunReason + "  moon:" + moonReason,
				"[F8] toggle"
		};

		int textWidth = 0;
		for (String line : lines) {
			textWidth = Math.max(textWidth, client.font.width(line));
		}
		int boxWidth = textWidth + PADDING * 2;
		int boxHeight = lines.length * LINE_HEIGHT + PADDING * 2;
		int x = 8;
		int y = 8;

		context.fill(x, y, x + boxWidth, y + boxHeight, 0xC0101015);
		context.fill(x, y, x + boxWidth, y + 1, statusColor);
		context.fill(x, y + boxHeight - 1, x + boxWidth, y + boxHeight, statusColor);
		context.fill(x, y, x + 1, y + boxHeight, statusColor);
		context.fill(x + boxWidth - 1, y, x + boxWidth, y + boxHeight, statusColor);

		int textY = y + PADDING;
		int textX = x + PADDING;
		for (int i = 0; i < lines.length; i++) {
			int color = (i == 0) ? statusColor : 0xFFE0E0E0;
			context.drawString(client.font, lines[i], textX, textY, color, true);
			textY += LINE_HEIGHT;
		}
	}
}
