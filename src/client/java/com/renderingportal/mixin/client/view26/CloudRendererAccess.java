package com.renderingportal.mixin.client.view26;

import net.minecraft.client.renderer.CloudRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The cloud texture is loaded by the resource reload of the main renderer only; views copy it. */
@Mixin(CloudRenderer.class)
public interface CloudRendererAccess {
	@Accessor("texture")
	CloudRenderer.TextureData renderingportal$getTexture();

	@Accessor("texture")
	void renderingportal$setTexture(CloudRenderer.TextureData texture);

	@Accessor("needsRebuild")
	void renderingportal$setNeedsRebuild(boolean needsRebuild);
}
