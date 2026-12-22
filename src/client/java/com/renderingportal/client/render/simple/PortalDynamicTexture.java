package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.AbstractTexture;

/**
 * Portal target の {@link GpuTexture} を vanilla の texture binding system に
 * 露出させるための {@link AbstractTexture} ラッパー。
 *
 * <p>使い方：
 * <ol>
 *   <li>portal id ごとに 1 つ生成し、{@link net.minecraft.client.renderer.texture.TextureManager}
 *       に {@code Identifier} 付きで登録する</li>
 *   <li>毎フレーム、{@link com.renderingportal.client.render.PortalRenderTarget}
 *       が生成した最新の {@link GpuTexture} / {@link GpuTextureView} で
 *       {@link #bind(GpuTexture, GpuTextureView)} を呼んで上書きする</li>
 *   <li>portal 解除時 / mod 終了時に {@link #close()} で TextureManager から外す</li>
 * </ol>
 *
 * <p>{@link AbstractTexture} の {@code glTexture} / {@code glTextureView} / {@code sampler}
 * フィールドは protected なので、本クラスから直接 set できる。
 * {@link net.minecraft.client.renderer.rendertype.RenderTypes#entityTranslucent(net.minecraft.resources.Identifier)}
 * 等で作った RenderLayer はこの texture を {@code Sampler0} に bind して描画する。
 *
 * <p>注意：{@code glTexture} と {@code glTextureView} の所有権は
 * {@link com.renderingportal.client.render.PortalRenderTarget} 側にある。
 * 本クラスの {@link #close()} はそれらを **close しない**（参照を外すだけ）。
 * 二重 close は GpuTexture 内部の native handle 解放で SIGSEGV を起こすため厳禁。
 */
public final class PortalDynamicTexture extends AbstractTexture {

	public PortalDynamicTexture() {
		this.sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);
	}

	/**
	 * Portal target の最新 GPU texture を bind する。毎フレーム呼ぶ前提。
	 *
	 * @param texture portal target が所有する color texture（ownership は移譲しない）
	 * @param view    {@code texture} に対応する texture view（ownership は移譲しない）
	 */
	public void bind(GpuTexture texture, GpuTextureView view) {
		this.texture = texture;
		this.textureView = view;
	}

	public boolean isReady() {
		return this.texture != null && this.textureView != null;
	}

	@Override
	public void close() {
		this.texture = null;
		this.textureView = null;
	}
}
