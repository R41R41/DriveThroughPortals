package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.10.0-pre20 (Plan B Phase 2): portal RT を main fb の polygon area に
 * composite する RenderPipeline。 戦略 2 (= depth + color copy back) で
 * shader pack の deferred composite と整合させる。
 *
 * <h2>背景: K-δ paradigm の structural problem</h2>
 *
 * <p>
 * v0.10.0-pre6〜pre18 で K-δ paradigm (= main fb 直接書き込み) の recursive
 * portal rendering を試みたが、 「block area の depth 維持 ↔ grandchild leak」
 * と「block area の depth 0 reset ↔ block 越し child portal 消失」 の
 * trade-off が depth-only paradigm では解消できない structural limitation が
 * 判明した (詳細は {@code docs/portal-rt-composite.md})。 stencil buffer も
 * 1.21.11 で blaze3d から削除されているため使用不可。
 *
 * <h2>Plan B (= RT composite paradigm) の core idea</h2>
 *
 * <p>
 * portal world を独立した {@link PortalRenderTarget} に rendering し (= phase 1
 * で実装済み)、 portal world rendering 完了後に本 pipeline で portal RT (= color
 * + depth) を main fb の polygon area に composite する。 各 portal RT は独立
 * した depth attachment を持つので「grandchild の portal world が leak で main fb
 * block を覆う」 構造的問題が **発生不可**。 さらに portal area の main fb depth
 * が portal world block.z で上書きされるため、 shader pack の deferred lighting
 * が「portal area = block surface」 として処理する (= K-δ paradigm の effect を
 * RT 経由で再現)。
 *
 * <h2>戦略 2 採用根拠 (= Complementary Unbound 調査より)</h2>
 *
 * <p>
 * Complementary Unbound r5.7.1 の {@code program/deferred1.glsl} は
 * {@code if (z0 < 1.0)} 分岐で「地表 path」 (= SSAO + deferredMaterials + 地形
 * フォグ + 反射) と「sky path」 を分ける。 portal area で:
 * <ul>
 * <li>戦略 1 (= depth=0 で composite): {@code z0=0} は **sky 扱いされない**、
 * むしろ極近距離 ジオメトリ扱いで誤分岐リスク高い</li>
 * <li>戦略 2 (= portal RT depth + color を copy back): portal area が
 * {@code z0 < 1.0} 地表 path に乗り、 deferred SSAO/lighting/fog/bloom/TAA が
 * portal area でも動く</li>
 * <li>戦略 3 (= gbuffers_basic 経由): colortex1/4 (normal map / reflection)
 * が不整合になりがちで誤分岐リスク中</li>
 * </ul>
 * 戦略 2 が pre41 milestone (= 「Complementary level mostly fine」) の品質
 * 再現に最も近い path として採用。
 *
 * <h2>shader</h2>
 * {@code assets/renderingportalmod/shaders/core/portal_composite.{vsh,fsh}}。
 * vsh は portal の 4 corner を camera-relative world space で受け取り MVP
 * transform で main fb 上に raster。 fsh は {@code gl_FragCoord.xy} を screen
 * pixel coord として portal RT (= 同 size full screen) を sample し、
 * fragment color + {@code gl_FragDepth} を出力する。
 *
 * <h2>pipeline state</h2>
 * <ul>
 * <li>color write: on (= portal RT color を main fb color に上書き)</li>
 * <li>depth write: on (= portal RT depth を main fb depth に上書き、
 * {@code gl_FragDepth} 経由)</li>
 * <li>depth test: {@link DepthTestFunction#NO_DEPTH_TEST}
 * (= 全 fragment 通過、 fsh の {@code gl_FragDepth} で depth 値を強制
 * 上書き)</li>
 * <li>blend: off (= opaque、 portal area は完全に portal RT で塗る)</li>
 * <li>cull: off</li>
 * <li>vertex format: {@link DefaultVertexFormat#POSITION_COLOR}
 * (= POSITION_COLOR_SNIPPET 互換、 Color は dummy で alpha=255 のみ valid)</li>
 * <li>sampler: {@code PortalRTColor} (= portal RT color attachment)、
 * {@code PortalRTDepth} (= portal RT depth attachment)</li>
 * </ul>
 *
 * <h2>既知 limitation</h2>
 * <ul>
 * <li>shadow / SSR / spatial fog は main world camera 基準で計算される
 * (= portal world 自身の sun position / fog distance は使われない)。 Plan B
 * の design 制約として受容。 K-δ paradigm でも同様の制約だった。</li>
 * <li>colortex1 (normal map) / colortex4 (reflection strength) は portal
 * area で empty (= portal world rendering で gbuffers_terrain 等を経由しない
 * ため normal data が書かれない)。 reflection / specular highlight が portal
 * area で flat になる可能性。 K-δ paradigm でも同じ制約。</li>
 * </ul>
 *
 * @see PortalRenderer#compositePortalRT(net.minecraft.client.MinecraftClient,
 *      com.renderingportal.portal.PortalData, net.minecraft.util.math.Vec3d,
 *      org.joml.Matrix4f, PortalRenderTarget)
 */
public final class PortalCompositePipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER = Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_composite");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_composite"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withSampler("PortalRTColor")
					.withSampler("PortalRTDepth")
					.withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
					.withDepthWrite(true)
					.withColorWrite(true, true)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalCompositePipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
