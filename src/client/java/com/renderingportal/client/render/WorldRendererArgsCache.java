package com.renderingportal.client.render;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * {@link com.renderingportal.mixin.client.WorldRendererArgsMixin} が保存した
 * Vanilla {@code WorldRenderer.render} 引数を共有するコンテナ。
 *
 * <p>portal の再帰描画 ({@link PortalRenderer}) は このキャッシュから取り出した
 * オリジナル引数の {@code Camera} だけを仮想カメラに差し替えて再呼び出しする。
 *
 * <p>main render thread からのみアクセスされる前提のため lock-free。
 */
public final class WorldRendererArgsCache {
	private static GraphicsResourceAllocator allocator;
	private static DeltaTracker tickCounter;
	private static boolean renderBlockOutline;
	private static Camera camera;
	private static Matrix4f modelView;
	private static Matrix4f projection;
	private static Matrix4f mvpMatrix;
	private static GpuBufferSlice fogParam;
	private static Vector4f fogColor;
	private static boolean shouldRenderSky;
	private static int frameCounter;

	private WorldRendererArgsCache() {
	}

	public static void capture(
			GraphicsResourceAllocator allocator,
			DeltaTracker tickCounter,
			boolean renderBlockOutline,
			Camera camera,
			Matrix4f modelView,
			Matrix4f projection,
			Matrix4f mvpMatrix,
			GpuBufferSlice fogParam,
			Vector4f fogColor,
			boolean shouldRenderSky) {
		WorldRendererArgsCache.allocator = allocator;
		WorldRendererArgsCache.tickCounter = tickCounter;
		WorldRendererArgsCache.renderBlockOutline = renderBlockOutline;
		WorldRendererArgsCache.camera = camera;
		WorldRendererArgsCache.modelView = modelView;
		WorldRendererArgsCache.projection = projection;
		WorldRendererArgsCache.mvpMatrix = mvpMatrix;
		WorldRendererArgsCache.fogParam = fogParam;
		WorldRendererArgsCache.fogColor = fogColor;
		WorldRendererArgsCache.shouldRenderSky = shouldRenderSky;
		frameCounter++;
	}

	public static boolean isReady() {
		return camera != null && modelView != null && projection != null;
	}

	public static int frameCounter() {
		return frameCounter;
	}

	public static GraphicsResourceAllocator allocator() { return allocator; }
	public static DeltaTracker tickCounter() { return tickCounter; }
	public static boolean renderBlockOutline() { return renderBlockOutline; }
	public static Camera camera() { return camera; }
	public static Matrix4f modelView() { return modelView; }
	public static Matrix4f projection() { return projection; }
	public static Matrix4f mvpMatrix() { return mvpMatrix; }
	public static GpuBufferSlice fogParam() { return fogParam; }
	public static Vector4f fogColor() { return fogColor; }
	public static boolean shouldRenderSky() { return shouldRenderSky; }
}
