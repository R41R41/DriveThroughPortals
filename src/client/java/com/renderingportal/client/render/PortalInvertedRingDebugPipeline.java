package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.10.0-pre13: inverted ring の area を視覚的に debug するための pipeline
 * (専用 shader 版)。
 *
 * <h2>背景</h2>
 * <p>
 * pre12 では polygon_mask shader を流用して color write on にしたが、 ライさん
 * 実機 (= Iris ON+pack BSL/Complementary) で {@code /portalmod ringdebug on}
 * でも黒の ring が visible にならなかった (HUD では {@code DEBUG-VIZ} 表示 +
 * {@code ring=4} で draw 自体は発行されている)。 仮説:
 * <ul>
 * <li>shader identifier が同じ (= polygon_mask) だと Iris が override path に
 *     乗せ、 fragment output を deferred pipeline で上書きする可能性。</li>
 * <li>或いは {@code depth=0} (= near plane) を持つ fragment は Iris の
 *     post-process で sky/skybox 扱いされ、 空色などに置き換えられる可能性。</li>
 * </ul>
 *
 * <h2>pre13 の対策</h2>
 * <ol>
 * <li>専用 shader {@code core/portal_inverted_ring_debug_viz} を新規作成
 *     (= polygon_mask とは別 identifier)。 Iris の override 対象から外す。</li>
 * <li>vsh で {@code gl_Position.z = 0.0} (= NDC.z=0、 depth=0.5 中間値) を強制。
 *     Iris の sky 判定 (= depth ≈ 0 or 1) を回避し、 通常 surface として処理
 *     される。 leak fix 効果は失われるが、 viz の主目的 (= visible 色を画面に
 *     書く) を確実化。</li>
 * <li>fsh で {@code fragColor = vec4(1.0, 0.0, 0.0, 1.0)} (= opaque 赤) を強制
 *     出力。 Color attribute は無視。</li>
 * </ol>
 *
 * <h2>state (= clear pipeline との差分)</h2>
 * <ul>
 *   <li>shader: {@code core/portal_inverted_ring_debug_viz} (専用、 別 identifier)</li>
 *   <li>color write: <b>on</b> (clear は off)</li>
 *   <li>depth write: <b>off</b> (clear は on; viz は depth 触らない)</li>
 *   <li>depth test: ALWAYS (= 全 fragment 通過、 必ず色が visible)</li>
 *   <li>blend: off (= opaque 赤)</li>
 *   <li>cull: off (= 同じ)</li>
 * </ul>
 *
 * <h2>切り分けのフローチャート (pre13 版)</h2>
 * <ul>
 * <li>赤い ring が child portal の周囲に出る → inverted ring が想定 area を
 *     covering している。 leak の root cause は inverted ring 以外。</li>
 * <li>赤い ring が出ない → pipeline / RenderPass の根本的な問題 (= scissor で
 *     reject、 framebuffer 違い、 etc.)。</li>
 * <li>赤い ring が <b>portal の中身まで</b>覆う → inner hole が polygon と
 *     ズレている (= sort/vertex 計算が間違い)。</li>
 * </ul>
 */
public final class PortalInvertedRingDebugPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER =
			Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_inverted_ring_debug_viz");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_inverted_ring_debug"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
					.withDepthWrite(false)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalInvertedRingDebugPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
