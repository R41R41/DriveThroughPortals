package com.renderingportal.mixin.client.view121;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraFreshMixin121 {
	@Shadow
	private Entity entity;
	@Shadow
	private Level level;
	@Unique
	private Level renderingportal$lastLevel;

	/**
	 * The sky and fog colours come from a probe that follows the camera with a delay of a tick or two. In the first frame in
	 * another dimension it would still hold the old world's colours: set it to the new world at once.
	 */
	@Inject(method = {"setup", "alignWithEntity"}, at = @At("TAIL"), require = 0)
	private void renderingportal$freshAtmosphere(CallbackInfo ci) {
		if (level == null || entity == null) {
			return;
		}
		Level prev = renderingportal$lastLevel;
		renderingportal$lastLevel = level;
		if (prev == null || prev == level) {
			return;
		}
		Camera self = (Camera) (Object) this;
		self.attributeProbe().reset();
		for (int i = 0; i < 40; i++) {
			self.attributeProbe().tick(level, entity.getEyePosition());
		}
	}
}
