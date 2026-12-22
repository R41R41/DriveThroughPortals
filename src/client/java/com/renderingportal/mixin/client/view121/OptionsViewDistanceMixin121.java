package com.renderingportal.mixin.client.view121;

import com.renderingportal.client.view.PortalViewSettings;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The destination of a portal is drawn with a shorter view distance (the main view is not affected). */
@Mixin(Options.class)
public abstract class OptionsViewDistanceMixin121 {
	@Inject(method = "getEffectiveRenderDistance", at = @At("HEAD"), cancellable = true)
	private void renderingportal$viewDistance(CallbackInfoReturnable<Integer> cir) {
		int override = PortalViewSettings.renderDistanceOverride();
		if (override > 0) {
			cir.setReturnValue(override);
		}
	}
}
