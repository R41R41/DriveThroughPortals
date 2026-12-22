package com.renderingportal.mixin.client.view121;

import net.minecraft.client.renderer.CloudRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CloudRenderer.class)
public interface CloudRendererAccess121 {
	@Accessor("texture")
	CloudRenderer.TextureData renderingportal$getTexture();

	@Accessor("texture")
	void renderingportal$setTexture(CloudRenderer.TextureData texture);

	@Accessor("needsRebuild")
	void renderingportal$setNeedsRebuild(boolean needsRebuild);
}
