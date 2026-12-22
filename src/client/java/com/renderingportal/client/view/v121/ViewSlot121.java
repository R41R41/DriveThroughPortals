package com.renderingportal.client.view.v121;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.resource.CrossFrameResourcePool;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.mixin.client.view121.CameraAccess121;
import com.renderingportal.mixin.client.view121.CloudRendererAccess121;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.client.renderer.SubmitNodeStorage;

/**
 * Everything one view of a portal destination needs and must not share with the main view: its own level renderer
 * (own chunk meshes and visibility graph, own sky / cloud / weather renderers), render buffers, submit storage,
 * level render state, camera, fog buffer and render target.
 */
final class ViewSlot121 implements AutoCloseable {
	final ClientLevel level;
	final LevelRenderer renderer;
	final LevelRenderState state = new LevelRenderState();
	final RenderBuffers buffers = new RenderBuffers(2);
	final Camera camera = new Camera();
	final FogRenderer fog = new FogRenderer();
	final SubmitNodeStorage storage = new SubmitNodeStorage();
	final FeatureRenderDispatcher features;
	final CrossFrameResourcePool pool = new CrossFrameResourcePool(3);
	/** The light texture of this view: the destination has its own sky / ambient light, not the player's. */
	final net.minecraft.client.renderer.LightTexture lightTexture;
	/** Camera position and screen size of this view: the terrain shader places every section relative to them. */
	final net.minecraft.client.renderer.GlobalSettingsUniform globals = new net.minecraft.client.renderer.GlobalSettingsUniform();
	TextureTarget target;
	long lastUsedFrame;
	long lastGameTime = Long.MIN_VALUE;
	long lastProbeNanos;
	boolean cloudTextureCopied;

	ViewSlot121(Minecraft mc, ClientLevel level, int width, int height) {
		this.level = level;
		this.target = new TextureTarget("Portal view", width, height, true);
		this.features = new FeatureRenderDispatcher(
				this.storage,
				mc.getBlockRenderer(),
				this.buffers.bufferSource(),
				mc.getAtlasManager(),
				this.buffers.outlineBufferSource(),
				this.buffers.crumblingBufferSource(),
				mc.font);
		this.renderer = new LevelRenderer(mc, mc.getEntityRenderDispatcher(), mc.getBlockEntityRenderDispatcher(), this.buffers, this.state, this.features);
		this.renderer.onResourceManagerReload(mc.getResourceManager());
		CameraAccess121 access = (CameraAccess121) this.camera;
		access.renderingportal$setLevel(level);
		access.renderingportal$setInitialized(true);
		this.lightTexture = new net.minecraft.client.renderer.LightTexture(mc.gameRenderer, mc);
		this.renderer.setLevel(level);
	}

	void ensureSize(int width, int height) {
		if (this.target.width == width && this.target.height == height) {
			return;
		}
		this.target.resize(width, height);
		this.renderer.resize(width, height);
	}

	/** The cloud texture is loaded by the resource reload of the main renderer only: copy it once. */
	void copyCloudTexture(Minecraft mc) {
		if (this.cloudTextureCopied) {
			return;
		}
		CloudRendererAccess121 main = (CloudRendererAccess121) mc.levelRenderer.getCloudRenderer();
		CloudRendererAccess121 own = (CloudRendererAccess121) this.renderer.getCloudRenderer();
		net.minecraft.client.renderer.CloudRenderer.TextureData texture = main.renderingportal$getTexture();
		if (texture != null) {
			own.renderingportal$setTexture(texture);
			own.renderingportal$setNeedsRebuild(true);
			this.cloudTextureCopied = true;
		}
	}

	@Override
	public void close() {
		try {
			this.renderer.setLevel(null);
			this.renderer.close();
			this.fog.close();
			this.globals.close();
			this.lightTexture.close();
			this.pool.close();
			this.target.destroyBuffers();
			this.camera.reset();
		} catch (RuntimeException e) {
			RenderingPortalMod.LOGGER.warn("Closing a portal view slot failed: {}", e.toString());
		}
	}
}
