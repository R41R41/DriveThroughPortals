package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.9.11-pre30 (Plan H1): polygon 内 sky 部分の main fb depth を 1.0 に書き戻す
 * 専用 RenderPipeline。
 *
 * <h2>背景: pre23 〜 pre28 で発生していた sky 透明問題</h2>
 *
 * <p>
 * pre23 の Plan G で雲問題を解決するために、 portal 描画完了後に AABB 内の
 * main fb depth を {@link PortalRenderer#MAIN_FB_BACKUP} から元 main world depth に
 * restore する処理 ({@code restorePortalAabbDepth}) を入れた。 しかし、 これにより
 * polygon 内 sky 部分 (= portal world の terrain で覆われない領域、 polygon mask が
 * 書いた depth=1.0 のままの状態) の depth が main world camera 視点の block depth
 * (= portal A の物理位置の後ろにある block の depth) に **上書きされる** ため、
 * shader pack (Iris/BSL/Complementary 等) の deferred lighting が「polygon 内 sky
 * 部分は main world block」 と判断して main world block の albedo + lighting で
 * 塗り替えてしまい、 「sky 部分が透明で背後の block が見える」 ように見えていた
 * (= ライさん pre27 報告)。
 *
 * <h2>Plan H1 の修正方針</h2>
 *
 * <ol>
 * <li>portal-loop の各 portal 描画完了直後に、 main fb depth (= portal world
 * rendering 完了時点の depth) を {@link PortalRenderer#PORTAL_DEPTH_SNAPSHOT}
 * に AABB 内のみ累積 copy する (= {@code snapshotPortalDepth})。</li>
 * <li>portal-loop 完了後、 {@code restorePortalAabbDepth} で AABB 内の main fb
 * depth を main world に restore する (= 既存挙動、 雲問題回避のため維持)。</li>
 * <li>本 pipeline でこの shader を使い、 PORTAL_DEPTH_SNAPSHOT が「sky 部分
 * (= snap >= 0.999)」 の領域のみ main fb depth を 1.0 に書き戻す (=
 * {@code recoverSkyDepth})。 terrain 部分 (= snap < 0.999) は discard で
 * main world depth を維持する。</li>
 * </ol>
 *
 * <p>
 * これにより polygon 内 sky 部分は depth=1.0 (= shader pack の sky 判定)、
 * polygon 内 terrain 部分は main world depth (= 雲問題回避)、 という両立が可能。
 *
 * <h2>shader</h2>
 * {@code assets/renderingportalmod/shaders/core/portal_sky_depth_recover.{vsh,fsh}}。
 * vsh は NDC を直接受けて AABB rect quad を作る。 fsh は {@code PortalDepthSnapshot}
 * sampler から portal world rendering 完了時点の depth を読んで、 sky 部分のみ
 * {@code gl_FragDepth = 1.0} を書く。
 *
 * <h2>pipeline state</h2>
 * <ul>
 * <li>color write: 全 channel off (depth-only pass)</li>
 * <li>depth write: on</li>
 * <li>depth test: {@link DepthTestFunction#LEQUAL_DEPTH_TEST}
 * (= fragment.z=0.0 &le; existing で全 fragment が通過、 fsh の discard で
 * sky 判定する)</li>
 * <li>blend: off</li>
 * <li>cull: off</li>
 * <li>vertex format: {@link DefaultVertexFormat#POSITION_COLOR}</li>
 * <li>sampler: {@code PortalDepthSnapshot} (= portal world rendering 完了時点の
 * depth が累積 snapshot された depth texture)</li>
 * </ul>
 */
public final class PortalSkyDepthRecoverPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER = Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_sky_depth_recover");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_sky_depth_recover"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withSampler("PortalDepthSnapshot")
					.withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
					.withDepthWrite(true)
					.withColorWrite(false)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalSkyDepthRecoverPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
