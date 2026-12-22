package com.renderingportal.mixin.client;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * vanilla {@link LevelRenderer} の private field を portal の entity 描画
 * （v0.9.7-pre1 foundation）から借用するための accessor mixin。
 *
 * <p>portal frame は vanilla {@link LevelRenderer#renderLevel} の中盤
 * （block entity 描画タイミング、 つまり {@code renderMain} の真ん中）で実行される。
 * その時点で:
 * <ul>
 *   <li>{@link LevelRenderState#entityRenderStates} は{@code fillEntityRenderStates} で
 *       既に更新済み（同フレームの全 entity の visual state が揃っている）。</li>
 *   <li>{@link FeatureRenderDispatcher} は {@code OrderedRenderCommandQueueImpl} を内部に持ち、
 *       {@code render()} で queue を flush して各 sub-renderer
 *       (model / fire / label / leash / item / ...) が batched draw を行う。</li>
 *   <li>vanilla の entity 描画はまだ呼ばれていない（block entity 描画と同じ pass の後段）
 *       ので、queue / immediate vertex buffers は空。 portal が借りても vanilla の
 *       後続描画と干渉しない。</li>
 * </ul>
 *
 * <p>portal は仮想カメラから見た「同じ entity」を別視点で描画したい：
 * <ol>
 *   <li>{@code worldRenderState.entityRenderStates} を借りる（同フレームの state なので
 *       仮想カメラから見ても visual は正しい）。</li>
 *   <li>{@code entityRenderDispatcher} を借りて queue に submit & flush。</li>
 *   <li>{@code RenderSystem.outputColorTextureOverride} で portal target に書き込み先を切替。</li>
 * </ol>
 *
 * <p>Field 名は yarn 1.21.11+build.4 mappings に従う。
 */
@Mixin(LevelRenderer.class)
public interface WorldRendererAccessor {
	@Accessor("levelRenderState")
	LevelRenderState renderingportalmod$getWorldRenderState();

	@Accessor("featureRenderDispatcher")
	FeatureRenderDispatcher renderingportalmod$getEntityRenderDispatcher();
}
