package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.9.11-pre24 (Plan T): portal の screen-space AABB 内の main fb depth を 0.0 に
 * 書き戻すための専用 RenderPipeline。
 *
 * <h2>役割</h2>
 * <p>pre10〜pre23 では「main fb depth を全画面 0.0 で clear」 していたが、 これにより
 * shader pack (Iris/BSL/Complementary 等) の cloud post-process が「全画面の depth が
 * portal mod 操作中に 0.0」 を Iris 中間 depth fb に snapshot してしまい、 portal の
 * 描画完了後に AABB 内 depth を元 main world depth に戻しても shader pack composite が
 * 古い snapshot (= 全画面 depth=0) を参照して雲が AABB 矩形で「切り取られる」 現象が
 * 発生していた (= ライさん pre20 / pre23 報告)。
 *
 * <p>pre24 では全画面 clear をやめ、 portal の AABB 内のみ depth=0 にする。 AABB 外は
 * portal mod が一切触らないので、 shader pack の cloud composite は AABB 外の元 main
 * world depth を確実に見る → 雲は AABB 外で切れない。
 *
 * <p>AABB 内については相変わらず「0.0 → polygon 内 1.0 → portal world depth → AABB 内
 * depth 復元」 の流れだが、 影響は portal 周辺の局所的な領域 (= polyMask AABB) のみに
 * 限定される。
 *
 * <h2>shader</h2>
 * {@code assets/renderingportalmod/shaders/core/portal_aabb_depth_clear.{vsh,fsh}} は
 * NDC (= screen-space [-1,1]) を直接受け取り、 {@code gl_Position = vec4(ndcX, ndcY, -1.0, 1.0)}
 * で MVP transform を bypass する。 fsh は {@code gl_FragDepth = 0.0} を強制。 polygon mask
 * pipeline (= world coord を MVP で投影) とは挙動が異なるので別 pipeline。
 *
 * <h2>pipeline state</h2>
 * <ul>
 *   <li>color write: 全 channel off (depth-only pass)</li>
 *   <li>depth write: on</li>
 *   <li>depth test: {@link DepthTestFunction#LEQUAL_DEPTH_TEST}
 *       (= fragment.z=0.0 &le; existing で通過 → 既存 depth が 0.0 以上なら全部通過。
 *       NO_DEPTH_TEST + DepthWrite=true は Mojang blaze3d 実装で write 無効化される
 *       疑いがあるため、 明示的な test func を指定)</li>
 *   <li>blend: off</li>
 *   <li>cull: off</li>
 *   <li>vertex format: {@link DefaultVertexFormat#POSITION_COLOR} (= polygon mask と同じ format
 *       で BufferBuilder を共有しやすくする。 Color attribute は使わないが declare 必須)</li>
 * </ul>
 */
public final class PortalAabbDepthClearPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER =
			Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_aabb_depth_clear");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_aabb_depth_clear"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST)
					.withDepthWrite(true)
					.withColorWrite(false)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalAabbDepthClearPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
