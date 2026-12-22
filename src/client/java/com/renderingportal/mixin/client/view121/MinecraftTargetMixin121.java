package com.renderingportal.mixin.client.view121;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.renderingportal.client.view.v121.PortalViews121;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class MinecraftTargetMixin121 {
	/** While a destination is drawn, its level renderer draws into the view's own target. */
	@Inject(method = "getMainRenderTarget", at = @At("HEAD"), cancellable = true)
	private void renderingportal$overrideMainTarget(CallbackInfoReturnable<RenderTarget> cir) {
		RenderTarget override = PortalViews121.activeTarget();
		if (override != null) {
			cir.setReturnValue(override);
		}
	}
}
