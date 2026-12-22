package com.renderingportal.client.render;

import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.renderingportal.RenderingPortalMod;

/**
 * Portal 1 段ぶんの off-screen render target。
 *
 * <p>1.21.11 では Mojang が {@code com.mojang.blaze3d} 抽象から stencil バッファ
 * を完全に削除しているため、stencil 不要な「色 + 深度」のみで構築する。再帰描画
 * は逆順 render-to-texture（Daniel Ilett 方式）で表現するため stencil は不要。
 *
 * <p>{@link RenderSystem#outputColorTextureOverride} に色テクスチャの
 * {@link GpuTextureView} を差し込むことで Vanilla {@code WorldRenderer} の出力先
 * を hijack する。
 *
 * <p>v0.9.11-pre4 (K-δ-step1 (b) bugfix): {@code USAGE_COPY_DST} を追加。
 * vanilla の WindowFramebuffer も usage = 15 (= COPY_DST | COPY_SRC |
 * TEXTURE_BINDING | RENDER_ATTACHMENT) なので、 同等の用途に使えるよう
 * 揃えた。 これで {@code copyTextureToTexture} で本クラスを dst として
 * 受け取れる (= main fb backup として機能する)。
 */
public final class PortalRenderTarget implements AutoCloseable {
	private static final int USAGE = GpuTexture.USAGE_RENDER_ATTACHMENT
			| GpuTexture.USAGE_TEXTURE_BINDING
			| GpuTexture.USAGE_COPY_SRC
			| GpuTexture.USAGE_COPY_DST;

	private final String label;
	private GpuTexture colorTexture;
	private GpuTexture depthTexture;
	private GpuTextureView colorView;
	private GpuTextureView depthView;
	private int width;
	private int height;

	public PortalRenderTarget(String label) {
		this.label = label;
	}

	public boolean ensureSize(int w, int h) {
		if (w <= 0 || h <= 0) {
			return false;
		}
		if (colorTexture != null && this.width == w && this.height == h) {
			return true;
		}
		close();
		try {
			GpuDevice device = RenderSystem.tryGetDevice();
			if (device == null) {
				return false;
			}
			colorTexture = device.createTexture(label + "/color", USAGE,
					TextureFormat.RGBA8, w, h, 1, 1);
			depthTexture = device.createTexture(label + "/depth", USAGE,
					TextureFormat.DEPTH32, w, h, 1, 1);
			colorView = device.createTextureView(colorTexture);
			depthView = device.createTextureView(depthTexture);
			this.width = w;
			this.height = h;
			return true;
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("PortalRenderTarget '{}' creation failed", label, t);
			close();
			return false;
		}
	}

	public boolean isReady() {
		return colorView != null && depthView != null;
	}

	public GpuTextureView colorView() {
		return colorView;
	}

	public GpuTextureView depthView() {
		return depthView;
	}

	public GpuTexture colorTexture() {
		return colorTexture;
	}

	public GpuTexture depthTexture() {
		return depthTexture;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	@Override
	public void close() {
		if (colorView != null) {
			try { colorView.close(); } catch (Throwable ignored) {}
			colorView = null;
		}
		if (depthView != null) {
			try { depthView.close(); } catch (Throwable ignored) {}
			depthView = null;
		}
		if (colorTexture != null) {
			try { colorTexture.close(); } catch (Throwable ignored) {}
			colorTexture = null;
		}
		if (depthTexture != null) {
			try { depthTexture.close(); } catch (Throwable ignored) {}
			depthTexture = null;
		}
		width = 0;
		height = 0;
	}
}
