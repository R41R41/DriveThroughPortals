package com.renderingportal.client.view.v26;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.mixin.client.view26.CameraAccess;
import com.renderingportal.mixin.client.view26.CloudRendererAccess;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.fog.FogRenderer;
import com.renderingportal.mixin.client.view26.SectionOcclusionGraphAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Everything one view of a portal destination needs and must not share with the main view: its own level
 * extractor and level renderer (own chunk meshes, own visibility graph, own sky / cloud / weather renderers), its own
 * camera (own environment probe), own fog buffer and own render target.
 *
 * <p>The main view and every other view stay untouched by a view's render; that is the reason for one slot per view.
 */
final class ViewSlot26 implements AutoCloseable {
	final ClientLevel level;
	final LevelExtractor extractor;
	final LevelRenderer renderer;
	final Camera camera = new Camera();
	final FogRenderer fog = new FogRenderer();
	/** The light texture of this view: the destination has its own sky / ambient light, not the player's. */
	final net.minecraft.client.renderer.Lightmap lightmap = new net.minecraft.client.renderer.Lightmap();
	final net.minecraft.client.renderer.state.LightmapRenderState lightState = new net.minecraft.client.renderer.state.LightmapRenderState();
	TextureTarget target;
	long lastUsedFrame;
	/** The last frame whose chunk changes this view has read; -1 = it knows no chunk yet. */
	long lastChunkFrame = -1;
	long lastProbeNanos;
	boolean cloudTextureCopied;
	boolean ready;
	int framesRendered;

	ViewSlot26(Minecraft mc, ClientLevel level, int width, int height) {
		this.level = level;
		this.target = new TextureTarget("Portal view", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
		this.renderer = new LevelRenderer(
				mc.getEntityRenderDispatcher(),
				mc.getBlockEntityRenderDispatcher(),
				mc.getModelManager(),
				mc.getTextureManager(),
				mc.getAtlasManager(),
				mc.getShaderManager(),
				mc.gameRenderer,
				width,
				height);
		this.extractor = new LevelExtractor(mc, mc.gameRenderer.gameRenderState().levelRenderState, this.renderer);
		CameraAccess access = (CameraAccess) this.camera;
		this.camera.setLevel(level);
		access.renderingportal$setInitialized(true);
		// The shared level render state is reset by every extraction, so it is safe to point this extractor at the level now.
		this.extractor.setLevel(level);
	}

	/**
	 * Tells the section graph which chunks are loaded. The game only reports changes, so a view that was just created or
	 * was not drawn for some frames would never learn about the chunks that arrived before (it would show nothing but sky).
	 * Call it after the extraction, which clears the graph of a new view.
	 */
	void syncChunks(long frame) {
		if (this.lastChunkFrame < 0 || this.lastChunkFrame != frame - 1) {
			var graph = this.renderer.sectionOcclusionGraph();
			SectionOcclusionGraphAccess access = (SectionOcclusionGraphAccess) graph;
			access.renderingportal$loadedChunks().clear();
			access.renderingportal$emptySections().clear();
			var chunks = ((LoadedChunks26) this.level.getChunkSource()).renderingportal$chunks();
			for (int i = 0; i < chunks.length(); i++) {
				LevelChunk chunk = chunks.get(i);
				if (chunk == null) {
					continue;
				}
				ChunkPos pos = chunk.getPos();
				access.renderingportal$loadedChunks().add(pos.pack());
				LevelChunkSection[] sections = chunk.getSections();
				for (int s = 0; s < sections.length; s++) {
					if (sections[s].hasOnlyAir()) {
						access.renderingportal$emptySections().add(SectionPos.asLong(pos.x(), chunk.getSectionYFromSectionIndex(s), pos.z()));
					}
				}
			}
			graph.invalidate();
		}
		this.lastChunkFrame = frame;
	}

	/** Resizes the target (and the renderer's own targets) when the window or the scale changed. */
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
		CloudRenderer main = mc.levelRenderer.cloudRenderer();
		CloudRenderer own = this.renderer.cloudRenderer();
		CloudRenderer.TextureData texture = ((CloudRendererAccess) main).renderingportal$getTexture();
		if (texture != null) {
			((CloudRendererAccess) own).renderingportal$setTexture(texture);
			((CloudRendererAccess) own).renderingportal$setNeedsRebuild(true);
			this.cloudTextureCopied = true;
		}
	}

	@Override
	public void close() {
		try {
			this.extractor.setLevel(null);
			this.renderer.close();
			this.fog.close();
			this.lightmap.close();
			this.target.destroyBuffers();
			this.camera.reset();
		} catch (RuntimeException e) {
			RenderingPortalMod.LOGGER.warn("Closing a portal view slot failed: {}", e.toString());
		}
	}
}
