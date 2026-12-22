package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.10.0-pre6: 再帰描画の child portal (depth >= 1) 用の polygon mask pipeline。
 *
 * <h2>役割</h2>
 *
 * <p>
 * root portal (depth=0) では {@link PortalPolygonMaskPipeline} を使い、
 * AABB clear で depth=0 を準備した上で polygon area に depth=1.0 を書く
 * (GREATER test、 vertex Color.a=1.0 → fragment.z=1.0)。
 *
 * <p>
 * child portal (depth>=1) ではこちらの pipeline を使う。
 * {@link DepthTestFunction#LESS_DEPTH_TEST} で「fragment.z &lt; current.z」 で
 * 通すことで、 「親 layer の marker depth (= V_{i-1}) より小さい layer-specific
 * marker depth (= V_i = 1.0 - i*0.001)」 を書く。 結果、 親 polygon area 内
 * (= depth=V_{i-1}) のみ通り、 子 layer marker V_i で上書きされる。
 *
 * <h2>原理 (layer-specific marker scheme)</h2>
 *
 * <p>
 * 各 layer i で polygon mask が書く marker depth value:
 * <ul>
 * <li>layer 0 (root): V_0 = 1.0</li>
 * <li>layer 1 (child): V_1 = 0.999</li>
 * <li>layer 2 (grandchild): V_2 = 0.998</li>
 * <li>layer 3: V_3 = 0.997</li>
 * </ul>
 *
 * <p>
 * vertex Color.a に V_i を渡し、 vertex shader 内で
 * {@code gl_Position.z = (Color.a * 2 - 1) * gl_Position.w} を強制すると、
 * gl_FragCoord.z = Color.a になる。 fragment shader は gl_FragDepth を
 * 出力しないので、 gl_FragCoord.z (= V_i) が depth-test/write に使われる。
 *
 * <p>
 * layer i の処理 (child):
 * <ol>
 * <li>{@code clearMainFbDepth} を **skip** (= 親 polygon area の V_{i-1} を保持)</li>
 * <li>このパイプラインで child polygon 形を draw。 fragment.z = V_i、
 *     LESS test → fragment.z < current で通る = current > V_i area で通る:
 *     <ul>
 *     <li>親 polygon area 内 (current=V_{i-1}=V_i+0.001 > V_i): 通る → write V_i</li>
 *     <li>親 polygon area 外 親 AABB 内 (current=0): 0 not > V_i fall</li>
 *     <li>親 AABB 外 (current=main world depth): 通常 < 1.0 だが LESS test で
 *         current > V_i area = current > 0.999 area のみ通る → ほぼ無し
 *         (ここは scissor で 親 AABB に limit されているので関係なし)</li>
 *     </ul>
 *     → 「親 polygon area 内 child polygon area 内」 area のみ marker=V_i 書かれる</li>
 * <li>portal world rendering は LESS test で fragment.z < current で通る:
 *     fragment.z = block.z (= 0..1)、 current = V_i (= 0.999) → 通常 block.z &lt;
 *     0.999 通る → 描画。 但し portal world rendering の depth-write は **off**
 *     にする必要 (= V_i marker を保持、 grandchild segment で再度 LESS test
 *     できるように)</li>
 * <li>grandchild segment では同 pipeline で fragment.z=V_{i+1}=V_i-0.001、
 *     LESS test で current=V_i area (= child layer の marker area = 親 polygon
 *     area 内 child polygon area 内 area) のみ通る → AND 制約成立</li>
 * </ol>
 *
 * <h2>pipeline state</h2>
 * <ul>
 * <li>color write: on (= sky color、 後段 portal world rendering で上書き)</li>
 * <li>depth write: on (= layer marker V_i を書く)</li>
 * <li>depth test: {@link DepthTestFunction#LESS_DEPTH_TEST}</li>
 * <li>blend: off</li>
 * <li>cull: off (= 裏側からも polygon mask が機能するように)</li>
 * <li>vertex format: {@link DefaultVertexFormat#POSITION_COLOR},
 *     {@link VertexFormat.Mode#TRIANGLES}</li>
 * </ul>
 */
public final class PortalPolygonMaskRecursePipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER =
			Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_polygon_mask");

	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_polygon_mask_recurse"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withDepthTestFunction(DepthTestFunction.LESS_DEPTH_TEST)
					.withDepthWrite(true)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalPolygonMaskRecursePipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
