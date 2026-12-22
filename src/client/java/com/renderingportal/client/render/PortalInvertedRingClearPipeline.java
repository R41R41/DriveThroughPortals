package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.10.0-pre9: 子 segment 開始時に「親 polygon area 内 子 polygon area 外」 area の
 * depth を 0 に書き戻すための inverted ring clear 専用 pipeline。
 *
 * <h2>pre7/pre8 → pre9 の変更点</h2>
 * <p>
 * pre7/pre8 では {@link PortalAabbDepthClearPipeline} (= NDC 直接受け取りの
 * MVP-bypass shader) を流用して inverted ring を描画していたが、 shader pack
 * ON (BSL/Complementary 等、 Iris) 環境で再帰描画自体が消える regression が
 * 発生した (= ライさん pre8 報告 「{@code /portalmod ringclear on} で再帰
 * 描画が消える」)。
 *
 * <p>
 * <b>原因</b>: Iris は polygon mask shader の {@code ProjMat} uniform を独自
 * matrix に置き換える (= shader pack の deferred composite が要求する
 * projection)。 一方 pre7 の inverted ring は {@link com.renderingportal.client.render.WorldRendererArgsCache#projection}
 * (= raw main projection) を CPU で計算した NDC を直接 {@code gl_Position} に
 * 入れる方式。 → 子 polygon の screen 投影 (= polygon mask shader が描く area)
 * と inverted ring の inner hole (= CPU 計算 NDC) がズレて、 ringclear が child
 * polygon area まで depth=0 にしてしまう → 子 polygon mask LESS test fall →
 * V_1 marker 書かれない → child portal world rendering が draw されない →
 * 再帰描画消失。
 *
 * <p>
 * <b>解</b>: inverted ring も polygon mask と <b>同じ shader (= 同じ vsh で
 * {@code ProjMat * ModelViewMat * Position} を計算する)</b> で描画する。 outer
 * rect は portal plane を 200x スケールした「巨大な portal 仮想 plane」 として
 * world coord で渡す → MVP 投影で確実に NDC frustum 外に投影 → GL clip pipeline
 * が screen 端で clip → 実効 area = (parent screen area − child polygon area) ∩
 * scissor。 inner corner は子 portal の実 corner 4 つを world coord で渡し、
 * polygon mask shader と完全に同じ projection chain で screen 投影 → inner hole
 * が child polygon area と pixel-perfect に一致。
 *
 * <h2>shader</h2>
 * <p>
 * {@code core/portal_polygon_mask.{vsh,fsh}} を流用する。 vsh は
 * {@code ProjMat * ModelViewMat * vec4(Position, 1.0)} で投影し、
 * {@code Color.a} を depth marker (= NDC.z = Color.a * 2 - 1 → depth =
 * Color.a) として使う。 inverted ring では全 vertex の {@code Color.a = 0} に
 * すると depth = 0 が書かれる。 fsh は vertex color を出力するが、 pipeline で
 * color write off にするので破棄される。
 *
 * <h2>pipeline state (= polygon mask との差分)</h2>
 * <ul>
 *   <li>color write: 全 channel <b>off</b> (depth-only pass、 polygon mask は
 *       sky color を書くため on)</li>
 *   <li>depth test: {@link DepthTestFunction#LEQUAL_DEPTH_TEST} (=
 *       fragment.z=0.0 &le; existing で常に通る、 polygon mask の GREATER /
 *       LESS とは異なる目的)</li>
 *   <li>depth write: on</li>
 *   <li>blend: off (depth-only)</li>
 *   <li>cull: off (= trapezoid winding を気にしない)</li>
 *   <li>vertex format: {@link DefaultVertexFormat#POSITION_COLOR} (polygon mask と
 *       同じ format で BufferBuilder を共有)</li>
 * </ul>
 *
 * <h2>scissor との連携</h2>
 * <p>
 * {@link com.renderingportal.mixin.client.GlCommandEncoderScissorMixin} が
 * {@link com.renderingportal.client.render.PortalRenderer#currentScissor} (=
 * stack top = ∩ 親段全 AABB) を全 RenderPass に自動適用するため、 inverted ring
 * の draw も自動的に scissor area に絞られる。 outer rect が portal plane で
 * 200x scale されていても、 実効 depth=0 area は scissor 内に閉じる。
 */
public final class PortalInvertedRingClearPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER =
			Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_polygon_mask");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_inverted_ring_clear"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
					.withDepthWrite(true)
					.withColorWrite(false)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalInvertedRingClearPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
