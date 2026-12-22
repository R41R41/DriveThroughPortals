package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.render.PortalCamera;
import com.renderingportal.client.render.PortalRenderer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.OptionalDouble;
import java.util.OptionalInt;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.util.ARGB;

/**
 * v0.9.11-pre33 (Plan L): portal world camera 視点の sky を main fb の portal
 * polygon に描画する renderer。
 *
 * <h2>目的 (= shader pack ON sky 透明問題への対処)</h2>
 * pre27〜pre32 では、 polygon mask が main fb color に書く {@code #404460} を
 * shader pack の deferred composite が「sky 領域」 と判定して main world camera
 * 視点の sky で塗り替えるが、 portal A 越しに見える「Aの後ろにある main world
 * の block」 が透けて見える regression が観測されていた。
 *
 * <p>
 * このクラスは vanilla の {@link RenderPipelines#SKY} pipeline
 * (= {@code core/sky.vsh/fsh}) を借用して、 polygon 内 sky 部分を改めて
 * 「sky として」 描き直す。 vanilla pipeline 経由なので Iris は通常通り hook し、
 * shader pack の sky shader で塗り替えてくれる。
 *
 * <p>
 * 注意: shader pack の sky shader は main world camera の uniform 値で動くため、
 * ここで portal world camera matrix を渡しても、 最終的な sky 絵は「shader pack の
 * sky」 (= main world camera 視点) になる。 portal world 視点の atmospheric
 * (= portal 越しの太陽方向、 fog 等) を shader pack 経由で描くのは shader pack 側の
 * 実装に依存するので別問題。 本 Plan L のゴールは「main world block の透けを止める」 こと。
 *
 * <h2>v0.9.11-pre34 拡張: 下半球 fan の追加 (= 全球 sky dome)</h2>
 * pre33 では上半球 fan のみ (= 中央 (0,+16,0) + 周囲 y=0 円) を描画していたため、
 * portal world camera が水平より下を向いている時、 「地平線より下、 terrain なし」
 * 領域は sky pipeline で描画されず、 shader pack に sky 認識されない → main
 * world block 透けが発生していた。
 *
 * <p>
 * pre34 では vanilla の {@code SkyRendering.renderSkyDark} と同等の
 * 下半球 fan (= 中央 (0,-16,0) + 周囲 y=0 円、 winding 反転) も描画して、
 * 全球を {@code POSITION_SKY} pipeline でカバーする。 これで portal world camera
 * の視線方向によらず、 polygon 内の terrain なし領域は全方向で「sky」 として
 * shader pack に認識される。
 *
 * <h2>動作</h2>
 * <ol>
 * <li>portal world camera の view matrix
 * ({@code R_X(pitch) * R_Y(yaw+180)}) を {@code DynamicTransforms.modelView}
 * に書き込む。 ProjMat は vanilla の current projection (main world と
 * 同一)。</li>
 * <li>portal world の sky 中心色を {@link ARGB#vector4fFromARGB32} で
 * {@link Vector4f} に変換し、 {@code DynamicTransforms.tint}
 * (= {@code ColorModulator}) に書き込む。 sky.fsh は ColorModulator を
 * fog distance で {@code FogColor} に blend するので、 中央 vertex は
 * sky 色、 周囲 vertex (地平線) は fog 色寄りになる。</li>
 * <li>vanilla の {@code topSkyVertexBuffer} と同等の上半球 fan、
 * および {@code bottomSkyVertexBuffer} と同等の下半球 fan
 * (= 中央 1 + 周囲 16 vertex、 高さ ±16 / 0、 半径 512) を生成して
 * {@code POSITION_SKY} pipeline で {@code TRIANGLE_FAN} として描画する。</li>
 * <li>{@code POSITION_SKY} は {@code withDepthWrite(false)} なので、
 * polygon mask が書いた {@code depth=1.0} はそのまま維持される。
 * depth test は default (= LEQUAL) なので、 sky dome vertex の clip
 * space z (~0.99) は polygon 内 sky 領域 (depth=1.0) では pass し、
 * terrain 描画済 領域 (depth&lt;1.0) では fail して上書きしない。</li>
 * <li>{@link PortalRenderer#currentScissor()} で portal AABB に scissor
 * 適用 (= polygon AABB 外には漏らさない)。</li>
 * </ol>
 *
 * <h2>呼び出しタイミング</h2>
 * {@link SimplePortalWorldRenderer#renderSolidBlocks} 内、 vanilla 順:
 * 
 * <pre>
 *   sky → glowing sky → celestial bodies → terrain
 * </pre>
 * 
 * に従い、 {@link PortalCelestialRenderer#render} (= sun/moon/stars) の
 * <strong>直前</strong> に呼ぶ。 これにより:
 * <ul>
 * <li>sky depth = 1.0 (polygon mask 経由)、 sky color = portal world sky 色</li>
 * <li>celestial bodies は depth-write off + LEQUAL test なので sky 上に描画される</li>
 * <li>terrain (LESS test) は polygon 内 sky 領域 (depth=1.0) で必ず通過し、
 * block depth で上書き。 sky 領域は terrain で覆われていない領域として残る</li>
 * </ul>
 */
public final class PortalSkyRenderer {

	/** 周囲 vertex の数 (= TRIANGLE_FAN の地平線円の頂点数)。 16 で十分滑らか。 */
	private static final int FAN_VERTICES = 16;

	/**
	 * sky dome の周囲半径 (= 地平線方向の距離、 単位 m)。 vanilla の topSky と同じ
	 * 512m。 sky.vsh の {@code fog_spherical_distance(Position)} が
	 * {@code length(Position)} を返すので、 周囲 vertex は spherical=512、
	 * 中央は spherical=16 として fog blend が計算される。
	 */
	private static final float SKY_RADIUS = 512.0f;

	/** sky dome 中心 vertex の高さ (= 天頂 / 天底方向の距離、 単位 m)。 vanilla の topSky と同じ 16m。 */
	private static final float SKY_TOP_HEIGHT = 16.0f;

	/** HUD 用: 直近の上半球描画成否。 */
	private static volatile boolean lastTopOk = false;
	/** HUD 用: 直近の下半球描画成否。 */
	private static volatile boolean lastBottomOk = false;
	/** HUD 用: 直近の失敗理由 / 成功時 {@code "ok"}。 */
	private static volatile String lastReason = "init";

	private PortalSkyRenderer() {
	}

	/** HUD 用: 上半球 + 下半球の両方が成功した場合のみ true。 */
	public static boolean lastOk() {
		return lastTopOk && lastBottomOk;
	}

	public static String lastReason() {
		return lastReason;
	}

	/**
	 * portal polygon 内 sky 部分を portal world camera 視点で {@code POSITION_SKY}
	 * pipeline 経由で塗り直す。 上半球 + 下半球の 2 つの fan で全球を覆う。
	 *
	 * @param encoder       caller 側で確保済みの {@link CommandEncoder}
	 * @param virtualCamera portal world camera (= linked portal の出口 camera)
	 * @param skyColorArgb  portal world camera 位置の sky 中心色 (ARGB int、
	 *                      {@link SimplePortalWorldRenderer#lastSkyColor()} 等で取得)
	 */
	public static void renderSky(CommandEncoder encoder,
			PortalCamera virtualCamera,
			int skyColorArgb) {
		if (encoder == null || virtualCamera == null) {
			lastTopOk = false;
			lastBottomOk = false;
			lastReason = "null-arg";
			return;
		}

		String topReason = drawHemisphere(encoder, virtualCamera, skyColorArgb, true);
		boolean topOk = "ok".equals(topReason);
		lastTopOk = topOk;

		String botReason = drawHemisphere(encoder, virtualCamera, skyColorArgb, false);
		boolean botOk = "ok".equals(botReason);
		lastBottomOk = botOk;

		if (topOk && botOk) {
			lastReason = "ok";
		} else if (!topOk && !botOk) {
			lastReason = "top:" + topReason + " bot:" + botReason;
		} else if (!topOk) {
			lastReason = "top:" + topReason;
		} else {
			lastReason = "bot:" + botReason;
		}
	}

	/**
	 * 上半球 ({@code top=true}) または下半球 ({@code top=false}) の fan を
	 * {@code POSITION_SKY} pipeline で描画する。
	 *
	 * <p>
	 * winding は両 fan で一致させる必要があるが、 中心 vertex の高さの符号が
	 * 反転すると見た目の winding が逆転するため、 下半球は周囲 vertex の角度を
	 * 逆順に積む (= CCW from below = back-face cull 観点で上半球と同じ)。
	 *
	 * @return {@code "ok"} なら成功、 それ以外は失敗理由
	 */
	private static String drawHemisphere(CommandEncoder encoder,
			PortalCamera virtualCamera,
			int skyColorArgb,
			boolean top) {

		Matrix4f modelView = new Matrix4f();
		modelView.rotateX((float) Math.toRadians(virtualCamera.pitch));
		modelView.rotateY((float) Math.toRadians(virtualCamera.yaw + 180.0f));

		Vector4f tint = ARGB.vector4fFromARGB32(skyColorArgb);

		DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
		GpuBufferSlice transforms = uniforms.writeTransform(
				modelView, tint, new Vector3f(), new Matrix4f());

		ByteBufferBuilder allocator = new ByteBufferBuilder(
				DefaultVertexFormat.POSITION.getVertexSize() * (FAN_VERTICES + 2));
		BufferBuilder builder;
		try {
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION);
		} catch (Throwable t) {
			allocator.close();
			return "builder-init";
		}

		float centerY = top ? +SKY_TOP_HEIGHT : -SKY_TOP_HEIGHT;
		builder.addVertex(0.0f, centerY, 0.0f);

		// 上半球: angle 0..2π を順方向 (= 上から見て CCW)。
		// 下半球: angle 2π..0 を逆方向 (= 下から見て CCW、 上から見ると CW で、
		// pipeline の back-face cull 観点では上半球と同じ winding)。
		if (top) {
			for (int i = 0; i <= FAN_VERTICES; i++) {
				float angle = (float) (i / (float) FAN_VERTICES * 2.0 * Math.PI);
				float x = (float) Math.cos(angle) * SKY_RADIUS;
				float z = (float) Math.sin(angle) * SKY_RADIUS;
				builder.addVertex(x, 0.0f, z);
			}
		} else {
			for (int i = FAN_VERTICES; i >= 0; i--) {
				float angle = (float) (i / (float) FAN_VERTICES * 2.0 * Math.PI);
				float x = (float) Math.cos(angle) * SKY_RADIUS;
				float z = (float) Math.sin(angle) * SKY_RADIUS;
				builder.addVertex(x, 0.0f, z);
			}
		}

		MeshData built;
		try {
			built = builder.build();
		} catch (Throwable t) {
			allocator.close();
			return "build-failed";
		}
		if (built == null) {
			allocator.close();
			return "buffer-empty";
		}

		try {
			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				return "no-indices";
			}

			VertexFormat format = DefaultVertexFormat.POSITION;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
			GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
			if (outColor == null || outDepth == null) {
				return "no-main-fb";
			}

			final String passLabel = top ? "PortalSky/Top" : "PortalSky/Bottom";
			try (RenderPass pass = encoder.createRenderPass(
					() -> passLabel,
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(RenderPipelines.SKY);
				PortalRenderer.ScreenRect scissor = PortalRenderer.currentScissor();
				if (scissor != null) {
					pass.enableScissor(scissor.x(), scissor.y(), scissor.w(), scissor.h());
				}
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transforms);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}

			return "ok";
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error(
					"PortalSkyRenderer.drawHemisphere failed (top=" + top + ")", t);
			return "exception:" + t.getClass().getSimpleName();
		} finally {
			built.close();
			allocator.close();
		}
	}
}
