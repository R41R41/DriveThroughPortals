package com.renderingportal.mixin.client.view26;

import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.renderingportal.client.view.v26.PortalViews26;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererViewMixin {
	@Shadow
	@Final
	private LevelTargetBundle targets;

	@com.llamalad7.mixinextras.injector.ModifyReturnValue(method = "isSectionCompiledAndVisible", at = @At("RETURN"))
	private boolean renderingportal$ownVehicleAlways(boolean original, net.minecraft.core.BlockPos pos, long chunkFadeDuration) {
		if (original || !com.renderingportal.client.view.PortalGhosts.isExtraAt(pos)) {
			return original;
		}
		if (com.renderingportal.client.view.PortalViewContext.DEBUG_PANES) {
			com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] own vehicle in an unfinished section at {}", pos);
		}
		return true;
	}

	@Inject(method = "submitBlockOutline", at = @At("HEAD"), cancellable = true)
	private void renderingportal$noGateOutline(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.SubmitNodeCollector collector, net.minecraft.client.renderer.state.level.LevelRenderState state, CallbackInfo ci) {
		if (com.renderingportal.client.view.PortalViewContext.hidesBlockOutline(net.minecraft.client.Minecraft.getInstance())) {
			ci.cancel();
		}
	}

	/**
	 * The sky (and, with improved transparency, the clouds) is drawn with the plain projection; the terrain and
	 * everything after it uses the oblique projection that clips at the exit plane. This pass switches between them.
	 */
	@Inject(
			method = "render",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/LevelRenderer;addMainPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Z)V"))
	private void renderingportal$addObliquePass(CallbackInfo ci, @Local FrameGraphBuilder frame) {
		GpuBufferSlice slice = PortalViews26.pendingObliqueProjection();
		if (slice == null) {
			return;
		}
		FramePass pass = frame.addPass("renderingportal_oblique_projection");
		this.targets.main = pass.readsAndWrites(this.targets.main);
		pass.executes(() -> com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(slice, com.mojang.blaze3d.ProjectionType.PERSPECTIVE));
	}
}
