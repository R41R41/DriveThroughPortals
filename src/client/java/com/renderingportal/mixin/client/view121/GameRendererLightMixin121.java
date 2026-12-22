package com.renderingportal.mixin.client.view121;

import com.renderingportal.client.view.v121.PortalViews121;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public abstract class GameRendererLightMixin121 {
	/** The light texture of a view reads the environment of the view's camera, not of the player's. */
	@Inject(method = "getMainCamera", at = @At("HEAD"), cancellable = true)
	private void renderingportal$lightCamera(CallbackInfoReturnable<net.minecraft.client.Camera> cir) {
		net.minecraft.client.Camera c = com.renderingportal.client.view.PortalViewContext.viewCamera();
		if (c != null) {
			com.renderingportal.client.view.PortalViewContext.viewCameraHits++;
			cir.setReturnValue(c);
		}
	}

	/** While a destination is drawn it is lit by its own light texture (the dimension's sky and ambient light). */
	@Inject(method = "lightTexture", at = @At("HEAD"), cancellable = true)
	private void renderingportal$overrideLightTexture(CallbackInfoReturnable<LightTexture> cir) {
		LightTexture override = PortalViews121.activeLight();
		if (override != null) {
			cir.setReturnValue(override);
		}
	}
}
