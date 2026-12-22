package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.10.0-pre17 (Plan Z* diagnostic): {@link PortalDepthMaskClearPipeline} の
 * debug visualize 版。 polygon mask area / block area / outside を 3 色で
 * 画面に visualize する診断専用 pipeline。
 *
 * <h2>用途</h2>
 *
 * <p>
 * pre16 で「{@code /portalmod depthmask on} で再帰描画消失」 が発生したため、
 * snap = V_d 比較が成立しているか (= sampler bind が機能しているか) を視覚診断
 * する。 chat command {@code /portalmod depthmaskdebug on} で flag
 * {@link PortalRenderer#DEPTH_MASK_DEBUG_VIZ} を有効化すると、
 * {@link PortalRenderer#clearPolygonMaskExteriorDepth} が production pipeline
 * (= depth-only pass) ではなく本 pipeline (= color visualize pass) を選ぶ。
 *
 * <h2>shader</h2>
 *
 * <p>
 * {@code assets/renderingportalmod/shaders/core/portal_depth_mask_clear_debug.{vsh,fsh}}。
 * vsh は production version と同一 (= NDC quad、 Color.a を v_marker に pass)。
 * fsh は discard せず、 snap 値と v_marker の比較結果を 3 色で fragment color に
 * 出力する:
 * <ul>
 * <li>緑 (0,1,0,0.6): snap ≈ V_d (= polygon mask area)</li>
 * <li>赤 (1,0,0,0.6): snap が V_d 以外、 かつ snap &gt; 0.001 (= block area)</li>
 * <li>青 (0,0,1,0.6): snap ≈ 0 (= outside、 AABB 内 polygon 外 or AABB 外)</li>
 * </ul>
 *
 * <h2>pipeline state (= production との違い)</h2>
 * <ul>
 * <li>color write: **on** (= visualize 出力)</li>
 * <li>depth write: **off** (= 既存 depth state を破壊しない、 leak は depthmask off
 * と同じく残るが視覚診断には影響しない)</li>
 * <li>depth test: NO_DEPTH_TEST (= 全 fragment 通過、 production の LEQUAL 制約も外す)</li>
 * <li>blend: TRANSLUCENT (= alpha=0.6 で portal world の絵と blend、 polygon area
 * の location が画面で確認可能)</li>
 * <li>cull: off</li>
 * <li>vertex format: POSITION_COLOR</li>
 * <li>sampler: PortalDepthSnapshot (= production と同じ snapshot を sample)</li>
 * </ul>
 *
 * @see PortalDepthMaskClearPipeline production pipeline
 * @see PortalRenderer#DEPTH_MASK_DEBUG_VIZ visualize 切替 flag
 */
public final class PortalDepthMaskClearDebugPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER = Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_depth_mask_clear_debug");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_depth_mask_clear_debug"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withSampler("PortalDepthSnapshot")
					.withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
					.withDepthWrite(false)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalDepthMaskClearDebugPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
