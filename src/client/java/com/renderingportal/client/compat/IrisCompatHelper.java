package com.renderingportal.client.compat;

import com.renderingportal.RenderingPortalMod;

import java.lang.reflect.Method;

/**
 * Iris Shaders mod との互換性ヘルパ（v0.9.10-pre3 で導入）。
 *
 * <h2>背景</h2>
 * shader pack ON の Iris 環境では、 portal の中身を別 framebuffer
 * （{@link com.renderingportal.client.render.PortalRenderTarget}）に書こうとして
 * {@code RenderSystem.outputColorTextureOverride(portalColor, portalDepth)} を呼んでも、
 * Iris の internal が「全 draw を自分の GBuffer に redirect」 しているため override
 * は無視され、 portal の draw が main framebuffer に漏れる。 結果として:
 * <ul>
 *   <li>portal target は touched されないので clear color (= sky color) のまま →
 *       portal 内が「昼=白 / 夜=黒」 の単色に見える</li>
 *   <li>portal の中身（block / entity / sky）が main 世界に重ね描きされる →
 *       「main 世界の二重描画 + portal の向こうにいる自分のスキンが portal 外に見える」</li>
 * </ul>
 *
 * <h2>解決策（戦略 Y-Iris）</h2>
 * Iris のソース（{@code IrisRenderingPipeline.java}）を読むと:
 * <pre>
 *   public boolean shouldOverrideShaders() {
 *       return isRenderingWorld &amp;&amp; isMainBound;
 *   }
 * </pre>
 * となっており、 {@code isMainBound = false} の状態だと Iris は draw を自分の経路に
 * redirect せず、 vanilla 経路（=  {@code RenderSystem.outputColorTextureOverride}
 * が機能する）に流す。
 *
 * <p>このヘルパは {@code Iris.getPipelineManager().getPipelineNullable().setIsMainBound(...)}
 * を reflection で呼び出す。 portal の中身を別 fb に描画する直前に
 * {@link #setIsMainBound(boolean) setIsMainBound(false)} を、 完了後に
 * {@code setIsMainBound(true)} を呼ぶ。
 *
 * <h2>Iris not loaded / pipeline not initialized 時の挙動</h2>
 * Iris クラスが見つからない場合、 もしくは shader pack OFF / compile failed で pipeline
 * が {@code null} の場合は no-op。 Iris OFF 環境への regression は出ない。
 *
 * <h2>API 安定性</h2>
 * これは Iris の <strong>internal API</strong> に依存する。 Iris の major version
 * upgrade で {@code setIsMainBound} が削除された場合、 この hook は no-op fallback に
 * 落ちる（{@link #IRIS_AVAILABLE} は static 初期化時に判定）。
 */
public final class IrisCompatHelper {
	private static final boolean IRIS_AVAILABLE;
	private static final Method GET_PIPELINE_MANAGER;
	private static final Method GET_PIPELINE_NULLABLE;
	private static final Method SET_IS_MAIN_BOUND;

	static {
		boolean available = false;
		Method getPipelineManager = null;
		Method getPipelineNullable = null;
		Method setIsMainBound = null;
		try {
			Class<?> irisClass = Class.forName("net.irisshaders.iris.Iris");
			getPipelineManager = irisClass.getMethod("getPipelineManager");
			Class<?> pipelineManagerClass = Class.forName(
					"net.irisshaders.iris.pipeline.PipelineManager");
			getPipelineNullable = pipelineManagerClass.getMethod("getPipelineNullable");
			Class<?> pipelineClass = Class.forName(
					"net.irisshaders.iris.pipeline.WorldRenderingPipeline");
			setIsMainBound = pipelineClass.getMethod("setIsMainBound", boolean.class);
			available = true;
			RenderingPortalMod.LOGGER.info(
					"[IrisCompatHelper] Iris detected, internal API hooks resolved (setIsMainBound)");
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.info(
					"[IrisCompatHelper] Iris not detected or API mismatch ({}: {}). Compat hooks disabled.",
					t.getClass().getSimpleName(), t.getMessage());
		}
		IRIS_AVAILABLE = available;
		GET_PIPELINE_MANAGER = getPipelineManager;
		GET_PIPELINE_NULLABLE = getPipelineNullable;
		SET_IS_MAIN_BOUND = setIsMainBound;
	}

	private IrisCompatHelper() {
	}

	/**
	 * Iris クラスが load されていて internal API hook の解決に成功したかどうか。
	 * HUD で表示するために公開。
	 */
	public static boolean isAvailable() {
		return IRIS_AVAILABLE;
	}

	/**
	 * Iris pipeline に main framebuffer の bind 状態を通知。
	 *
	 * <p>{@code false} を渡すと Iris の {@code shouldOverrideShaders()} が
	 * {@code false} を返すようになり、 portal の draw が vanilla 経路（=
	 * {@code RenderSystem.outputColorTextureOverride} で portal target に redirect
	 * された経路）に流れる。 {@code true} で main framebuffer 経路に復帰させる。
	 *
	 * <p>Iris not loaded / pipeline not initialized（shader pack OFF or compile
	 * failed）の場合は no-op。
	 */
	public static void setIsMainBound(boolean bound) {
		if (!IRIS_AVAILABLE) {
			return;
		}
		try {
			Object pipelineManager = GET_PIPELINE_MANAGER.invoke(null);
			if (pipelineManager == null) {
				return;
			}
			Object pipeline = GET_PIPELINE_NULLABLE.invoke(pipelineManager);
			if (pipeline == null) {
				return;
			}
			SET_IS_MAIN_BOUND.invoke(pipeline, bound);
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.warn(
					"[IrisCompatHelper] setIsMainBound({}) failed: {}",
					bound, t.getMessage());
		}
	}

	/**
	 * 直近の {@code setIsMainBound} 呼出時に shader pack が active だったかを推定する
	 * （HUD 用）。 reflection で {@code IrisApi.isShaderPackInUse()} を呼ぶ。
	 */
	public static boolean isShaderPackInUse() {
		if (!IRIS_AVAILABLE) {
			return false;
		}
		try {
			Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
			Object api = apiClass.getMethod("getInstance").invoke(null);
			Object result = apiClass.getMethod("isShaderPackInUse").invoke(api);
			return result instanceof Boolean b && b;
		} catch (Throwable t) {
			return false;
		}
	}
}
