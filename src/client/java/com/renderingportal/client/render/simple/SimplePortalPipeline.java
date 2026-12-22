package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;

/**
 * Simplified portal renderer 用の RenderPipeline 解決ラッパ。
 *
 * <h2>v0.9.5 (戦略 Y): vanilla {@link ChunkSectionLayer} の pipeline を multi-pass
 * で使う</h2>
 *
 * <p>
 * 1.21.11 の vanilla には block 描画用の完成済 pipeline 一式
 * （shader: {@code core/block}, vertex format:
 * {@code POSITION_COLOR_TEXTURE_LIGHT_NORMAL},
 * sampler: Sampler0 (block atlas) + Sampler2 (lightmap), uniform:
 * Fog + DynamicTransforms + Projection）があり、layer ごとに draw state
 * （depth write、blend、alpha cutoff、mipmap）が異なる pipeline が用意されている。
 *
 * <p>
 * v0.9.5-pre8 まで戦略 Y は {@link RenderPipelines#SOLID_BLOCK} 1 本で
 * SOLID + CUTOUT 両方を描画していたが、SOLID_BLOCK pipeline は alpha discard
 * のしきい値が CUTOUT 用と異なり、葉や草の半透明 pixel が「白っぽい四角」
 * として描かれていた。pre8 からは layer ごとに正しい pipeline で別 pass を
 * 発行する（multi-pass）。
 *
 * <h2>v0.9.10 (戦略 X / Phase 5): 完全独立な自作 pipeline</h2>
 *
 * <p>
 * {@code assets/renderingportalmod/shaders/core/portal_world.{vsh,fsh}} を
 * vanilla {@code core/block} の完全コピーで用意し、 portal target 専用の
 * 独立 pipeline {@code SOLID_X} / {@code CUTOUT_X} を
 * {@link RenderPipeline.Builder}
 * で組み立てる。 これにより Sodium/Iris の {@code minecraft:core/block} 改変
 * からも完全独立になり、 shader pack ON 時の portal 内破綻リスクをゼロにする。
 *
 * <p>
 * SOLID と CUTOUT は {@link #USE_STRATEGY_X_SOLID} /
 * {@link #USE_STRATEGY_X_CUTOUT}
 * で個別切替できる。 自作 pipeline はクラス初期化時に
 * {@link RenderPipelines#register} で登録され、 リソース reload で shader が
 * compile される。 {@link #solidLocation()} / {@link #cutoutLocation()} を HUD
 * に表示してロード結果を実機検証できる。
 *
 * <p>
 * 移行段階:
 * <ul>
 * <li>Phase 5.1: shader resource ({@code portal_world.vsh / .fsh}) 追加。
 * [達成]</li>
 * <li>Phase 5.2: 自作 pipeline 定義 + flag で切替 + HUD 表示。 [達成]</li>
 * <li>Phase 5.3 (現在): SOLID のみ切替。 CUTOUT は vanilla のまま。</li>
 * <li>Phase 5.4: CUTOUT 切替。</li>
 * <li>Phase 5.5: vanilla 経路の削除。</li>
 * </ul>
 */
public final class SimplePortalPipeline {

	/**
	 * {@code true} で SOLID layer の portal 描画が自作 shader + 自作 pipeline
	 * 経路を使う。
	 *
	 * <h3>v0.9.10 までの設計 (= true)</h3>
	 * 旧 RTT paradigm では portal target = vanilla format の独立 framebuffer に
	 * 描画していたので、 Sodium/Iris の介入を**防ぐ**ために自作 identifier の
	 * 自作 pipeline (SOLID_X) を使うのが正解だった。 v0.9.10 まで
	 * {@code true}。
	 *
	 * <h3>v0.9.11 (K-δ paradigm) で false に切替</h3>
	 * K-δ では描画先が main fb (= shader pack 環境では Iris の deferred GBuffer
	 * 互換 fb) になる。 ここに「Iris に介入されない vanilla shader」 で書こうと
	 * すると、 GBuffer format mismatch で silent に discard される (= 描画
	 * されない)。 v0.9.11-pre1 で SOLID block が shader pack 環境で消える事象が
	 * 発生したのはこれが原因。
	 *
	 * <p>
	 * K-δ では逆に **Iris の介入を許す** 必要がある (= shader pack 用の
	 * deferred shader (`gbuffers_terrain` 等) に Iris が書き換えるので GBuffer
	 * に正しく書ける)。 そのため vanilla {@code RenderPipelines.SOLID_BLOCK} を
	 * 使う。 entity は元から vanilla pipeline (= POSITION_TEX_COLOR_NORMAL 系)
	 * で機能していた、 と整合する。
	 *
	 * <p>
	 * 自作 pipeline (SOLID_X) は K-δ paradigm 下では役目を終える。
	 * 段階的に削除予定 (= step1 (b) で clipping plane を入れる方法も vanilla
	 * pipeline に対する mixin / post-process に paradigm 変更)。
	 * ふｌｌふｌｌ
	 */
	private static final boolean USE_STRATEGY_X_SOLID = false;

	/**
	 * {@code true} で CUTOUT layer の portal 描画が自作 shader + 自作 pipeline
	 * 経路を使う。 Phase 5.4 でこちらも {@code true} に切り替える。
	 * SOLID と CUTOUT を個別検証することで、 もし regression が出ても
	 * どちらの pipeline が原因か切り分けやすい。
	 */
	private static final boolean USE_STRATEGY_X_CUTOUT = false;

	/** 自作 pipeline の location prefix。 */
	private static final String PIPELINE_NAMESPACE = "renderingportalmod";

	/** 自作 shader の identifier （vsh / fsh 共通）。 */
	private static final Identifier PORTAL_WORLD_SHADER = Identifier.fromNamespaceAndPath(PIPELINE_NAMESPACE, "core/portal_world");

	/**
	 * 自作 SOLID pipeline。 vanilla {@code BLOCK_SNIPPET} と同じ snippet 構成
	 * （{@code FOG_AND_SAMPLERS_SNIPPET} +
	 * {@code TRANSFORMS_AND_PROJECTION_SNIPPET}）
	 * を借用するので、 uniform / sampler の slot 名は {@code SOLID_BLOCK} と
	 * 完全互換（{@code Sampler0} / {@code Sampler2} / {@code Fog} /
	 * {@code DynamicTransforms} / {@code Projection}）。
	 *
	 * <p>
	 * shader だけ {@code minecraft:core/block} →
	 * {@code renderingportalmod:core/portal_world}
	 * に差し替えるため、 Sodium/Iris は識別子が違うため介入しない。
	 */
	private static final RenderPipeline SOLID_X = RenderPipelines.register(
			RenderPipeline.builder(
					RenderPipelines.GENERIC_BLOCKS_SNIPPET,
					RenderPipelines.MATRICES_PROJECTION_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(PIPELINE_NAMESPACE, "pipeline/portal_solid"))
					.withVertexShader(PORTAL_WORLD_SHADER)
					.withFragmentShader(PORTAL_WORLD_SHADER)
					.build());

	/**
	 * 自作 CUTOUT pipeline。 SOLID_X と同じ shader を使い、
	 * {@code withShaderDefine("ALPHA_CUTOUT", 0.5F)} で fragment 内の
	 * {@code #ifdef ALPHA_CUTOUT} を有効化する（vanilla {@code CUTOUT_BLOCK} と
	 * 同じ閾値 0.5）。
	 */
	private static final RenderPipeline CUTOUT_X = RenderPipelines.register(
			RenderPipeline.builder(
					RenderPipelines.GENERIC_BLOCKS_SNIPPET,
					RenderPipelines.MATRICES_PROJECTION_SNIPPET)
					.withLocation(Identifier.fromNamespaceAndPath(PIPELINE_NAMESPACE, "pipeline/portal_cutout"))
					.withVertexShader(PORTAL_WORLD_SHADER)
					.withFragmentShader(PORTAL_WORLD_SHADER)
					.withShaderDefine("ALPHA_CUTOUT", 0.5F)
					.build());

	private SimplePortalPipeline() {
	}

	/**
	 * SOLID layer (不透明な block) 用 pipeline。
	 * depth write on / blend off / alpha discard なし / mipmap on。
	 *
	 * <p>
	 * {@link #USE_STRATEGY_X_SOLID} の値で経路が切り替わる:
	 * <ul>
	 * <li>{@code false}: {@link RenderPipelines#SOLID_BLOCK}（vanilla 経路）</li>
	 * <li>{@code true} (現在): {@link #SOLID_X}（自作 shader 経路）</li>
	 * </ul>
	 */
	public static RenderPipeline solid() {
		return USE_STRATEGY_X_SOLID ? SOLID_X : RenderPipelines.SOLID_BLOCK;
	}

	/**
	 * CUTOUT layer (花、草、葉、grass_block の overlay 等) 用 pipeline。
	 * depth write on / blend off / alpha discard あり (≒ 0.5) / mipmap off。
	 *
	 * <p>
	 * {@link #USE_STRATEGY_X_CUTOUT} の値で経路が切り替わる:
	 * <ul>
	 * <li>{@code false} (現在): {@link RenderPipelines#CUTOUT_BLOCK}（vanilla 経路）</li>
	 * <li>{@code true}: {@link #CUTOUT_X}（自作 shader 経路）</li>
	 * </ul>
	 */
	public static RenderPipeline cutout() {
		return USE_STRATEGY_X_CUTOUT ? CUTOUT_X : RenderPipelines.CUTOUT_BLOCK;
	}

	/** HUD 用：SOLID layer が戦略 X 経路か。 */
	public static boolean isStrategyXSolidEnabled() {
		return USE_STRATEGY_X_SOLID;
	}

	/** HUD 用：CUTOUT layer が戦略 X 経路か。 */
	public static boolean isStrategyXCutoutEnabled() {
		return USE_STRATEGY_X_CUTOUT;
	}

	/** HUD 用：現在 SOLID 描画に使われている pipeline の location 文字列。 */
	public static String solidLocation() {
		return solid().getLocation().toString();
	}

	/** HUD 用：現在 CUTOUT 描画に使われている pipeline の location 文字列。 */
	public static String cutoutLocation() {
		return cutout().getLocation().toString();
	}

	/**
	 * HUD 用：自作 SOLID pipeline ({@link #SOLID_X}) の location 文字列。
	 * Phase 5.2 では描画には使われないが、 shader compile が成功したか
	 * （= ShaderLoader が pipeline を見つけて shader を load できたか）の
	 * 副次確認として表示する。
	 */
	public static String strategyXSolidLocation() {
		return SOLID_X.getLocation().toString();
	}

	/** HUD 用：自作 CUTOUT pipeline ({@link #CUTOUT_X}) の location 文字列。 */
	public static String strategyXCutoutLocation() {
		return CUTOUT_X.getLocation().toString();
	}

	/**
	 * 旧 API（1 pass 用）。pre8 から multi-pass 化したので呼び出し側は
	 * {@link #solid()} / {@link #cutout()} を直接使う。互換のため SOLID を返す。
	 *
	 * @deprecated use {@link #solid()} or {@link #cutout()} explicitly.
	 */
	@Deprecated
	public static RenderPipeline get() {
		return solid();
	}
}
