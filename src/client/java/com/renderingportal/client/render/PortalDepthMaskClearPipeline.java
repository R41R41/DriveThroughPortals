package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.10.0-pre16 (Plan Z*): polygon mask written area の **外** の main fb depth を
 * 0.0 に reset する専用 RenderPipeline。
 *
 * <h2>背景: pre6〜pre15 で fix できなかった root cause</h2>
 *
 * <p>
 * pre10〜pre15 で recursive portal rendering の「奥のポータル (= grandchild) が
 * 手前 block を隠す」 leak を depth-based gating + inverted ring で fix しようと
 * したが、 hand analysis で root cause が判明した:
 *
 * <p>
 * <strong>portal world rendering が polygon mask area で gating されない</strong>。
 * polygon mask は polygon mask 自身の write を gating するが、 portal world
 * rendering の write は別 mechanism (= scissor + LESS depth test) で gated される。
 * scissor=AABB 内全 pixel に raster され、 LESS test で「polygon mask not written
 * area」 の existing depth (= block.z) より手前なら write されてしまう。
 *
 * <p>
 * stencil buffer は Mojang が 1.21.11 で blaze3d 抽象から削除しており使用不可。
 * GL の depth test paradigm では「polygon mask area を skip しつつ block area の
 * depth を 0 reset」 logic を 1〜2 pass で実装できない (= test/write の value 分離
 * が GL spec で不可能)。
 *
 * <h2>Plan Z* の修正方針</h2>
 *
 * <p>
 * fragment shader で sampler bind した main fb depth snapshot を read することで、
 * GL の depth test 制約を bypass する:
 *
 * <ol>
 * <li>各 portal 段で polygon mask + portal world rendering の **直後** に、 main fb
 * depth を {@link PortalRenderer#PORTAL_DEPTH_SNAPSHOT} に snapshot する (=
 * {@code snapshotPortalDepth})。</li>
 * <li>本 pipeline でこの shader を使い、 snapshot.z と vertex Color.a (= V_d marker、
 * polygon mask draw と同じ encoding) を fragment shader 内で comparison する。
 * 一致 (= polygon mask written area = sky 部分) なら {@code discard}、 一致しない
 * (= block area + AABB 外) なら {@code gl_FragDepth = 0.0} を出力。</li>
 * <li>結果: polygon mask written area の depth は V_d 維持、 それ以外は depth=0 に
 * reset。 grandchild rendering の LESS depth test
 * ({@code grandchild_world.z < existing=0}) が fall し、 grandchild が「polygon
 * mask not written area」 (= block area) に描画されない。</li>
 * </ol>
 *
 * <p>
 * これで「奥のポータルが手前 block を隠す」 root cause が断たれる、 が期待。 K-δ
 * paradigm (= portal world rendering を main fb 直接書き込み + shader pack の
 * deferred composite が portal 内に効く) を keep するため、 pre41 milestone (=
 * Complementary level mostly fine) の visual quality は維持される。
 *
 * <h2>shader</h2>
 * {@code assets/renderingportalmod/shaders/core/portal_depth_mask_clear.{vsh,fsh}}。
 * vsh は NDC を直接受けて AABB rect quad を作り、 Color.a を fsh に pass-through。
 * fsh は {@code PortalDepthSnapshot} sampler から portal world rendering 完了時点
 * の depth を読んで、 polygon mask area (= snap == V_d) なら discard、 それ以外なら
 * {@code gl_FragDepth=0.0} を書く。
 *
 * <h2>pipeline state</h2>
 * <ul>
 * <li>color write: 全 channel off (depth-only pass)</li>
 * <li>depth write: on</li>
 * <li>depth test: {@link DepthTestFunction#LEQUAL_DEPTH_TEST} (= fragment.z=0 &le;
 * existing で全 fragment が通過、 fsh の discard で polygon mask area gating)</li>
 * <li>blend: off</li>
 * <li>cull: off</li>
 * <li>vertex format: {@link DefaultVertexFormat#POSITION_COLOR}</li>
 * <li>sampler: {@code PortalDepthSnapshot} (= portal world rendering 完了時点の
 * depth が rect 範囲で snapshot された depth texture)</li>
 * </ul>
 *
 * @see PortalSkyDepthRecoverPipeline 同 pattern (= sampler bind + depth write) で
 *      polygon area sky 部分の depth を 1.0 に書き戻す既存 pipeline。
 */
public final class PortalDepthMaskClearPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER = Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_depth_mask_clear");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_depth_mask_clear"))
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

	private PortalDepthMaskClearPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
