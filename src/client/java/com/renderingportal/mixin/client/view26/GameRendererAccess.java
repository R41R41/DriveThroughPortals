package com.renderingportal.mixin.client.view26;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(GameRenderer.class)
public interface GameRendererAccess {
	@Accessor("globalSettingsUniform")
	GlobalSettingsUniform renderingportal$globalSettingsUniform();

	@Accessor("mainCamera")
	Camera renderingportal$mainCamera();

	@Invoker("bobHurt")
	void renderingportal$bobHurt(CameraRenderState cameraState, PoseStack poseStack);

	@Invoker("bobView")
	void renderingportal$bobView(CameraRenderState cameraState, PoseStack poseStack);
}
