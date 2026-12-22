package com.renderingportal.mixin.client;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.renderingportal.client.render.WorldRendererArgsCache;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link LevelRenderer#renderLevel} の全引数を毎フレーム保存する。
 *
 * <p>{@link WorldRendererArgsCache} に保存された値を、portal の再帰描画時に
 * 流用する。{@link com.renderingportal.client.render.PortalRenderer} は
 * このキャッシュ + 仮想カメラを組み合わせて WorldRenderer.render を再帰呼び出し。
 *
 * <p>引数の中で {@code ObjectAllocator}, {@code mvpMatrix}, {@code fogParam},
 * {@code fogColor}, {@code shouldRenderSky} は WorldRenderContext (Fabric API)
 * から取れないため、この Mixin が必要。
 */
@Mixin(LevelRenderer.class)
public abstract class WorldRendererArgsMixin {
	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void renderingportalmod$captureRenderArgs(
			GraphicsResourceAllocator allocator,
			DeltaTracker tickCounter,
			boolean renderBlockOutline,
			Camera camera,
			Matrix4f modelView,
			Matrix4f projection,
			Matrix4f mvpMatrix,
			GpuBufferSlice fogParam,
			Vector4f fogColor,
			boolean shouldRenderSky,
			CallbackInfo ci) {
		WorldRendererArgsCache.capture(
				allocator,
				tickCounter,
				renderBlockOutline,
				camera,
				modelView,
				projection,
				mvpMatrix,
				fogParam,
				fogColor,
				shouldRenderSky);
	}
}
