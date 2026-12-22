package com.renderingportal.mixin.client.view121;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.renderingportal.client.view.v121.PortalViews121;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererViewMixin121 {
	@Shadow
	@Final
	private LevelTargetBundle targets;

	@com.llamalad7.mixinextras.injector.ModifyReturnValue(method = "isSectionCompiledAndVisible", at = @At("RETURN"))
	private boolean renderingportal$ownVehicleAlways(boolean original, net.minecraft.core.BlockPos pos) {
		if (original || !com.renderingportal.client.view.PortalGhosts.isExtraAt(pos)) {
			return original;
		}
		if (com.renderingportal.client.view.PortalViewContext.DEBUG_PANES) {
			com.renderingportal.RenderingPortalMod.LOGGER.info("[pane-debug] own vehicle in an unfinished section at {}", pos);
		}
		return true;
	}

	@Inject(method = "renderBlockOutline", at = @At("HEAD"), cancellable = true)
	private void renderingportal$noGateOutline(net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers, com.mojang.blaze3d.vertex.PoseStack pose, boolean translucent, net.minecraft.client.renderer.state.LevelRenderState state, CallbackInfo ci) {
		if (com.renderingportal.client.view.PortalViewContext.hidesBlockOutline(net.minecraft.client.Minecraft.getInstance())) {
			ci.cancel();
		}
	}

	/**
	 * Start of the main level render: draw the destinations first (the shared camera and entity dispatchers are
	 * set up again by the main render right after).
	 */
	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void renderingportal$renderViews(GraphicsResourceAllocator allocator, DeltaTracker deltaTracker, boolean renderOutline, Camera camera,
			Matrix4f viewRotation, Matrix4f projection, Matrix4f cullProjection, GpuBufferSlice fog, Vector4f fogColor, boolean renderSky, CallbackInfo ci) {
		PortalViews121.onBeforeMainLevel((LevelRenderer) (Object) this, deltaTracker, camera, viewRotation, projection);
	}

	/** End of the main level render: the panes are drawn over the finished picture (before the hand). */
	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void renderingportal$drawPanes(GraphicsResourceAllocator allocator, DeltaTracker deltaTracker, boolean renderOutline, Camera camera,
			Matrix4f viewRotation, Matrix4f projection, Matrix4f cullProjection, GpuBufferSlice fog, Vector4f fogColor, boolean renderSky, CallbackInfo ci) {
		PortalViews121.onAfterMainLevel((LevelRenderer) (Object) this, camera, viewRotation);
	}

	/**
	 * The sky is drawn with the plain projection; the terrain and everything after it uses the oblique projection
	 * that clips at the exit plane. This pass switches between them.
	 */
	@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;addMainPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/renderer/culling/Frustum;Lorg/joml/Matrix4f;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;ZLnet/minecraft/client/renderer/state/LevelRenderState;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/util/profiling/ProfilerFiller;)V"))
	private void renderingportal$addObliquePass(CallbackInfo ci, @Local FrameGraphBuilder frame) {
		GpuBufferSlice slice = PortalViews121.pendingObliqueProjection();
		if (slice == null) {
			return;
		}
		FramePass pass = frame.addPass("renderingportal_oblique_projection");
		this.targets.main = pass.readsAndWrites(this.targets.main);
		pass.executes(() -> com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(slice, com.mojang.blaze3d.ProjectionType.PERSPECTIVE));
	}

	// ---- dirty forwarding: the secondary renderers of the same level learn about changes too ----

	@Inject(method = "blockChanged", at = @At("HEAD"))
	private void renderingportal$blockChanged(net.minecraft.world.level.BlockGetter level, BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.blockChanged(level, pos, oldState, newState, flags));
	}

	@Inject(method = "setBlockDirty(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V", at = @At("HEAD"))
	private void renderingportal$blockDirty(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.setBlockDirty(pos, oldState, newState));
	}

	@Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"))
	private void renderingportal$sectionDirtyWithNeighbors(int x, int y, int z, CallbackInfo ci) {
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.setSectionDirtyWithNeighbors(x, y, z));
	}

	@Inject(method = "setSectionDirty(III)V", at = @At("HEAD"))
	private void renderingportal$sectionDirty(int x, int y, int z, CallbackInfo ci) {
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.setSectionDirty(x, y, z));
	}

	@Inject(method = "setSectionRangeDirty", at = @At("HEAD"))
	private void renderingportal$rangeDirty(int a, int b, int c, int d, int e, int f, CallbackInfo ci) {
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.setSectionRangeDirty(a, b, c, d, e, f));
	}

	@Inject(method = "onSectionBecomingNonEmpty", at = @At("HEAD"))
	private void renderingportal$nonEmpty(long section, CallbackInfo ci) {
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.onSectionBecomingNonEmpty(section));
	}

	@Inject(method = "onChunkReadyToRender", at = @At("HEAD"), cancellable = true)
	private void renderingportal$chunkReady(net.minecraft.world.level.ChunkPos pos, CallbackInfo ci) {
		net.minecraft.client.multiplayer.ClientLevel copy = com.renderingportal.client.world.RemoteWorlds.running();
		if (copy != null) {
			// a chunk of the copy: its views wait for it (a section is drawn only when all its neighbours are there), the main view does not
			if ((Object) this == net.minecraft.client.Minecraft.getInstance().levelRenderer) {
				ci.cancel();
				PortalViews121.forwardTo(copy, r -> r.onChunkReadyToRender(pos));
			}
			return;
		}
		PortalViews121.forward((LevelRenderer) (Object) this, r -> r.onChunkReadyToRender(pos));
	}
}
