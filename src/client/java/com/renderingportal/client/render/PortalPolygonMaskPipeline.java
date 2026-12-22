package com.renderingportal.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * v0.9.11-pre10 (K-δ-step1 (e)): main fb の portal polygon 内の depth を 1.0 に
 * 上書きするための専用 RenderPipeline。
 *
 * <h2>役割</h2>
 * <p>K-δ-step1 (d) revised (= pre9) で「main fb depth を全画面 1.0 で clear」
 * していたが、 これでは portal world rendering が portal polygon の AABB ではなく
 * **全画面**で通過してしまい、 portal polygon と AABB の隔たりに portal world
 * が漏れて視認できるジャギーが発生した。
 *
 * <p>step1 (e) では:
 * <ol>
 *   <li>main fb depth を 0.0 (= 一番手前) で clear する</li>
 *   <li>このパイプラインで portal の 4 corner を NDC 直接で受け取り、 polygon 内
 *       depth を 1.0 (= 一番遠) で書き戻す</li>
 *   <li>portal world rendering は LESS / LEQUAL depth test で polygon 外
 *       (depth=0.0) の fragment を確実に discard する</li>
 * </ol>
 *
 * <p>結果として「portal の中だけに portal world、 polygon 外には main world」 が
 * pixel 単位で成立する (= AABB ベースの暫定挙動の jagged edge を解消)。
 *
 * <h2>shader</h2>
 * {@code assets/renderingportalmod/shaders/core/portal_polygon_mask.{vsh,fsh}} は
 * vanilla / Iris の uniform layout に依存せず、 NDC 座標を直接受け取り
 * {@code gl_Position = vec4(pos.xy, 1.0, 1.0)} を出力するだけ。 Iris は uniform
 * 構成を見て deferred shader に書き換えるかを判定するため、 uniform を一切
 * 使わない自作 shader は **介入対象外**。 Iris ON+pack 環境でも同じ挙動になる。
 *
 * <h2>pipeline state</h2>
 * <ul>
 *   <li>color write: 全 channel off ({@link RenderPipeline.Builder#withColorWrite(boolean)})</li>
 *   <li>depth write: on ({@link RenderPipeline.Builder#withDepthWrite(boolean)})</li>
 *   <li>depth test: {@link DepthTestFunction#GREATER_DEPTH_TEST} (= fragment depth
 *       (=1.0、 fsh で明示) &gt; existing depth (= 0.0 で clear 済み) で常に通過。
 *       NO_DEPTH_TEST + DepthWrite=true の組み合わせは Mojang blaze3d 実装で
 *       depth write が無効化される疑いがあったため、 pre11 で明示的な test func に
 *       変更して確実に depth write させる。 polygon mask 自身が複数 triangle で
 *       overlap した場合も「1.0 &gt; 1.0」 → false で discard なので、 結局 polygon
 *       内 depth は 1.0 で安定する)</li>
 *   <li>blend: off</li>
 *   <li>cull: off (= portal を裏側から見ても polygon mask が機能するように)</li>
 *   <li>vertex format: {@link DefaultVertexFormat#POSITION} ({@code in vec3 Position;}
 *       のみ)、 {@link VertexFormat.Mode#TRIANGLES}</li>
 * </ul>
 */
public final class PortalPolygonMaskPipeline {
	private static final String NAMESPACE = "renderingportalmod";
	private static final Identifier SHADER =
			Identifier.fromNamespaceAndPath(NAMESPACE, "core/portal_polygon_mask");

	// pre15: vanilla の POSITION_COLOR_SNIPPET を borrow する。
	// snippet borrow で vsh の `Position` / `Color` attribute と `ProjMat` /
	// `ModelViewMat` uniform が pipeline に declare される。 pre14 まで使って
	// いた TRANSFORMS_AND_PROJECTION_SNIPPET は POSITION のみ対応で Color
	// attribute が無く、 sky color を vertex 経由で渡せなかった。 pre15 では
	// polygon mask が sky 塗装も兼ねるため POSITION_COLOR 形式に切替。
	// color write は **on** (= sky color を polygon 内に書く)。 後段の portal
	// world block / entity がそれを上書きするので、 sky が見える領域だけに
	// 残る = portal world の正しい sky 表現になる。
	public static final RenderPipeline PIPELINE = RenderPipelines.register(
			RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/portal_polygon_mask"))
					.withVertexShader(SHADER)
					.withFragmentShader(SHADER)
					.withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
					.withDepthTestFunction(DepthTestFunction.GREATER_DEPTH_TEST)
					.withDepthWrite(true)
					.withCull(false)
					.withoutBlend()
					.build());

	private PortalPolygonMaskPipeline() {
	}

	public static String pipelineLocation() {
		return PIPELINE.getLocation().toString();
	}
}
