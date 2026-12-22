package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.render.PortalCamera;
import com.renderingportal.client.render.PortalObliqueProjection;
import com.renderingportal.client.render.PortalRenderTarget;
import com.renderingportal.client.render.PortalRenderer;
import com.renderingportal.client.render.WorldRendererArgsCache;
import com.renderingportal.portal.PortalData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.BlockPos;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * Vanilla の {@link net.minecraft.client.renderer.LevelRenderer} とは独立した、
 * portal target 専用の最小 world renderer。
 *
 * <h2>背景</h2>
 * v0.9.0–v0.9.2 で採用した「vanilla {@code WorldRenderer.render} を END_MAIN
 * 内で再呼出する」方式は、Mojang/Sodium/Iris/shader pack の内部キャッシュが
 * 「1 フレームに 1 回」前提で書かれているため必ず壊れる
 * （Weather piece バッファ overflow 等で実際にクラッシュ）。
 *
 * <p>
 * 本クラスは vanilla の global state を**書き換えず**（{@code outputColorTextureOverride}
 * は使わない、{@code RenderSystem.setProjectionMatrix} も使わない）、Mojang blaze3d の
 * {@link CommandEncoder} を使って portal target を直接描画する。
 *
 * <h2>variant 切り替え（{@link #RENDER_VARIANT}）</h2>
 * <ul>
 * <li>{@link #VARIANT_SOLID_CLEAR}: 単色 clear。最初期動作確認用。</li>
 * <li>{@link #VARIANT_SKY_GROUND}: 上半分=空色 / 下半分=地面色 の 2 分割 clear（v0.9.5-pre1
 * 既定）。</li>
 * <li>{@link #VARIANT_SOLID_BLOCKS}: vanilla
 * {@code RenderPipelines.SOLID_BLOCK} で
 * 仮想カメラ周辺の block geometry を実際に描画する（v0.9.5 本命）。</li>
 * </ul>
 *
 * <h2>戦略 Y</h2>
 * v0.9.5 では {@link #VARIANT_SOLID_BLOCKS} は vanilla shader / pipeline / format
 * を
 * 借りて動かす。完全独自 shader は v0.9.6+ の Phase 5 で導入。詳細は
 * {@code docs/simplified-portal-renderer.md}。
 */
public final class SimplePortalWorldRenderer {
	public static final int VARIANT_SOLID_CLEAR = 0;
	public static final int VARIANT_SKY_GROUND = 1;
	public static final int VARIANT_SOLID_BLOCKS = 2;

	/** 現在の描画 variant。runtime に書き換え可能。 */
	public static volatile int RENDER_VARIANT = VARIANT_SOLID_BLOCKS;

	private static final int COLOR_SOLID = 0xFF3A4A6E;
	/**
	 * Sky color (天頂寄り) の fallback。{@link #computeAttributeColor} が
	 * {@code SKY_COLOR_VISUAL} 取得失敗した時に使う。
	 */
	private static final int COLOR_SKY_FALLBACK = 0xFF6BA0E0;
	/**
	 * Horizon color (地平線寄り) の fallback。pre2 で追加。
	 * {@code FOG_COLOR_VISUAL} 取得失敗時に使う。やや明るく desaturate した青。
	 */
	private static final int COLOR_HORIZON_FALLBACK = 0xFFC0D8F0;
	private static final int COLOR_GROUND = 0xFF3F8A4F;
	private static final double CLEAR_DEPTH = 1.0;

	/**
	 * 直近フレームで {@link #render} 冒頭で計算した sky clear color (天頂寄り)。
	 * pre1 で導入: vanilla の {@code EnvironmentAttributes.SKY_COLOR_VISUAL} を
	 * 仮想カメラ位置で評価した結果（時間帯・天候・biome を反映）を ARGB int として
	 * 保持する。失敗時は {@link #COLOR_SKY_FALLBACK}。
	 */
	private static volatile int currentSkyColor = COLOR_SKY_FALLBACK;
	/**
	 * 直近フレームで計算した horizon clear color (地平線寄り)。
	 * pre2 で導入: {@code EnvironmentAttributes.FOG_COLOR_VISUAL} を仮想カメラ位置で
	 * 評価した値。{@link #renderSkyGradient} で天頂↔地平線間の補間に使う。
	 */
	private static volatile int currentHorizonColor = COLOR_HORIZON_FALLBACK;

	/**
	 * Sky gradient の縦方向バンド数。多いほど滑らかだが clear 命令数も増える。
	 * pre2 で 16、pre2.1 で 48 に増加（ライさん検証で段差が見える指摘あり）。
	 */
	private static final int SKY_GRADIENT_BANDS = 48;

	/**
	 * 直近のフレームで {@link #renderSolidBlocks} が成功した数 / 総呼出数。
	 * HUD で参照される。
	 */
	private static volatile int lastBlocksRendered = 0;
	private static volatile boolean lastSolidBlocksOk = false;
	/** 直近の失敗 / スキップ理由。HUD で参照される。 */
	private static volatile String lastFailureReason = "init";

	/** ログ throttling 用：最後に診断ログを出した時刻 (nanos)。 */
	private static volatile long lastDiagLogNanos = 0L;
	private static final long DIAG_LOG_INTERVAL_NANOS = 2_000_000_000L;

	private SimplePortalWorldRenderer() {
	}

	/**
	 * v0.10.0-pre19 (Plan B Phase 1): render() scope 内で portal world rendering
	 * の「現在の出力先 RT」 を保持する ThreadLocal。
	 *
	 * <p>
	 * {@link PortalRenderer#RT_COMPOSITE_ENABLED} が true の場合、
	 * {@link #mainOutputColorView()} / {@link #mainOutputDepthView()} は
	 * ACTIVE_RT が non-null なら **portal RT views** を返し、 null なら
	 * (= render() の外で呼ばれる場合) 従来通り main fb / shader pack override
	 * views を返す。 これにより SimplePortalWorldRenderer.render() 内の全
	 * sub-renderer (= sky / celestial / entities / chunk batcher) が一括で
	 * portal RT に出力先を切替えられる。
	 *
	 * <p>
	 * PortalRenderer 内の K-δ paradigm 関連 method (= writePortalPolygonMask /
	 * clearMainFbDepth / clearMainFbInvertedRing 等) は render() の **外** で
	 * 呼ばれるため、 ACTIVE_RT は null となり main fb 出力が維持される (= K-δ と
	 * RT paradigm の同居が phase 1 で実現)。
	 */
	private static final ThreadLocal<PortalRenderTarget> ACTIVE_RT = new ThreadLocal<>();

	/**
	 * 仮想カメラ位置の {@code EnvironmentAttributes.SKY_COLOR_VISUAL} を評価し、
	 * ARGB int を返す。
	 *
	 * <p>
	 * 1.21.x で {@code World.getSkyColor(...)} は廃止され、代わりに
	 * {@link EnvironmentAttributeAccess} 経由で {@code SKY_COLOR_VISUAL} 等の
	 * 環境属性が time-based / positional に補間される設計になった。
	 * このメソッドはその仕組みに乗っかって、portal 越しの「正しい時間帯の空色」を
	 * 取得する。
	 *
	 * <p>
	 * 戻り値の型は API 上 {@code Object} なので、{@link Integer} /
	 * {@link Vector3f} / {@link Vector4f} を順に試して ARGB に正規化する。
	 * いずれにも該当しないか例外が出た場合は {@link #COLOR_SKY_FALLBACK}。
	 *
	 * <p>
	 * 注意: このメソッドは vanilla 内部 state を**読むだけ**。書き換えない。
	 * 同じ frame 内で複数 portal から呼んでも安全。
	 */
	/**
	 * 仮想カメラ位置で {@link EnvironmentAttribute} を評価し、結果を ARGB int に
	 * 正規化して返す。pre2 でリファクタ: pre1 の {@code computeSkyClearColor} を
	 * 任意の {@link EnvironmentAttribute} に対して呼べる汎用版に置き換えた。
	 *
	 * <p>
	 * {@code getAttributeValue} の戻り値型は {@code Integer} / {@link Vector3f} /
	 * {@link Vector4f} のいずれかが想定される。それ以外（または失敗）の場合は
	 * {@code fallback} を返す。
	 *
	 * @param attribute 評価する attribute（例: {@code SKY_COLOR_VISUAL}）
	 * @param fallback  取得失敗時の ARGB
	 * @param label     診断ログ用ラベル
	 */
	private static int computeAttributeColor(
			ClientLevel world,
			Vec3 cameraPos,
			EnvironmentAttribute<?> attribute,
			int fallback,
			String label) {
		if (world == null || cameraPos == null || attribute == null) {
			return fallback;
		}
		try {
			EnvironmentAttributeReader access = world.environmentAttributes();
			if (access == null) {
				return fallback;
			}
			BlockPos pos = BlockPos.containing(cameraPos);
			Object value = access.getValue(attribute, pos);
			if (value == null) {
				return fallback;
			}
			if (value instanceof Integer i) {
				return 0xFF000000 | (i.intValue() & 0x00FFFFFF);
			}
			if (value instanceof Vector3f v3) {
				return packArgb(v3.x, v3.y, v3.z, 1.0f);
			}
			if (value instanceof Vector4f v4) {
				return packArgb(v4.x, v4.y, v4.z, v4.w);
			}
		} catch (Throwable t) {
			diagLog(label + " compute failed",
					"ex", t.getClass().getSimpleName(),
					"msg", t.getMessage());
		}
		return fallback;
	}

	private static int packArgb(float r, float g, float b, float a) {
		int ai = clampToByte(a);
		int ri = clampToByte(r);
		int gi = clampToByte(g);
		int bi = clampToByte(b);
		return (ai << 24) | (ri << 16) | (gi << 8) | bi;
	}

	private static int clampToByte(float f) {
		int v = (int) (f * 255.0f + 0.5f);
		if (v < 0)
			return 0;
		if (v > 255)
			return 255;
		return v;
	}

	/**
	 * HUD 用: 直近フレームで {@link #computeAttributeColor} が返した sky color
	 * (天頂寄り, ARGB)。pre1 で追加。
	 */
	public static int lastSkyColor() {
		return currentSkyColor;
	}

	/**
	 * HUD 用: 直近フレームで取得した horizon color (地平線寄り, ARGB)。
	 * pre2 で追加。
	 */
	public static int lastHorizonColor() {
		return currentHorizonColor;
	}

	/**
	 * Lightmap texture 用の {@link GpuSampler} を
	 * {@link RenderSystem#getSamplerCache()}
	 * 経由で取得する。
	 *
	 * <p>
	 * {@link LightTexture} は
	 * {@link net.minecraft.client.renderer.texture.AbstractTexture}
	 * を継承していないため {@code getSampler()} を持たない。代わりに vanilla の
	 * {@code SamplerCache.get(FilterMode.LINEAR)} は {@code CLAMP_TO_EDGE +
	 * LINEAR + mipmap=false} の組み合わせをキャッシュ済 sampler として返す。これは
	 * {@code core/block.vsh} の {@code clamp((uv / 256.0) + 0.5 / 16.0, ...)} と
	 * 整合する設定。
	 */
	private static GpuSampler resolveLightmapSampler() {
		try {
			return RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("Failed to obtain lightmap sampler from SamplerCache", t);
			return null;
		}
	}

	public static int lastBlocksRendered() {
		return lastBlocksRendered;
	}

	public static boolean lastSolidBlocksOk() {
		return lastSolidBlocksOk;
	}

	public static String lastFailureReason() {
		return lastFailureReason;
	}

	private static void diagLog(String label, Object... kv) {
		long now = System.nanoTime();
		if (now - lastDiagLogNanos < DIAG_LOG_INTERVAL_NANOS) {
			return;
		}
		lastDiagLogNanos = now;
		StringBuilder sb = new StringBuilder("[SimplePortalWorldRenderer] ").append(label);
		for (int i = 0; i + 1 < kv.length; i += 2) {
			sb.append(' ').append(kv[i]).append('=').append(kv[i + 1]);
		}
		RenderingPortalMod.LOGGER.info(sb.toString());
	}

	public static boolean render(ClientLevel world, PortalCamera virtualCamera, PortalRenderTarget target,
			PortalData toPortal) {
		// 旧 entry point: vanilla backup/restore で oblique projection を管理
		// (= recursion 不可、 depth=0 のみ)。 v0.10.0+ の再帰描画では
		// {@link #render(ClientWorld, PortalCamera, PortalRenderTarget, PortalData,
		// GpuBufferSlice, ProjectionType)} を使って外部 base に直接 restore する。
		return render(world, virtualCamera, target, toPortal, null, null);
	}

	/**
	 * v0.10.0-pre1: 再帰描画対応 entry point。 {@code baseProjectionSlice} +
	 * {@code baseProjectionType} を non-null で渡すと oblique projection の解除を
	 * vanilla の単一 slot {@code backupProjectionMatrix} ではなく外部 base への
	 * 直接 {@code setProjectionMatrix} で行うため、 nested recursion で stack が
	 * 壊れない。 null を渡すと従来挙動 (= depth=0 用)。
	 */
	public static boolean render(ClientLevel world, PortalCamera virtualCamera, PortalRenderTarget target,
			PortalData toPortal,
			GpuBufferSlice baseProjectionSlice, ProjectionType baseProjectionType) {
		if (world == null || virtualCamera == null || target == null) {
			return false;
		}
		if (!target.isReady()) {
			return false;
		}

		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return false;
		}

		// v0.9.11 (K-δ paradigm): IrisCompatHelper.setIsMainBound(false) の
		// try-finally は廃止。 旧 paradigm (RTT) では portal target に描画する
		// ため Iris の shader override を無効化する必要があったが、 K-δ では
		// main fb に直接描画するので Iris の override がむしろ効くべき
		// (= main fb 全体に shader pack の post-process が効く必要がある)。
		//
		// v0.10.0-pre19 (Plan B Phase 1): RT composite paradigm では render() の
		// scope 内で ACTIVE_RT を target に set することで mainOutputColorView /
		// mainOutputDepthView が portal RT views を返すようになる。 finally で
		// 必ず remove する (= render() の外で K-δ method が呼ばれた時に portal
		// RT を返さないように)。
		ACTIVE_RT.set(target);
		try {
			CommandEncoder encoder = device.createCommandEncoder();
			currentSkyColor = computeAttributeColor(
					world, virtualCamera.position,
					EnvironmentAttributes.SKY_COLOR,
					COLOR_SKY_FALLBACK,
					"sky");
			currentHorizonColor = computeAttributeColor(
					world, virtualCamera.position,
					EnvironmentAttributes.FOG_COLOR,
					COLOR_HORIZON_FALLBACK,
					"horizon");
			switch (RENDER_VARIANT) {
				case VARIANT_SOLID_BLOCKS -> {
					// v0.9.11-pre40: entity 描画は renderSolidBlocks 内の oblique
					// projection scope 内で実行される (= block と同じ projection で
					// depth 計算する必要があるため)。 ここでは呼び出しを行わない。
					renderSolidBlocks(device, encoder, world, virtualCamera, target, toPortal,
							baseProjectionSlice, baseProjectionType);
				}
				case VARIANT_SKY_GROUND -> renderSkyGround(encoder, target);
				case VARIANT_SOLID_CLEAR -> renderSolidClear(encoder, target);
				default -> renderSolidClear(encoder, target);
			}
			return true;
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("SimplePortalWorldRenderer.render failed", t);
			return false;
		} finally {
			ACTIVE_RT.remove();
		}
	}

	/**
	 * v0.9.11 (K-δ): 描画先の color {@link GpuTextureView} を取得する。
	 *
	 * <p>
	 * shader pack ON 環境では {@link RenderSystem#outputColorTextureOverride}
	 * が non-null で shader pack の中間 framebuffer を指している場合がある。
	 * その場合は override を respect する (= shader pack の post-process が
	 * 効く出力先に書く)。 override が null なら main framebuffer の color view
	 * を直接使う。
	 *
	 * <p>
	 * これにより portal world は「main world と同じ output target」 に
	 * 描画され、 後段の post-process (= shader pack の composite/final や
	 * vanilla の bloom 等) が portal world にも効く。 → atmospheric が
	 * portal 内外で揃う、 が K-δ の core。
	 *
	 * <p>
	 * v0.9.11-pre22 で「常に main fb 直結」 に変更したが、 pre23 で paradigm 変更に
	 * 伴い元の「override 尊重」 に戻している (Plan G: pre20 paradigm + 描画後 depth 復元)。
	 */
	// v0.9.11-pre28: PortalRenderer.writePortalPolygonMask / clearMainFbDepth から
	// 同じ output paradigm (= shader pack の gbuffer override 優先) を使うため、
	// package-private から public に昇格。
	public static GpuTextureView mainOutputColorView() {
		// v0.10.0-pre19 (Plan B Phase 1): RT composite paradigm の場合、
		// render() scope 内では portal RT の color view を返す。 polygon mask
		// 等 K-δ method は render() の外なので ACTIVE_RT=null → 従来動作。
		PortalRenderTarget rt = ACTIVE_RT.get();
		if (rt != null && PortalRenderer.RT_COMPOSITE_ENABLED && rt.isReady()) {
			return rt.colorView();
		}
		GpuTextureView override = RenderSystem.outputColorTextureOverride;
		if (override != null) {
			return override;
		}
		RenderTarget fb = Minecraft.getInstance().getMainRenderTarget();
		return fb != null ? fb.getColorTextureView() : null;
	}

	/**
	 * {@link #mainOutputColorView()} の depth 版。
	 *
	 * <p>
	 * v0.9.11-pre23 (Plan G): main fb の depth attachment 直結に戻した。
	 * pre21〜pre22 では PortalRenderer の専用 depth texture
	 * ({@code POLYGON_MASK_TARGET.depthView()}) を優先していたが、 異なる FBO 由来の
	 * color/depth 組み合わせが GPU の framebuffer cache で別 FBO として扱われ、
	 * polygon mask の depth=1.0 が portal world の LESS test に届かない / cache が
	 * 取り違えられる、 という症状で portal world が polygon 外に漏れる現象が
	 * 確認された (ライさん pre21/pre22 検証)。
	 *
	 * <p>
	 * pre23 では再び main fb depth を直接使う。 shader pack の cloud post-process
	 * 互換は、 portal 描画完了後に AABB 内の main fb depth を {@code MAIN_FB_BACKUP}
	 * から元の main world depth に復元することで担保する
	 * ({@link PortalRenderer#restorePortalAabbDepth} を参照)。
	 *
	 * <p>
	 * {@link RenderSystem#outputDepthTextureOverride} が non-null (= Iris が depth
	 * override を立てている稀なケース) なら override を尊重する。 通常 Iris は depth
	 * override を立てず main fb depth を直接使う設計なので、 大半は main fb の
	 * {@code getDepthAttachmentView()} を返す。
	 */
	// v0.9.11-pre28: PortalRenderer.writePortalPolygonMask / clearMainFbDepth から
	// 同じ output paradigm (= shader pack の depth override 優先) を使うため、
	// package-private から public に昇格。
	public static GpuTextureView mainOutputDepthView() {
		// v0.10.0-pre19 (Plan B Phase 1): RT composite paradigm の場合、
		// render() scope 内では portal RT の depth view を返す (= portal world の
		// LESS test が portal RT 専用の depth attachment で行われる)。 polygon
		// mask 等 K-δ method は render() の外なので ACTIVE_RT=null → 従来動作。
		PortalRenderTarget rt = ACTIVE_RT.get();
		if (rt != null && PortalRenderer.RT_COMPOSITE_ENABLED && rt.isReady()) {
			return rt.depthView();
		}
		GpuTextureView override = RenderSystem.outputDepthTextureOverride;
		if (override != null) {
			return override;
		}
		RenderTarget fb = Minecraft.getInstance().getMainRenderTarget();
		return fb != null ? fb.getDepthTextureView() : null;
	}

	/**
	 * Sky gradient を portal target に描画する（pre2 で追加）。
	 *
	 * <p>
	 * vanilla の sky pipeline ({@code POSITION_SKY}) を借りて 3D sky dome を
	 * 描く方式は uniform/shader 構成が複雑なので、pre2 では shader 不要の
	 * <strong>segmented clear</strong> 方式で実装する：portal target を縦
	 * {@link #SKY_GRADIENT_BANDS} 段に分割し、各バンドを天頂↔地平線間の補間色で
	 * {@code clearColorAndDepthTextures(rect, ...)} する。
	 *
	 * <p>
	 * <strong>仮想カメラ pitch の反映:</strong> pitch から地平線の screen Y を
	 * 計算し、地平線より上は <em>currentSkyColor</em> ↔ <em>currentHorizonColor</em>
	 * の線形補間、地平線より下は <em>currentHorizonColor</em> 一色で塗る（地平線下の
	 * 「地面」相当領域は block geometry が後段で上書きすることを期待）。
	 *
	 * <p>
	 * 16 バンドあれば段差はほぼ目視できない。気になる場合は将来 pre2.1 として
	 * 頂点色補間 quad に進化させる。
	 *
	 * <p>
	 * このメソッドは color と depth を CLEAR_DEPTH で書くので、後続の block
	 * 描画 pass は {@code shouldClear=false} で既存 color/depth を load して上書き
	 * すれば良い。
	 *
	 * <p>
	 * v0.9.11 (K-δ-step1 (a)) で呼出は暫定無効化されている (= main fb を clear
	 * すると main world の絵が消えるため)。 step1 (c) で「clear」 から
	 * 「portal 領域内だけに描画する fragment shader」 に paradigm 変更予定。
	 * メソッド本体は再利用候補として残してある。
	 */
	@SuppressWarnings("unused")
	private static void renderSkyGradient(CommandEncoder encoder, PortalRenderTarget target,
			PortalCamera virtualCamera) {
		int w = target.width();
		int h = target.height();
		if (w <= 0 || h <= 0) {
			return;
		}
		int zenith = currentSkyColor;
		int horizon = currentHorizonColor;

		// pitch convention: -90 = 真上, 0 = 水平, +90 = 真下
		// 画面 Y 上の地平線位置:
		// pitch=0 のとき画面中央 (h/2)
		// pitch=-90 のとき地平線は画面下端 (= 画面全体が空)
		// pitch=+90 のとき地平線は画面上端 (= 画面全体が地平線下)
		// 数式: horizonY = h/2 * (1 - sin(pitch))
		double pitchRad = Math.toRadians(virtualCamera.pitch);
		double sinPitch = Math.sin(pitchRad);
		int horizonY = (int) Math.round(h * 0.5 * (1.0 - sinPitch));
		if (horizonY < 0)
			horizonY = 0;
		if (horizonY > h)
			horizonY = h;

		for (int i = 0; i < SKY_GRADIENT_BANDS; i++) {
			int yStart = (i * h) / SKY_GRADIENT_BANDS;
			int yEnd = ((i + 1) * h) / SKY_GRADIENT_BANDS;
			int bandH = yEnd - yStart;
			if (bandH <= 0) {
				continue;
			}
			int yMid = yStart + bandH / 2;
			int color;
			if (yMid < horizonY) {
				// 天頂 (y=0) → 地平線 (y=horizonY) の線形補間
				float t = horizonY > 0 ? (float) yMid / (float) horizonY : 1.0f;
				color = lerpArgb(zenith, horizon, t);
			} else {
				color = horizon;
			}
			encoder.clearColorAndDepthTextures(
					target.colorTexture(), color,
					target.depthTexture(), CLEAR_DEPTH,
					0, yStart, w, bandH);
		}
	}

	private static int lerpArgb(int from, int to, float t) {
		if (t <= 0.0f)
			return from;
		if (t >= 1.0f)
			return to;
		int aF = (from >>> 24) & 0xFF;
		int rF = (from >>> 16) & 0xFF;
		int gF = (from >>> 8) & 0xFF;
		int bF = from & 0xFF;
		int aT = (to >>> 24) & 0xFF;
		int rT = (to >>> 16) & 0xFF;
		int gT = (to >>> 8) & 0xFF;
		int bT = to & 0xFF;
		int a = lerpByte(aF, aT, t);
		int r = lerpByte(rF, rT, t);
		int g = lerpByte(gF, gT, t);
		int b = lerpByte(bF, bT, t);
		return (a << 24) | (r << 16) | (g << 8) | b;
	}

	private static int lerpByte(int from, int to, float t) {
		int v = Math.round(from + (to - from) * t);
		if (v < 0)
			return 0;
		if (v > 255)
			return 255;
		return v;
	}

	private static void renderSolidClear(CommandEncoder encoder, PortalRenderTarget target) {
		encoder.clearColorAndDepthTextures(
				target.colorTexture(), COLOR_SOLID,
				target.depthTexture(), CLEAR_DEPTH);
	}

	private static void renderSkyGround(CommandEncoder encoder, PortalRenderTarget target) {
		int w = target.width();
		int h = target.height();
		if (w <= 0 || h <= 0) {
			renderSolidClear(encoder, target);
			return;
		}
		int upperHeight = h / 2;
		int lowerHeight = h - upperHeight;
		encoder.clearColorAndDepthTextures(
				target.colorTexture(), currentSkyColor,
				target.depthTexture(), CLEAR_DEPTH,
				0, 0, w, upperHeight);
		encoder.clearColorAndDepthTextures(
				target.colorTexture(), COLOR_GROUND,
				target.depthTexture(), CLEAR_DEPTH,
				0, upperHeight, w, lowerHeight);
	}

	/**
	 * vanilla {@code RenderPipelines.SOLID_BLOCK} で仮想カメラ周辺の block を
	 * portal target に描画する（戦略 Y）。
	 *
	 * <p>
	 * 手順:
	 * <ol>
	 * <li>target を sky 色で clear（block で覆われない部分が空色になる）</li>
	 * <li>{@link SimplePortalChunkBatcher} で BakedQuad を {@link MeshData}
	 * に展開</li>
	 * <li>頂点バッファ + 共有 index buffer を取得</li>
	 * <li>仮想カメラの modelView matrix を {@link DynamicUniforms} に書き込む</li>
	 * <li>{@link RenderPass} を作って vanilla shader / format で描画</li>
	 * </ol>
	 *
	 * <p>
	 * vanilla の global state（projection / fog uniform）を**読むだけ**は許容する。
	 * write はしない。
	 */
	private static void renderSolidBlocks(GpuDevice device, CommandEncoder encoder,
			ClientLevel world, PortalCamera virtualCamera, PortalRenderTarget target,
			PortalData toPortal,
			GpuBufferSlice baseProjectionSlice, ProjectionType baseProjectionType) {
		// v0.9.11 (K-δ-step1 (a)): sky gradient (= color/depth の clear) は
		// main fb への描画では使えない (= main fb には既に main world の
		// terrain pass が描画されているので、 clear すると景色が消える)。
		// step1 (c) で screen-space region check を入れた後、 sky を「clear」
		// から「portal 領域内だけに描画する fragment shader」 に paradigm 変更
		// する予定。 step1 (a) では暫定的に sky gradient 描画は skip する。
		// → 結果: portal の見えない領域は main world の景色がそのまま見える

		// (0.5) pre4-a: projection / fog uniform を先に取得する。
		// block より先に太陽（celestial）を描くため、check は bake より前で行う。
		GpuBufferSlice projection = RenderSystem.getProjectionMatrixBuffer();
		GpuBufferSlice fog = RenderSystem.getShaderFog();
		if (projection == null || fog == null) {
			// vanilla がまだ uniform を書き込んでいない frame では block も celestial も
			// 描画スキップ。sky gradient だけ見える state。
			lastBlocksRendered = 0;
			lastSolidBlocksOk = false;
			lastFailureReason = projection == null ? "no-projection" : "no-fog";
			diagLog("uniform missing",
					"projection", projection,
					"fog", fog);
			return;
		}

		// (0.6) pre33 (Plan L): polygon 内 sky 部分を vanilla POSITION_SKY pipeline
		// で「sky として」 塗り直す。 これにより shader pack ON 環境で polygon
		// 内 sky 領域が「sky」 として認識され、 main world block が透けて見える
		// pre27〜pre32 の regression が解消される。 POSITION_SKY は depth-write
		// off なので polygon mask が書いた depth=1.0 はそのまま維持され、 後続
		// の太陽/月/星/terrain 描画と整合する。
		PortalSkyRenderer.renderSky(encoder, virtualCamera, currentSkyColor);

		// (0.7) pre4-a: 太陽（と将来 pre4-b/pre5 で月・星）を描画。
		// sky gradient 上 / block の前に描く。block で隠せる位置にいる太陽は
		// 後段の block 描画で覆われる（depth test）。
		PortalCelestialRenderer.render(encoder, world, virtualCamera, target, projection);

		// (1) chunks を batch
		SimplePortalChunkBatcher.Result baked = SimplePortalChunkBatcher.bake(world, virtualCamera);

		// v0.9.11-pre40: oblique near plane clipping を block + entity 共通 scope で
		// 適用する。 RenderSystem.setProjectionMatrix で global state を上書きし、
		// vanilla の RenderLayer.draw 経由で動く entity 描画も同じ oblique projection
		// を見るようにする (= block と entity の depth 計算が整合し、 entity が
		// block の後ろに沈む pre39 bug が fix)。
		//
		// scope 外 (= sky / celestial): base projection のまま。
		Matrix4f modelView = computeModelViewMatrix(virtualCamera);
		boolean obliqueApplied = false;
		// v0.10.0-pre1: recursion 段で base に直接 restore するか、 vanilla の
		// 単一 slot backup/restore (= 旧 depth=0 only) を使うかの分岐。 baseProjectionSlice
		// が non-null なら前者 (= recursion safe)、 null なら後者 (= 既存挙動)。
		boolean useExternalBase = (baseProjectionSlice != null && baseProjectionType != null);
		GpuBufferSlice blockProjection = projection;
		if (toPortal != null) {
			Matrix4f baseProj = WorldRendererArgsCache.projection();
			if (baseProj != null) {
				Matrix4f obliqueProj = PortalObliqueProjection.compute(
						baseProj, modelView, toPortal,
						PortalObliqueProjection.DEFAULT_MARGIN_METERS);
				if (obliqueProj != null) {
					GpuBufferSlice obliqueSlice = PortalObliqueProjection.upload(obliqueProj);
					if (obliqueSlice != null) {
						if (!useExternalBase) {
							RenderSystem.backupProjectionMatrix();
						}
						RenderSystem.setProjectionMatrix(obliqueSlice, ProjectionType.PERSPECTIVE);
						obliqueApplied = true;
						blockProjection = obliqueSlice;
					}
				}
			}
		}

		// pre40: outer try-finally で oblique projection の restore を確実に行う。
		// 内側の既存構造 (= block resource setup + draw + baked.close()) はそのまま。
		try {
			if (baked == null) {
				// sky gradient + 太陽は既に描画済み。block だけスキップ。
				lastBlocksRendered = 0;
				lastSolidBlocksOk = true;
				// bake-null の原因切り分け用に、batcher 側の static 統計を含めて
				// reason に書き出す（HUD で見える）。
				// scanned: air 以外で走査した block 数（chunk loaded 範囲のみ）
				// solid: BlockRenderLayer.SOLID 判定の数
				// cutout: BlockRenderLayer.CUTOUT 判定の数
				// skipT: TRANSLUCENT/TRIPWIRE で skip した数
				lastFailureReason = String.format(
						"bake-null scanned=%d solid=%d cutout=%d skipT=%d",
						SimplePortalChunkBatcher.lastScannedBlocks(),
						SimplePortalChunkBatcher.lastSolidCount(),
						SimplePortalChunkBatcher.lastCutoutCount(),
						SimplePortalChunkBatcher.lastSkippedTranslucent());
				diagLog("bake returned null",
						"camPos", virtualCamera.position,
						"radius", SimplePortalChunkBatcher.RADIUS,
						"scanned", SimplePortalChunkBatcher.lastScannedBlocks(),
						"solid", SimplePortalChunkBatcher.lastSolidCount(),
						"cutout", SimplePortalChunkBatcher.lastCutoutCount(),
						"skipT", SimplePortalChunkBatcher.lastSkippedTranslucent());
				// pre40: bake-null でも entity は描画する (= 元の switch case 構造と
				// 整合)。
				PortalEntityRenderer.render(world, virtualCamera, target);
				return;
			}

			try {

				// (3) 共通リソースを 1 回だけ揃える（SOLID/CUTOUT 両 pass で再利用）
				DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
				GpuBufferSlice transforms = uniforms.writeTransform(
						modelView,
						new Vector4f(1.0f, 1.0f, 1.0f, 1.0f),
						new Vector3f(0.0f, 0.0f, 0.0f),
						new Matrix4f());

				Minecraft client = Minecraft.getInstance();
				TextureManager textureManager = client.getTextureManager();
				AbstractTexture blockAtlas = textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS);
				GpuTextureView atlasView;
				GpuSampler atlasSampler;
				try {
					atlasView = blockAtlas.getTextureView();
					atlasSampler = blockAtlas.getSampler();
				} catch (IllegalStateException e) {
					lastBlocksRendered = 0;
					lastSolidBlocksOk = false;
					lastFailureReason = "atlas-not-ready";
					diagLog("block atlas not ready", "ex", e.getMessage());
					PortalEntityRenderer.render(world, virtualCamera, target);
					return;
				}

				LightTexture lightmap = client.gameRenderer.lightTexture();
				GpuTextureView lightmapView = lightmap.getTextureView();
				GpuSampler lightmapSampler = resolveLightmapSampler();
				if (lightmapSampler == null) {
					lastBlocksRendered = 0;
					lastSolidBlocksOk = false;
					lastFailureReason = "no-lightmap-sampler";
					diagLog("lightmap sampler creation failed");
					PortalEntityRenderer.render(world, virtualCamera, target);
					return;
				}

				// (4) layer ごとに別 RenderPass を発行する（multi-pass）。
				// SOLID → CUTOUT の順。両 pass とも同じ depth target に書くので、
				// SOLID で書いた depth を CUTOUT pass が depth test に使え、cutout
				// の重なり順が SOLID と整合する。
				//
				// pre2 修正: 既に renderSkyGradient で color と depth を 16 段
				// segmented clear したので、両 pass とも shouldClear=false で
				// 既存内容を load する。これにより block で覆われない領域に
				// sky gradient が残る。
				boolean drewAny = false;
				int drawnIndices = 0;

				MeshData solidBuilt = baked.solidBuilt();
				if (solidBuilt != null) {
					drawnIndices += drawLayerPass(
							encoder, target, solidBuilt,
							SimplePortalPipeline.solid(),
							transforms, blockProjection, fog,
							atlasView, atlasSampler, lightmapView, lightmapSampler,
							false,
							"SimplePortalWorldRenderer/SOLID");
					drewAny = true;
				}

				MeshData cutoutBuilt = baked.cutoutBuilt();
				if (cutoutBuilt != null) {
					drawnIndices += drawLayerPass(
							encoder, target, cutoutBuilt,
							SimplePortalPipeline.cutout(),
							transforms, blockProjection, fog,
							atlasView, atlasSampler, lightmapView, lightmapSampler,
							false,
							"SimplePortalWorldRenderer/CUTOUT");
					drewAny = true;
				}

				// v0.9.11-pre40: entity 描画を block と同じ oblique scope 内で行う。
				// vanilla の RenderLayer.draw 経由は global projection を読むので、
				// setProjectionMatrix で global を oblique に override 中に呼ぶ必要がある。
				PortalEntityRenderer.render(world, virtualCamera, target);

				if (!drewAny || drawnIndices == 0) {
					// sky gradient で既に塗っているので追加 clear は不要。
					lastBlocksRendered = 0;
					lastSolidBlocksOk = true;
					lastFailureReason = "no-indices";
					diagLog("indexCount<=0",
							"solidBlocks", baked.solidBlocksRendered(),
							"cutoutBlocks", baked.cutoutBlocksRendered());
					return;
				}

				lastBlocksRendered = baked.totalBlocksRendered();
				lastSolidBlocksOk = true;
				lastFailureReason = "ok";
				diagLog("draw ok",
						"solidBlocks", baked.solidBlocksRendered(),
						"cutoutBlocks", baked.cutoutBlocksRendered(),
						"totalIndices", drawnIndices);
			} catch (Throwable t) {
				RenderingPortalMod.LOGGER.error("renderSolidBlocks failed", t);
				lastSolidBlocksOk = false;
				lastFailureReason = "exception:" + t.getClass().getSimpleName();
			} finally {
				baked.close();
			}
		} finally {
			// pre40: oblique projection scope を確実に閉じる。 例外で抜けても
			// global state を restore する (= 後続フレームの portal 描画に影響しない)。
			//
			// v0.10.0-pre1: useExternalBase なら recursion stack 上の親段の
			// projection slice (= baseProjectionSlice) に直接 restore する。
			// vanilla の単一 slot backup/restore は使わない。 これにより
			// nested recursion で stack が壊れない。
			if (obliqueApplied) {
				if (useExternalBase) {
					RenderSystem.setProjectionMatrix(baseProjectionSlice, baseProjectionType);
				} else {
					RenderSystem.restoreProjectionMatrix();
				}
			}
		}
	}

	/**
	 * 1 つの layer 分の {@link MeshData} を {@link RenderPass} 1 回で描画する
	 * ヘルパ。複数 layer 分の RenderPass を順次発行する場合に呼ぶ。
	 *
	 * <p>
	 * {@code shouldClear} が {@code true} のときだけ pass の {@code clearColor} /
	 * {@code clearDepth} を {@link #currentSkyColor} / {@link #CLEAR_DEPTH} に設定する。
	 * 後続 pass は {@code shouldClear=false} で既存内容を load する。
	 * {@code currentSkyColor} は {@link #render} 冒頭で
	 * {@link #computeSkyClearColor} により毎フレーム更新される。
	 *
	 * @return 実際に描画した index 数（0 なら何も描画されていない）。
	 */
	private static int drawLayerPass(
			CommandEncoder encoder,
			PortalRenderTarget target,
			MeshData built,
			RenderPipeline pipeline,
			GpuBufferSlice transforms,
			GpuBufferSlice projection,
			GpuBufferSlice fog,
			GpuTextureView atlasView, GpuSampler atlasSampler,
			GpuTextureView lightmapView, GpuSampler lightmapSampler,
			boolean shouldClear,
			String passName) {
		MeshData.DrawState params = built.drawState();
		int indexCount = params.indexCount();
		VertexFormat.Mode drawMode = params.mode();
		if (indexCount <= 0) {
			// この pass で draw しないが、shouldClear=true で呼ばれた場合は
			// caller が次の pass で clear するなり明示 clear するなりに任せる。
			return 0;
		}

		VertexFormat format = DefaultVertexFormat.BLOCK;
		GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());

		RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
		GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
		VertexFormat.IndexType indexType = sharedIndices.type();

		// v0.9.11 (K-δ-step1 (a)): main fb に直接描画する。 shouldClear=true は
		// portal target を消したい時に使っていた API だが、 main fb に対して clear
		// すると main world の絵が消える (= 致命的)。 K-δ では常に
		// shouldClear=false 強制 (= 既存 color/depth を load して上書き)。
		// step1 (c) 以降は clear ではなく fragment shader で portal 領域外を
		// discard する paradigm に切替。
		OptionalInt clearColor = OptionalInt.empty();
		OptionalDouble clearDepth = OptionalDouble.empty();

		GpuTextureView outColor = mainOutputColorView();
		GpuTextureView outDepth = mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			diagLog("main fb view unavailable",
					"outColor", outColor,
					"outDepth", outDepth);
			return 0;
		}

		try (RenderPass pass = encoder.createRenderPass(
				() -> passName,
				outColor, clearColor,
				outDepth, clearDepth)) {
			pass.setPipeline(pipeline);
			// v0.9.11-pre24 (Plan T): portal の screen-space AABB に scissor を設定。
			// AABB 外の main fb depth は portal mod が触らない元 main world depth なので、
			// portal world block fragment.z が偶然 main world block depth より小さい場合に
			// LESS test を通過してしまい、 main world block の手前に「漏れて」 2 重描画
			// + ジャギーが発生する。 scissor で AABB 外への fragment 発行を GPU レベルで
			// 止めて、 漏れを構造的に防ぐ。
			com.renderingportal.client.render.PortalRenderer.ScreenRect scissor = com.renderingportal.client.render.PortalRenderer
					.currentScissor();
			if (scissor != null) {
				pass.enableScissor(scissor.x(), scissor.y(), scissor.w(), scissor.h());
			}
			pass.bindTexture("Sampler0", atlasView, atlasSampler);
			pass.bindTexture("Sampler2", lightmapView, lightmapSampler);
			pass.setUniform("DynamicTransforms", transforms);
			pass.setUniform("Projection", projection);
			pass.setUniform("Fog", fog);
			pass.setVertexBuffer(0, vertexBuffer);
			pass.setIndexBuffer(indexBuffer, indexType);
			pass.drawIndexed(0, 0, indexCount, 1);
		}
		return indexCount;
	}

	/**
	 * 仮想カメラの view matrix を構築。
	 *
	 * <p>
	 * vanilla の Camera 系では
	 * 
	 * <pre>
	 * modelView = rotateX(pitch) * rotateY(yaw + 180) * translate(-cameraPos)
	 * </pre>
	 * 
	 * の構成で world → camera 空間変換を作る。{@code yaw + 180} は Minecraft の
	 * yaw が「+Z 方向 = south = yaw 0」基準で、camera 前方向を -Z（OpenGL 慣習）
	 * に合わせるための補正。
	 *
	 * <p>
	 * {@code BlockPos} は world coord そのままで {@code BufferBuilder} に流して
	 * いるので、ここで translate(-cameraPos) して camera 空間に持ち込む。
	 */
	private static Matrix4f computeModelViewMatrix(PortalCamera virtualCamera) {
		Matrix4f mat = new Matrix4f();
		mat.rotateX((float) Math.toRadians(virtualCamera.pitch));
		mat.rotateY((float) Math.toRadians(virtualCamera.yaw + 180.0f));
		mat.translate(
				-(float) virtualCamera.position.x,
				-(float) virtualCamera.position.y,
				-(float) virtualCamera.position.z);
		return mat;
	}
}
