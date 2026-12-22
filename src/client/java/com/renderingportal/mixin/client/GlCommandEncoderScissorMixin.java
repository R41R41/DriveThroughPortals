package com.renderingportal.mixin.client;

import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.render.PortalRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Supplier;

/**
 * v0.9.11-pre27: vanilla の {@link GlCommandEncoder#createRenderPass} の戻り値に
 * 自動で scissor を入れる mixin。
 *
 * <h2>解決する問題</h2>
 * <p>
 * portal world rendering 中に entity (mob / item / nameplate / particle) は
 * vanilla の
 * {@code dispatcher.render()} → {@code immediate.draw()} 経路で描画される。 この経路は内部で
 * {@link RenderPass} を作るが、 portal mod 側からは API として scissor を渡せない。
 *
 * <p>
 * 結果、 entity が portal の AABB 外に「漏れて」 描画される。 さらに Iris ON では entity が
 * gbuffer に書かれ、 後段の post-process で main fb に再合成されるため、 portal mod の
 * {@code restoreMainFramebufferOutsideRegion} で AABB 外を main world color
 * に上書きしても
 * Iris の post-process で再度 entity が出てきてしまう (= 拭き取り無効化)。
 *
 * <h2>方針</h2>
 * <p>
 * {@link PortalRenderer#currentScissor()} は portal-loop の中、 各 portal の世界描画中だけ
 * non-null になる (= {@code renderSinglePortal} 呼び出し時のみ)。 この間に作られる全
 * {@link RenderPass} に対して自動で
 * {@link RenderPass#enableScissor(int, int, int, int)} を
 * 呼ぶことで、 entity 描画も含めた **全 vanilla 描画経路** が portal AABB 内に物理的に制限される。
 *
 * <p>
 * portal-loop の外では {@code currentScissor()} が null なので何も起きない (= vanilla
 * 描画への影響なし)。 portal mod 自身が直接 {@code createRenderPass} する箇所 (= terrain /
 * celestial / clearMainFbDepth / writePortalPolygonMask) もこの mixin を通るが、 同じ
 * scissor を二重設定するだけなので副作用なし。
 *
 * <h2>backup/restore copy への影響なし</h2>
 * <p>
 * {@code backupMainFramebuffer} / {@code restoreMainFramebufferOutsideRegion} /
 * {@code restorePortalAabbDepth} は {@code copyTextureToTexture} を使い、
 * {@code createRenderPass} を経由しないので scissor の影響を受けない。
 */
@Mixin(GlCommandEncoder.class)
public abstract class GlCommandEncoderScissorMixin {

	@Inject(method = "createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/OptionalInt;)Lcom/mojang/blaze3d/systems/RenderPass;", at = @At("RETURN"))
	private void renderingportalmod$injectScissorColorOnly(
			Supplier<String> label,
			GpuTextureView color,
			OptionalInt clearColor,
			CallbackInfoReturnable<RenderPass> cir) {
		renderingportalmod$applyScissor(cir.getReturnValue());
	}

	@Inject(method = "createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/OptionalInt;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/blaze3d/systems/RenderPass;", at = @At("RETURN"))
	private void renderingportalmod$injectScissorColorDepth(
			Supplier<String> label,
			GpuTextureView color,
			OptionalInt clearColor,
			GpuTextureView depth,
			OptionalDouble clearDepth,
			CallbackInfoReturnable<RenderPass> cir) {
		renderingportalmod$applyScissor(cir.getReturnValue());
	}

	@Unique
	private static void renderingportalmod$applyScissor(RenderPass pass) {
		if (pass == null) {
			return;
		}
		PortalRenderer.ScreenRect rect = PortalRenderer.currentScissor();
		if (rect == null) {
			return;
		}
		try {
			pass.enableScissor(rect.x(), rect.y(), rect.w(), rect.h());
		} catch (Throwable t) {
			// 安全側: 何らかの理由で enableScissor が失敗しても vanilla の描画は通す。
			// 実害は「entity 漏れが残る」 だけで、 vanilla 描画パイプラインは壊れない。
			RenderingPortalMod.LOGGER.warn(
					"[GlCommandEncoderScissorMixin] enableScissor failed: {}", t.toString());
		}
	}
}
