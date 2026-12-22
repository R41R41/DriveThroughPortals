package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.render.PortalCamera;
import com.renderingportal.client.render.PortalRenderTarget;
import com.renderingportal.client.render.PortalRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.MoonPhase;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * Portal target に太陽・月・星などの「天球要素」を描画する renderer。
 *
 * <h2>概要 (v0.9.6-pre5 時点)</h2>
 * 太陽 + 月 (8 月相) + 星空 (1500 quads) を実装。
 * <ul>
 *   <li>太陽・月: {@link RenderPipelines#CELESTIAL} pipeline を借用し、
 *       {@link AtlasIds#CELESTIALS} atlas 上の {@code sun} / {@code moon/<phase>} sprite を
 *       貼った quad を仮想カメラから見た天球上 (100m) に配置する。</li>
 *   <li>星空: vanilla {@code SkyRendering.createStars} と完全に同じ
 *       {@code Random.create(10842L)} seed・1500 個の {@code POSITION} only quad を
 *       100m 球面上に配置（{@link #createStars} で 1 度だけ生成して GPU buffer に cache）。
 *       描画は {@link RenderPipelines#STARS} pipeline で {@code starBrightness}
 *       を {@code ColorModulator.rgba} に流して半透明合成する。</li>
 * </ul>
 *
 * <p>太陽・月の方位は時間帯によって 1 日 1 周する：
 * vanilla 流に Y(-90°) → X(skyAngle*360°) の rotation を view matrix に
 * 後付けする。skyAngle は {@link ClientLevel#getDayTime()} ベースで
 * vanilla {@code LunarWorldView.getSkyAngle} 公式に従って計算する。
 * 月は太陽と同じ rotation chain だが quad y を負にすることで天球の反対側に
 * 配置 → 真昼は月が地平線下、真夜中は月が天頂付近に来る。
 *
 * <p>月相は {@link EnvironmentAttributes#MOON_PHASE} で仮想カメラ位置を
 * 評価して取得（失敗時は {@link MoonPhase#FULL_MOON} fallback）。
 * 各 phase の sprite ID は {@code moon/<phase.asString()>} 形式
 * （例: {@code moon/full_moon}）で celestials atlas から引く。
 *
 * <h2>描画順</h2>
 * <ol>
 *   <li>{@link SimplePortalWorldRenderer#renderSkyGradient} (color/depth clear)</li>
 *   <li><strong>{@link #render} ← 本クラス（太陽 → 月 → 星空）</strong></li>
 *   <li>SOLID block</li>
 *   <li>CUTOUT block</li>
 * </ol>
 * 太陽・月・星は depth write off の pipeline を借用するので、後段の block 描画で
 * 太陽・月・星より手前にある block の color が上書きする → 天体が block で隠れて見える。
 *
 * <h2>v0.9.6 後続</h2>
 * <ul>
 *   <li>pre6: 雲（skip 予定 - 戦略 X v0.9.10 で書き直す）</li>
 *   <li>戦略 X (v0.9.10): 自作 shader で全部書き直し（shader pack 完全独立化）</li>
 * </ul>
 *
 * <h2>制約</h2>
 * <ul>
 *   <li>太陽・月の alpha (昼夜での透明度) は未対応。常に alpha=1.0 で描画。
 *       真昼に月が地平線下に隠れるのは位置で実現するが、 黄昏時に月が
 *       薄れる挙動は未対応。</li>
 *   <li>vanilla の sky の太陽サイズ補正係数（biome 効果など）は無視。</li>
 *   <li>End / Nether 等での太陽・月非表示判定は未実装（常に描画される）。</li>
 * </ul>
 */
public final class PortalCelestialRenderer {

	/**
	 * vanilla の {@code SkyRendering.SUN_TEXTURE} と同一。
	 * これは {@link AtlasIds#CELESTIALS} atlas 上の sprite ID であり、
	 * 個別 PNG ファイルの path ではない（path だと TextureManager から取得できる
	 * ものの atlas 経由の正しい sprite UV にならない）。
	 */
	private static final Identifier SUN_SPRITE_ID = Identifier.withDefaultNamespace("sun");

	/**
	 * 月の sprite ID prefix。{@code Atlases.CELESTIALS} は
	 * {@code assets/minecraft/atlases/celestials.json} で
	 * {@code environment/celestial/} ディレクトリ全体を prefix="" で取り込むので、
	 * {@code environment/celestial/moon/full_moon.png} は sprite ID
	 * {@code minecraft:moon/full_moon} になる。
	 *
	 * <p>各 phase の {@link MoonPhase#getSerializedName()} は file 名と一致する
	 * （例: {@code FULL_MOON.asString() == "full_moon"}）。
	 */
	private static final String MOON_SPRITE_ID_PREFIX = "moon/";

	/**
	 * 太陽・月の天球距離 (modelView の translate Y 値, 単位 m)。
	 * 月も {@code +MOON_DISTANCE}（太陽と同じ向き）に置き、{@code rotateX} に
	 * {@code +π} を加えることで太陽の真反対側に配置する（vanilla 互換）。
	 * 天球反対側 (-Y) に置くと quad 法線が反転して back-face cull で消えるため。
	 */
	private static final float SUN_DISTANCE = 100.0f;
	private static final float MOON_DISTANCE = 100.0f;
	/** 太陽 quad のサイズ (片側、単位 m → 30x30m)。 */
	private static final float SUN_SIZE = 30.0f;
	/** 月 quad のサイズ (片側、単位 m → 20x20m, vanilla 互換)。 */
	private static final float MOON_SIZE = 20.0f;

	/**
	 * pre4-a.3 で導入したデバッグフラグ：太陽 quad を仮想カメラの真正面に
	 * 強制配置し、赤くティントする。
	 *
	 * <p><strong>pre4-a.4 で確定:</strong> このフラグ {@code true} かつ
	 * vanilla 流の rendering（celestials atlas + POSITION_TEXTURE +
	 * bindDefaultUniforms）に修正したところ、 portal 中央に赤い太陽が
	 * 確かに見えた → pipeline / texture / vertex / uniform は全て正常。
	 *
	 * <p>pre4-a.5 では {@code false} に戻して、 通常モードの rotation chain
	 * (pitch / yaw+180 / Y(-90°) / X(skyAngle*2π) / T(0,100,0) / S(30,1,30))
	 * が時刻と仮想カメラ向きを反映できるか検証する。
	 */
	public static final boolean DEBUG_FORCE_VISIBLE = false;

	/** HUD 用：直近フレームで使った skyAngle (0..1)。 */
	private static volatile float lastSkyAngle = 0.0f;
	/** HUD 用：直近フレームで太陽 RenderPass が成功したか。 */
	private static volatile boolean lastSunRendered = false;
	/** HUD 用：直近フレームの太陽の失敗理由 / "ok"。 */
	private static volatile String lastFailReason = "init";
	/** HUD 用：直近フレームで月 RenderPass が成功したか。 */
	private static volatile boolean lastMoonRendered = false;
	/** HUD 用：直近フレームの月の失敗理由 / "ok"。 */
	private static volatile String lastMoonFailReason = "init";
	/** HUD 用：直近フレームで使った {@link MoonPhase}（asString()）。 */
	private static volatile String lastMoonPhase = "?";
	/** HUD 用：直近フレームの timeOfDay (vanilla {@code World.getTimeOfDay()})。 */
	private static volatile long lastTimeOfDay = 0L;
	/** HUD 用：直近フレームで星空 RenderPass が成功したか。 */
	private static volatile boolean lastStarsRendered = false;
	/** HUD 用：直近フレームの星空の失敗理由 / "ok"。 */
	private static volatile String lastStarsFailReason = "init";
	/** HUD 用：直近フレームの星空 brightness (0..1)。 */
	private static volatile float lastStarsBrightness = 0.0f;

	/**
	 * 星空 quad mesh の cached GPU vertex buffer。
	 * vanilla {@code SkyRendering.createStars} と同じ {@code Random.create(10842L)}
	 * seed で 1500 quad を初回 {@link #renderStars} 呼び出し時に 1 度だけ生成して
	 * 以降使い回す（位置は時間に依存しないため 1 回作れば十分）。
	 *
	 * <p>世界遷移など何があっても再生成しないが、 vanilla も同じく singleton な
	 * shape index buffer を使い回すので問題なし。
	 */
	private static volatile GpuBuffer starVertexBuffer = null;
	/** 星空 mesh の index 個数（{@code QUADS} → triangle index = 6 * 1500 程度）。 */
	private static volatile int starIndexCount = 0;

	/** 診断ログの throttling。 */
	private static volatile long lastDiagLogNanos = 0L;
	private static final long DIAG_LOG_INTERVAL_NANOS = 2_000_000_000L;

	private PortalCelestialRenderer() {
	}

	public static float lastSkyAngle() {
		return lastSkyAngle;
	}

	public static boolean lastSunRendered() {
		return lastSunRendered;
	}

	public static String lastFailReason() {
		return lastFailReason;
	}

	public static long lastTimeOfDay() {
		return lastTimeOfDay;
	}

	public static boolean lastMoonRendered() {
		return lastMoonRendered;
	}

	public static String lastMoonFailReason() {
		return lastMoonFailReason;
	}

	public static String lastMoonPhase() {
		return lastMoonPhase;
	}

	public static boolean lastStarsRendered() {
		return lastStarsRendered;
	}

	public static String lastStarsFailReason() {
		return lastStarsFailReason;
	}

	public static float lastStarsBrightness() {
		return lastStarsBrightness;
	}

	/**
	 * 太陽（および将来 pre4-b/pre5 で月・星）を portal target に描画する。
	 *
	 * <p>呼び出し側 ({@link SimplePortalWorldRenderer#renderSolidBlocks}) は
	 * sky gradient の clear 後 / block 描画の前にこのメソッドを呼ぶこと。
	 * このメソッド自体は color / depth を clear せず、既存の sky gradient
	 * 上に「太陽 quad」だけを上書きする。
	 *
	 * @param projection vanilla が現フレームで書き込んだ Projection uniform。
	 *                   {@link RenderSystem#getProjectionMatrixBuffer()} を caller 側で
	 *                   取得して渡す。
	 */
	public static void render(
			CommandEncoder encoder,
			ClientLevel world,
			PortalCamera virtualCamera,
			PortalRenderTarget target,
			GpuBufferSlice projection) {
		if (encoder == null || world == null || virtualCamera == null || target == null) {
			lastSunRendered = false;
			lastFailReason = "null-arg";
			return;
		}
		if (projection == null) {
			lastSunRendered = false;
			lastFailReason = "no-projection";
			return;
		}
		float skyAngle = computeSkyAngle(world, virtualCamera);
		lastSkyAngle = skyAngle;
		try {
			renderSun(encoder, world, virtualCamera, target, projection, skyAngle);
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("PortalCelestialRenderer.renderSun failed", t);
			lastSunRendered = false;
			lastFailReason = "exception:" + t.getClass().getSimpleName();
		}
		try {
			renderMoon(encoder, world, virtualCamera, target, projection, skyAngle);
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("PortalCelestialRenderer.renderMoon failed", t);
			lastMoonRendered = false;
			lastMoonFailReason = "exception:" + t.getClass().getSimpleName();
		}
		try {
			renderStars(encoder, world, virtualCamera, target, projection, skyAngle);
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("PortalCelestialRenderer.renderStars failed", t);
			lastStarsRendered = false;
			lastStarsFailReason = "exception:" + t.getClass().getSimpleName();
		}
	}

	private static void renderSun(
			CommandEncoder encoder,
			ClientLevel world,
			PortalCamera virtualCamera,
			PortalRenderTarget target,
			GpuBufferSlice projection,
			float skyAngle) {
		// vanilla の SkyRendering.renderSun を仮想カメラ向けに移植する。
		// 1. celestials atlas を取得して "sun" sprite の UV 範囲を取り出す。
		Minecraft client = Minecraft.getInstance();
		TextureAtlas atlas;
		try {
			atlas = client.getAtlasManager().getAtlasOrThrow(AtlasIds.CELESTIALS);
		} catch (Throwable t) {
			lastSunRendered = false;
			lastFailReason = "no-atlas";
			diagLog("celestials atlas lookup failed", "ex", t.getClass().getSimpleName(), "msg", t.getMessage());
			return;
		}
		TextureAtlasSprite sprite = atlas.getSprite(SUN_SPRITE_ID);
		if (sprite == null) {
			lastSunRendered = false;
			lastFailReason = "no-sprite";
			return;
		}
		float u0 = sprite.getU0();
		float u1 = sprite.getU1();
		float v0 = sprite.getV0();
		float v1 = sprite.getV1();

		GpuTextureView atlasView;
		GpuSampler atlasSampler;
		try {
			atlasView = atlas.getTextureView();
			atlasSampler = atlas.getSampler();
		} catch (IllegalStateException e) {
			lastSunRendered = false;
			lastFailReason = "atlas-not-ready";
			diagLog("celestials atlas not ready", "ex", e.getMessage());
			return;
		}

		// 2. modelView 行列構築。
		// vanilla の chain (renderCelestialBodies → renderSun):
		//   global_modelView * R_Y(-90°) * R_X(sunAngle radian) * T(0,100,0) * S(30,1,30)
		// portal 用には global_modelView を「仮想カメラの view matrix」に差し替える。
		//
		// !!! 重要 !!! sunAngle の単位は radian（vanilla state.sunAngle = SUN_ANGLE_VISUAL [deg] * π/180）。
		// computeSkyAngle は 0..1（1 周）を返すので 2π を掛けて radian にする。
		Matrix4f modelView = new Matrix4f();
		Vector4f tint;
		if (DEBUG_FORCE_VISIBLE) {
			// debug: 仮想カメラの pitch/yaw/skyAngle を全て無視して、
			// ただ R_X(-90°) で unit quad を XY 平面に立てて translate(0,100,0)。
			// → camera 前方 100m に 30x30 m の赤い太陽。
			modelView.rotate((float) Math.toRadians(-90.0f), 1.0f, 0.0f, 0.0f);
			modelView.translate(0.0f, 100.0f, 0.0f);
			modelView.scale(30.0f, 1.0f, 30.0f);
			// 値 > 1 で shader 内 clamp されるが、 fragColor = tex * vertex_color * ColorModulator
			// なので赤チャンネルだけ強調 = 赤い太陽。
			tint = new Vector4f(2.0f, 0.4f, 0.4f, 1.0f);
		} else {
			// v0.9.11-pre18: applyKDeltaCelestialChain で virtual camera view *
			// celestial_chain を組み立てる。 vsh の真の chain (= 1.21.11 vanilla
			// shader source 確認済み) は `ProjMat * ModelViewMat * Position` のみで、
			// `ModelViewMat` は DynamicTransforms UBO の field なので、 我々が
			// 書き込んだ値が **そのまま** `ModelViewMat` になる (= playerView は
			// 二重 bind されない)。 詳細は applyKDeltaCelestialChain Javadoc 参照。
			//
			// pre17 では誤った「playerView 二重 bind」 仮説で `inverse(playerView)`
			// を入れた結果、 sun が screen 中心に張り付いた。 pre18 で正解の
			// `virtualView * sun_chain` (= pre15 と同式) に戻す。
			Matrix4f sunChain = new Matrix4f();
			sunChain.rotate((float) Math.toRadians(-90.0f), 0.0f, 1.0f, 0.0f);
			sunChain.rotate((float) (skyAngle * 2.0 * Math.PI), 1.0f, 0.0f, 0.0f);
			sunChain.translate(0.0f, SUN_DISTANCE, 0.0f);
			sunChain.scale(SUN_SIZE, 1.0f, SUN_SIZE);
			modelView = applyKDeltaCelestialChain(sunChain, virtualCamera);
			tint = new Vector4f(1.0f, 1.0f, 1.0f, 1.0f);
		}

		DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
		GpuBufferSlice transforms = uniforms.writeTransform(
				modelView,
				tint,
				new Vector3f(0.0f, 0.0f, 0.0f),
				new Matrix4f());

		// 3. unit quad を構築（vanilla: VertexFormats.POSITION_TEXTURE, color 無し）。
		ByteBufferBuilder allocator = new ByteBufferBuilder(
				DefaultVertexFormat.POSITION_TEX.getVertexSize() * 4);
		BufferBuilder builder;
		try {
			builder = new BufferBuilder(allocator, VertexFormat.Mode.QUADS,
					DefaultVertexFormat.POSITION_TEX);
		} catch (Throwable t) {
			allocator.close();
			lastSunRendered = false;
			lastFailReason = "builder-init";
			return;
		}

		// vanilla SkyRendering.createQuadVertexBuffer と同じ vertex 配置 (-1, 0, ±1)。
		// matrix 側で translate(0,100,0) + scale(30,1,30) するので、 GPU 上では
		// (-30, +100, ±30) の平面（高さ 100m, 30x30 m）になる。
		builder.addVertex(-1.0f, 0.0f, -1.0f).setUv(u0, v0);
		builder.addVertex(+1.0f, 0.0f, -1.0f).setUv(u1, v0);
		builder.addVertex(+1.0f, 0.0f, +1.0f).setUv(u1, v1);
		builder.addVertex(-1.0f, 0.0f, +1.0f).setUv(u0, v1);

		MeshData built;
		try {
			built = builder.build();
		} catch (Throwable t) {
			allocator.close();
			lastSunRendered = false;
			lastFailReason = "build-failed";
			diagLog("sun BufferBuilder.endNullable failed", "ex", t.getClass().getSimpleName());
			return;
		}
		if (built == null) {
			allocator.close();
			lastSunRendered = false;
			lastFailReason = "buffer-empty";
			return;
		}

		try {
			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				lastSunRendered = false;
				lastFailReason = "no-indices";
				return;
			}
			VertexFormat format = DefaultVertexFormat.POSITION_TEX;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			// 4. RenderPass。 vanilla SkyRendering.renderSun と完全に同じ流れで:
			//    - pipeline 設定
			//    - bindDefaultUniforms(pass) ← Projection / Globals / Fog などを束ねて bind
			//    - DynamicTransforms uniform
			//    - atlas texture を Sampler0 に bind
			GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
			GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
			if (outColor == null || outDepth == null) {
				lastSunRendered = false;
				lastFailReason = "no-main-fb";
				return;
			}
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalCelestial/Sun",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(RenderPipelines.CELESTIAL);
				PortalRenderer.ScreenRect scissor = PortalRenderer.currentScissor();
				if (scissor != null) {
					pass.enableScissor(scissor.x(), scissor.y(), scissor.w(), scissor.h());
				}
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transforms);
				pass.bindTexture("Sampler0", atlasView, atlasSampler);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}
			lastSunRendered = true;
			lastFailReason = "ok";
		} finally {
			built.close();
			allocator.close();
		}
	}

	/**
	 * 月を portal target に描画する。
	 *
	 * <p>{@link #renderSun} とほぼ同じ流れ:
	 * <ol>
	 *   <li>仮想カメラ位置の {@link EnvironmentAttributes#MOON_PHASE} で
	 *       現在の {@link MoonPhase} を取得（Nether/End 等の戻り値が
	 *       {@code null} の dimension では fallback として {@code FULL_MOON}）。</li>
	 *   <li>{@code Atlases.CELESTIALS} 上の sprite ID
	 *       {@code moon/<phase.asString()>} を引いて UV 範囲を取得。</li>
	 *   <li>vanilla 互換の rotation chain を適用。
	 *       <strong>太陽と同じ {@code translate(0, +MOON_DISTANCE, 0)}</strong> で
	 *       quad を上空に置きつつ、{@code rotateX} だけ {@code skyAngle*2π + π}
	 *       にすることで「太陽の真反対側 (天球 180°)」に配置される。
	 *       これは vanilla {@code SkyRendering.renderMoon} の実装と完全に等価で、
	 *       quad の法線方向が常に太陽と同じ {@code -Y} 向き → camera から見て
	 *       front face になるので back-face culling で消えない。</li>
	 *   <li>scale は {@code (MOON_SIZE, 1, MOON_SIZE)}（= 20×20m, vanilla 互換）。</li>
	 *   <li>vertex は太陽と同じ unit quad。texture UV は phase ごとに異なる
	 *       sprite UV を使うので月相が反映される。</li>
	 * </ol>
	 *
	 * <p>太陽との違い:
	 * <ul>
	 *   <li>{@code rotateX} の角度が {@code +π} ズレる（→ 太陽の真反対）。</li>
	 *   <li>sprite が phase 依存（8 種類のうち 1 つ）。</li>
	 *   <li>サイズが 20×20m（太陽は 30×30m）。</li>
	 * </ul>
	 *
	 * <p><strong>v0.9.6-pre4-b.1 で修正:</strong> pre4-b 初版では
	 * {@code translate(0, -MOON_DISTANCE, 0)} で「天球の反対側」に置く方式を採ったが、
	 * これだと quad の法線方向が太陽と逆 (+Y) になり、camera から見て back face
	 * になるため {@code POSITION_TEX_COLOR_CELESTIAL} pipeline の back-face cull で
	 * 完全に消えていた（HUD では ok 表示されるが画面に何も出ない）。
	 *
	 * <p>{@code DEBUG_FORCE_VISIBLE} は今のところ太陽だけで使う。
	 * 月の検証用 debug は将来必要になったら追加。
	 */
	private static void renderMoon(
			CommandEncoder encoder,
			ClientLevel world,
			PortalCamera virtualCamera,
			PortalRenderTarget target,
			GpuBufferSlice projection,
			float skyAngle) {
		// 1. 月相を取得。
		MoonPhase phase = computeMoonPhase(world, virtualCamera);
		lastMoonPhase = phase.getSerializedName();

		// 2. celestials atlas から月相 sprite を引く。
		Minecraft client = Minecraft.getInstance();
		TextureAtlas atlas;
		try {
			atlas = client.getAtlasManager().getAtlasOrThrow(AtlasIds.CELESTIALS);
		} catch (Throwable t) {
			lastMoonRendered = false;
			lastMoonFailReason = "no-atlas";
			diagLog("celestials atlas lookup failed (moon)", "ex", t.getClass().getSimpleName(), "msg", t.getMessage());
			return;
		}
		Identifier moonSpriteId = Identifier.withDefaultNamespace(MOON_SPRITE_ID_PREFIX + phase.getSerializedName());
		TextureAtlasSprite sprite = atlas.getSprite(moonSpriteId);
		if (sprite == null) {
			lastMoonRendered = false;
			lastMoonFailReason = "no-sprite:" + phase.getSerializedName();
			return;
		}
		float u0 = sprite.getU0();
		float u1 = sprite.getU1();
		float v0 = sprite.getV0();
		float v1 = sprite.getV1();

		GpuTextureView atlasView;
		GpuSampler atlasSampler;
		try {
			atlasView = atlas.getTextureView();
			atlasSampler = atlas.getSampler();
		} catch (IllegalStateException e) {
			lastMoonRendered = false;
			lastMoonFailReason = "atlas-not-ready";
			diagLog("celestials atlas not ready (moon)", "ex", e.getMessage());
			return;
		}

		// 3. modelView。 太陽と同じ vertex 配置 (y=+MOON_DISTANCE) を使い、
		// rotateX だけ +π ズラすことで太陽の真反対に配置する。
		// y=+MOON_DISTANCE 配置にすることで quad 法線方向 (-Y) が太陽と一致し、
		// back-face culling で消えない。
		// v0.9.11-pre18: applyKDeltaCelestialChain で virtual camera view *
		// celestial_chain を組み立てる (= pre15 と同式)。 詳細は helper の Javadoc 参照。
		float moonAngleRad = (float) (skyAngle * 2.0 * Math.PI + Math.PI);
		Matrix4f moonChain = new Matrix4f();
		moonChain.rotate((float) Math.toRadians(-90.0f), 0.0f, 1.0f, 0.0f);
		moonChain.rotate(moonAngleRad, 1.0f, 0.0f, 0.0f);
		moonChain.translate(0.0f, MOON_DISTANCE, 0.0f);
		moonChain.scale(MOON_SIZE, 1.0f, MOON_SIZE);
		Matrix4f modelView = applyKDeltaCelestialChain(moonChain, virtualCamera);

		Vector4f tint = new Vector4f(1.0f, 1.0f, 1.0f, 1.0f);

		DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
		GpuBufferSlice transforms = uniforms.writeTransform(
				modelView,
				tint,
				new Vector3f(0.0f, 0.0f, 0.0f),
				new Matrix4f());

		// 4. unit quad を構築。 太陽と同じ vertex 配置だが UV は phase 別 sprite。
		ByteBufferBuilder allocator = new ByteBufferBuilder(
				DefaultVertexFormat.POSITION_TEX.getVertexSize() * 4);
		BufferBuilder builder;
		try {
			builder = new BufferBuilder(allocator, VertexFormat.Mode.QUADS,
					DefaultVertexFormat.POSITION_TEX);
		} catch (Throwable t) {
			allocator.close();
			lastMoonRendered = false;
			lastMoonFailReason = "builder-init";
			return;
		}

		// vanilla createMoonPhases は sun の UV を U/V 両方反転 (= 180° 回転) している。
		// renderCelestialBodies で sun と moon の rotateX が独立 (sunAngle / moonAngle =
		// sunAngle + π) のため、太陽が天頂を向いている向きを基準にすると月は天底側を
		// 向いて配置される → sprite を 180° 回転しないと月相が上下左右逆に見える。
		// 私の rotation chain も同様 (skyAngle*2π と skyAngle*2π+π) なので、ここでも
		// vanilla 互換で UV を反転する。
		builder.addVertex(-1.0f, 0.0f, -1.0f).setUv(u1, v1);
		builder.addVertex(+1.0f, 0.0f, -1.0f).setUv(u0, v1);
		builder.addVertex(+1.0f, 0.0f, +1.0f).setUv(u0, v0);
		builder.addVertex(-1.0f, 0.0f, +1.0f).setUv(u1, v0);

		MeshData built;
		try {
			built = builder.build();
		} catch (Throwable t) {
			allocator.close();
			lastMoonRendered = false;
			lastMoonFailReason = "build-failed";
			diagLog("moon BufferBuilder.endNullable failed", "ex", t.getClass().getSimpleName());
			return;
		}
		if (built == null) {
			allocator.close();
			lastMoonRendered = false;
			lastMoonFailReason = "buffer-empty";
			return;
		}

		try {
			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				lastMoonRendered = false;
				lastMoonFailReason = "no-indices";
				return;
			}
			VertexFormat format = DefaultVertexFormat.POSITION_TEX;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
			GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
			if (outColor == null || outDepth == null) {
				lastMoonRendered = false;
				lastMoonFailReason = "no-main-fb";
				return;
			}
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalCelestial/Moon",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(RenderPipelines.CELESTIAL);
				PortalRenderer.ScreenRect scissor = PortalRenderer.currentScissor();
				if (scissor != null) {
					pass.enableScissor(scissor.x(), scissor.y(), scissor.w(), scissor.h());
				}
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transforms);
				pass.bindTexture("Sampler0", atlasView, atlasSampler);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}
			lastMoonRendered = true;
			lastMoonFailReason = "ok";
		} finally {
			built.close();
			allocator.close();
		}
	}

	/**
	 * 星空を portal target に描画する（v0.9.6-pre5）。
	 *
	 * <p>vanilla {@code SkyRendering.renderCelestialBodies} の最終ステップ:
	 * <pre>
	 *   if (starBrightness &gt; 0) {
	 *     push
	 *     rotateX(starAngle)
	 *     renderStars(starBrightness)
	 *     pop
	 *   }
	 * </pre>
	 * を仮想カメラ向けに移植する。
	 *
	 * <h3>brightness / angle の取得</h3>
	 * 仮想カメラ位置で {@link EnvironmentAttributes#STAR_BRIGHTNESS}（[0,1]）と
	 * {@link EnvironmentAttributes#STAR_ANGLE}（degrees）を取得する。
	 * <ul>
	 *   <li>{@code STAR_BRIGHTNESS_VISUAL}: 真昼 = 0, 夕方→深夜 = 0.5 まで線形上昇,
	 *       真夜中以降は 0.5 維持（vanilla overworld の挙動）。</li>
	 *   <li>{@code STAR_ANGLE_VISUAL}: 1 日 1 周（≒ {@code SUN_ANGLE_VISUAL} と同等）。</li>
	 * </ul>
	 * brightness が {@code <= 0} の場合は描画 skip（vanilla と同じ）。
	 *
	 * <h3>位置・回転</h3>
	 * 太陽・月と同じ rotation chain（仮想カメラ pitch / yaw+180 / Y(-90°)）に
	 * {@code rotateX(starAngle)} を加えるだけ。星 mesh 自体は 100m 球面上に
	 * {@link #createStars} で固定配置されているため、translate / scale は不要。
	 *
	 * <h3>brightness の渡し方</h3>
	 * vanilla は {@code DynamicUniforms.write(modelView, Vector4f(b,b,b,b), ...)} で
	 * {@code ColorModulator} に brightness を流し、shader 内で
	 * {@code fragColor = vertex_color * ColorModulator} される。
	 * {@link RenderPipelines#STARS} は alpha blending を使うので、
	 * alpha = b の半透明合成で自然に「薄い星 → 濃い星」のフェードが再現される。
	 *
	 * <h3>vertex buffer cache</h3>
	 * {@link #createStars} は 1500 quad を {@code Random(10842L)} で生成する重い処理
	 * （~24KB の vertex データ + GPU upload）なので、初回のみ実行して
	 * {@link #starVertexBuffer} に cache する。
	 */
	private static void renderStars(
			CommandEncoder encoder,
			ClientLevel world,
			PortalCamera virtualCamera,
			PortalRenderTarget target,
			GpuBufferSlice projection,
			float skyAngle) {
		// 1. brightness / angle を仮想カメラ位置で評価。
		float brightness;
		float starAngleDeg;
		try {
			EnvironmentAttributeReader access = world.environmentAttributes();
			if (access == null) {
				lastStarsRendered = false;
				lastStarsFailReason = "no-env-attr";
				lastStarsBrightness = 0.0f;
				return;
			}
			BlockPos pos = BlockPos.containing(virtualCamera.position);
			Float b = access.getValue(EnvironmentAttributes.STAR_BRIGHTNESS, pos);
			Float a = access.getValue(EnvironmentAttributes.STAR_ANGLE, pos);
			brightness = b != null ? b : 0.0f;
			starAngleDeg = a != null ? a : 0.0f;
		} catch (Throwable t) {
			lastStarsRendered = false;
			lastStarsFailReason = "attr-lookup-failed";
			lastStarsBrightness = 0.0f;
			diagLog("STAR_*_VISUAL lookup failed", "ex", t.getClass().getSimpleName(), "msg", t.getMessage());
			return;
		}
		lastStarsBrightness = brightness;
		if (brightness <= 0.0f) {
			lastStarsRendered = false;
			lastStarsFailReason = "brightness=0";
			return;
		}

		// 2. star vertex buffer を lazy initialize。
		GpuBuffer vbo = starVertexBuffer;
		if (vbo == null) {
			try {
				vbo = createStars();
			} catch (Throwable t) {
				lastStarsRendered = false;
				lastStarsFailReason = "create-failed";
				diagLog("createStars failed", "ex", t.getClass().getSimpleName(), "msg", t.getMessage());
				return;
			}
			if (vbo == null || starIndexCount <= 0) {
				lastStarsRendered = false;
				lastStarsFailReason = "create-empty";
				return;
			}
			starVertexBuffer = vbo;
		}

		// 3. modelView。 太陽・月と同じ rotation chain に rotateX(starAngle) を適用。
		// star mesh は既に 100m 球面上に展開されているので translate/scale は不要。
		// v0.9.11-pre18: applyKDeltaCelestialChain で virtual camera view *
		// celestial_chain を組み立てる (= pre15 と同式)。 詳細は helper の Javadoc 参照。
		float starAngleRad = (float) Math.toRadians(starAngleDeg);
		Matrix4f starChain = new Matrix4f();
		starChain.rotate((float) Math.toRadians(-90.0f), 0.0f, 1.0f, 0.0f);
		starChain.rotate(starAngleRad, 1.0f, 0.0f, 0.0f);
		Matrix4f modelView = applyKDeltaCelestialChain(starChain, virtualCamera);

		// vanilla: DynamicUniforms.write(matrix, Vector4f(b,b,b,b), ...) → ColorModulator が
		// (b,b,b,b) になり、各 vertex の color が brightness 倍される（POSITION_STARS の
		// shader は vertex color が無いので uniform の ColorModulator を直接使う）。
		Vector4f tint = new Vector4f(brightness, brightness, brightness, brightness);
		DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
		GpuBufferSlice transforms = uniforms.writeTransform(
				modelView,
				tint,
				new Vector3f(0.0f, 0.0f, 0.0f),
				new Matrix4f());

		// 4. shared QUAD index buffer を取得。
		RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
		GpuBuffer indexBuffer = sharedIndices.getBuffer(starIndexCount);
		VertexFormat.IndexType indexType = sharedIndices.type();

		// 5. RenderPass。 POSITION_STARS pipeline で drawIndexed。
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			lastStarsRendered = false;
			lastStarsFailReason = "no-main-fb";
			return;
		}
		try (RenderPass pass = encoder.createRenderPass(
				() -> "PortalCelestial/Stars",
				outColor, OptionalInt.empty(),
				outDepth, OptionalDouble.empty())) {
			pass.setPipeline(RenderPipelines.STARS);
			PortalRenderer.ScreenRect scissor = PortalRenderer.currentScissor();
			if (scissor != null) {
				pass.enableScissor(scissor.x(), scissor.y(), scissor.w(), scissor.h());
			}
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("DynamicTransforms", transforms);
			pass.setVertexBuffer(0, vbo);
			pass.setIndexBuffer(indexBuffer, indexType);
			pass.drawIndexed(0, 0, starIndexCount, 1);
		}
		lastStarsRendered = true;
		lastStarsFailReason = "ok";
	}

	/**
	 * 1500 個の星 quad mesh を {@code POSITION} format で生成して GPU buffer に upload する。
	 *
	 * <p>vanilla {@code SkyRendering.createStars} と完全に同じアルゴリズム:
	 * <ol>
	 *   <li>{@link RandomSource#create(long)} で seed {@code 10842L} を固定（vanilla と同じ星空配置）。</li>
	 *   <li>1500 回 loop で random 点 {@code (dx,dy,dz) ∈ [-1,+1]^3} を生成。
	 *       magnitude が {@code (0.01, 1.0)} 範囲外なら skip（中心付近 / 球面外を除外）。</li>
	 *   <li>各点を {@code 100} 倍正規化 → 100m 半径の球面上の点 = 星の位置。</li>
	 *   <li>{@code rotateTowards(-direction, +Y).rotateZ(-twist)} で quad を「星 → 原点」に
	 *       向ける（カメラから見て quad 表面が見える）。 twist で各星が違う角度に回転。</li>
	 *   <li>quad 4 vertex を {@code (size,-size,0), (size,size,0), (-size,size,0), (-size,-size,0)} で
	 *       生成し、上記回転を掛けて position 加算。 size は {@code 0.15 + random * 0.1}。</li>
	 * </ol>
	 *
	 * <p>戻り値は GPU vertex buffer。 副作用として {@link #starIndexCount} に
	 * {@code BuiltBuffer.getDrawParameters().indexCount()} を保存する。
	 */
	private static GpuBuffer createStars() {
		RandomSource random = RandomSource.create(10842L);
		float distance = 100.0f;
		ByteBufferBuilder allocator = ByteBufferBuilder.exactlySized(
				DefaultVertexFormat.POSITION.getVertexSize() * 1500 * 4);
		BufferBuilder builder = new BufferBuilder(allocator,
				VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
		for (int i = 0; i < 1500; i++) {
			float dx = random.nextFloat() * 2.0f - 1.0f;
			float dy = random.nextFloat() * 2.0f - 1.0f;
			float dz = random.nextFloat() * 2.0f - 1.0f;
			float size = 0.15f + random.nextFloat() * 0.1f;
			float magnitude = Mth.lengthSquared(dx, dy, dz);
			if (magnitude <= 0.010000001f || magnitude >= 1.0f) {
				continue;
			}
			Vector3f direction = new Vector3f(dx, dy, dz).normalize(distance);
			float twist = (float) (random.nextDouble() * Math.PI * 2.0);
			Matrix3f rot = new Matrix3f()
					.rotateTowards(new Vector3f(direction).negate(), new Vector3f(0.0f, 1.0f, 0.0f))
					.rotateZ(-twist);
			builder.addVertex(new Vector3f(size, -size, 0.0f).mul(rot).add(direction));
			builder.addVertex(new Vector3f(size, size, 0.0f).mul(rot).add(direction));
			builder.addVertex(new Vector3f(-size, size, 0.0f).mul(rot).add(direction));
			builder.addVertex(new Vector3f(-size, -size, 0.0f).mul(rot).add(direction));
		}
		MeshData built = builder.build();
		if (built == null) {
			allocator.close();
			return null;
		}
		try {
			starIndexCount = built.drawState().indexCount();
			GpuDevice device = RenderSystem.getDevice();
			return device.createBuffer(
					() -> "PortalCelestial/StarVertexBuffer",
					GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
					built.vertexBuffer());
		} finally {
			built.close();
			allocator.close();
		}
	}

	/**
	 * 仮想カメラ位置の {@link EnvironmentAttributes#MOON_PHASE} を評価して
	 * 現在の {@link MoonPhase} を取得する。
	 *
	 * <p>{@link EnvironmentAttributeReader#getValue(net.minecraft.world.attribute.EnvironmentAttribute, BlockPos)}
	 * が {@code null} を返す（Nether/End / 未対応 dimension）場合や例外が出た場合は
	 * {@link MoonPhase#FULL_MOON} を fallback で返す。
	 */
	private static MoonPhase computeMoonPhase(ClientLevel world, PortalCamera virtualCamera) {
		try {
			EnvironmentAttributeReader access = world.environmentAttributes();
			if (access == null) {
				return MoonPhase.FULL_MOON;
			}
			BlockPos pos = BlockPos.containing(virtualCamera.position);
			MoonPhase phase = access.getValue(EnvironmentAttributes.MOON_PHASE, pos);
			return phase != null ? phase : MoonPhase.FULL_MOON;
		} catch (Throwable t) {
			diagLog("MOON_PHASE_VISUAL lookup failed", "ex", t.getClass().getSimpleName(), "msg", t.getMessage());
			return MoonPhase.FULL_MOON;
		}
	}

	/**
	 * v0.9.11-pre18: 天体の {@code DynamicTransforms.modelView} を
	 * {@code virtualViewRotation * celestial_chain} に組み立てる helper。
	 *
	 * <h2>背景 (pre15 〜 pre17 の試行錯誤と決着)</h2>
	 *
	 * <p>1.21.11 の vanilla shader (extracted from
	 * {@code minecraft-clientonly} jar の {@code assets/minecraft/shaders/core/sky.vsh}
	 * と {@code stars.vsh}) は:
	 * <pre>
	 *   gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
	 * </pre>
	 * しか書いていない。 そして {@code ModelViewMat} は
	 * {@code dynamictransforms.glsl} で {@code DynamicTransforms} UBO の field
	 * として宣言されている (= {@code DynamicTransforms.modelView} という別 field では無い)。
	 *
	 * <p>つまり {@code RenderSystem.bindDefaultUniforms(pass)} は {@code Projection} UBO
	 * 等は bind するが、 {@code DynamicTransforms} は bind せず、 自分で
	 * {@code DynamicUniforms.write} で書いた値が **そのまま** {@code ModelViewMat} の
	 * 値になる (= 二重 multiply は無い)。
	 *
	 * <p>従って正しい式は:
	 * <pre>
	 *   ModelViewMat = virtualView * celestial_chain
	 * </pre>
	 * (= vanilla の {@code SkyRendering.renderCelestialBodies} の chain
	 * {@code playerView * R_Y(-90) * R_X(angle) * T * S} を、 player view を virtual view
	 * に差し替えただけ)。
	 *
	 * <h2>履歴</h2>
	 * <ul>
	 *   <li>pre15: 上の正しい式 (= 本 helper の出力) を採用したが、 ライさん観察
	 *       「方位が逆」 が出た。 これは「portal は鏡」 という思い込みからの認知の歪みで、
	 *       portal は実は「窓」 (= virtual camera の天球を映す) なので、 player の
	 *       自然な期待 と portal world の天体方位は一致しない場合がある。 pre18 で
	 *       同じ式に戻して、 ライさんに「鏡ではなく窓」 として再検証してもらう。</li>
	 *   <li>pre16: virtualView を完全削除した結果、 sun は player の天球で描画され、
	 *       portal の polygon の region と無関係 → 通常 invisible (= 「太陽月が
	 *       描画されてない」 という観察)。</li>
	 *   <li>pre17: 「{@code ModelViewMat} に {@code playerView} が二重 bind される」
	 *       という誤った仮説で {@code inverse(playerView) * virtualView *
	 *       celestial_chain} を採用したが、 vsh の chain は
	 *       {@code ProjMat * ModelViewMat * Position} のみで {@code playerView} は
	 *       入っていないため、 {@code inverse(playerView)} はキャンセルする相手が無く
	 *       sun が screen 中心に貼り付き player view に追従する挙動になった (=
	 *       「太陽が画面の真ん中に表示される」 という観察)。</li>
	 *   <li>pre18: vsh の真の chain を vanilla shader source で確認後、 pre15 と同じ
	 *       式 {@code virtualView * celestial_chain} に戻す。 ただし helper 化して
	 *       virtualView の作り方を {@link SimplePortalWorldRenderer#computeModelViewMatrix}
	 *       (= block 描画で実績ある convention) と同一に揃える。</li>
	 * </ul>
	 *
	 * <h2>virtualView の構築</h2>
	 * <p>{@link SimplePortalWorldRenderer#computeModelViewMatrix} は
	 * {@code R_X(pitch) * R_Y(yaw + 180°) * T(-virtualPos)} を返す。 celestial は
	 * 天球上の方向のみが意味を持つため translation は不要。 同じ rotation 部分だけを
	 * 借用して {@code virtualView = R_X(virtualCamera.pitch) * R_Y(virtualCamera.yaw + 180°)}
	 * とする。
	 *
	 * @param celestialChain 天体の local transform chain
	 *                       (= {@code R_Y(-90°) * R_X(angle) * T * S})。
	 *                       この行列は **副作用なし** で扱われ、 戻り値は新しい行列。
	 * @param virtualCamera  portal world の virtual camera (= rotation のみ使用)。
	 * @return {@code DynamicTransforms.modelView} に渡せる完成 modelView 行列。
	 */
	private static Matrix4f applyKDeltaCelestialChain(Matrix4f celestialChain,
			PortalCamera virtualCamera) {
		Matrix4f modelView = new Matrix4f();
		modelView.rotateX((float) Math.toRadians(virtualCamera.pitch));
		modelView.rotateY((float) Math.toRadians(virtualCamera.yaw + 180.0f));
		// JOML の Matrix4f.mul(other) は this = this * other なので、
		// 結果は R_X(pitch) * R_Y(yaw+180) * celestialChain。
		return modelView.mul(celestialChain);
	}

	/**
	 * 仮想カメラ位置で 0..1 の skyAngle を得る。
	 *
	 * <p><strong>pre4-a / pre4-a.1 の経緯</strong>:
	 * <ol>
	 *   <li>pre4-a: {@code EnvironmentAttributes.SUN_ANGLE_VISUAL} を直接使ったが、
	 *       {@code 324.328} のような 1 を超える値が返ってきた（単位不明）。これを
	 *       {@code * 360°} で X 軸に流したため太陽が偶然 mod 360° で天頂付近に
	 *       固定 → 真昼でも見えない位置に。</li>
	 *   <li>pre4-a.1: vanilla 公式に置き換えたつもりだったが、書き間違えた式
	 *       {@code d + (1 - cos(dπ))/6} を使った結果、{@code d=0.75} 以降で 1 を
	 *       超え（HUD で {@code a=1.094} を観測）、相変わらず壊れた回転になった。</li>
	 * </ol>
	 *
	 * <p>pre4-a.2 で正しい vanilla 公式に置き換える:
	 * <pre>
	 *   d = fractionalPart((timeOfDay / 24000) - 0.25)        // [0, 1)
	 *   e = 0.5 - cos(d * π) / 2                              // [0, 1]
	 *   skyAngle = (d * 2 + e) / 3                            // [0, 1]
	 * </pre>
	 *
	 * <p>これにより skyAngle は 0..1 に厳密に収まり、夜間の進行が遅くなるように
	 * 補正される（vanilla {@code LunarWorldView.getSkyAngle} と同一）。
	 *
	 * <p>戻り値は 0..1。
	 * <ul>
	 *   <li>0.0  / 1.0 = 真昼 (noon, 太陽が天頂、time=6000)</li>
	 *   <li>0.25       = 夕方 (sunset, 太陽が西地平線、time=12000)</li>
	 *   <li>0.5        = 真夜中 (midnight, 太陽が真下、time=18000)</li>
	 *   <li>0.75       = 朝 (sunrise, 太陽が東地平線、time=0/24000)</li>
	 * </ul>
	 *
	 * <p><strong>注意</strong>: {@code SUN_ANGLE_VISUAL} は使わないので Nether / End
	 * など「太陽の無い dimension」でも quad が描画される。後段で dimension チェックを
	 * 入れて回避する必要がある（pre4-a.x でフォローアップ）。
	 */
	private static float computeSkyAngle(ClientLevel world, PortalCamera virtualCamera) {
		long time = world.getDayTime();
		lastTimeOfDay = time;
		double raw = (time % 24000L) / 24000.0 - 0.25;
		double d = raw - Math.floor(raw);
		double e = 0.5 - Math.cos(d * Math.PI) / 2.0;
		return (float) ((d * 2.0 + e) / 3.0);
	}

	private static void diagLog(String label, Object... kv) {
		long now = System.nanoTime();
		if (now - lastDiagLogNanos < DIAG_LOG_INTERVAL_NANOS) {
			return;
		}
		lastDiagLogNanos = now;
		StringBuilder sb = new StringBuilder("[PortalCelestialRenderer] ").append(label);
		for (int i = 0; i + 1 < kv.length; i += 2) {
			sb.append(' ').append(kv[i]).append('=').append(kv[i + 1]);
		}
		RenderingPortalMod.LOGGER.info(sb.toString());
	}
}
