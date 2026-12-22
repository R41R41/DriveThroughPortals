package com.renderingportal.mixin.client.view26;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.renderingportal.client.view.v26.PortalViews26;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The three places where the portal views touch the frame. */
@Mixin(GameRenderer.class)
public abstract class GameRendererViewMixin {
	/**
	 * Right after the main camera has been extracted and before the main level is extracted: every extraction
	 * overwrites the shared level render state, so the destinations are drawn first.
	 */
	@Inject(
			method = "extract",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/GameRenderer;extractCamera(Lnet/minecraft/client/DeltaTracker;F)V",
					shift = At.Shift.AFTER))
	private void renderingportal$renderViews(DeltaTracker deltaTracker, boolean advanceGameTime, CallbackInfo ci) {
		PortalViews26.onBeforeMainExtract((GameRenderer) (Object) this, deltaTracker, advanceGameTime);
	}

	/**
	 * After the whole main level render (and so after the final pass of a shader pack) and before the hand is drawn:
	 * the panes are drawn over the finished picture.
	 */
	@Inject(
			method = "renderLevel",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"))
	private void renderingportal$drawPanes(CallbackInfo ci) {
		PortalViews26.onAfterMainLevelRender((GameRenderer) (Object) this);
	}

	/** While a destination is drawn it is lit by its own light texture (the dimension's sky and ambient light). */
	@Inject(method = "levelLightmap", at = @At("HEAD"), cancellable = true)
	private void renderingportal$overrideLevelLightmap(CallbackInfoReturnable<com.mojang.renderpearl.api.textures.GpuTextureView> cir) {
		var override = PortalViews26.activeLightmap();
		if (override != null) {
			cir.setReturnValue(override);
		}
	}

	@Inject(method = "lightmap", at = @At("HEAD"), cancellable = true)
	private void renderingportal$overrideLightmap(CallbackInfoReturnable<com.mojang.renderpearl.api.textures.GpuTextureView> cir) {
		var override = PortalViews26.activeLightmap();
		if (override != null) {
			cir.setReturnValue(override);
		}
	}

	/** While a destination is drawn, its level renderer draws into the view's own target. */
	@Inject(method = "mainRenderTarget", at = @At("HEAD"), cancellable = true)
	private void renderingportal$overrideMainTarget(CallbackInfoReturnable<RenderTarget> cir) {
		RenderTarget override = PortalViews26.activeTarget();
		if (override != null) {
			cir.setReturnValue(override);
		}
	}
}
