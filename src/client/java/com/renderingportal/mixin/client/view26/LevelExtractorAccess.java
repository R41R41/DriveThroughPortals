package com.renderingportal.mixin.client.view26;

import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelExtractor.class)
public interface LevelExtractorAccess {
	/** Forgets the last camera rotation so the next extraction applies the view frustum again. */
	@Accessor("prevCamRotX")
	void renderingportal$setPrevCamRotX(double value);

	@Accessor("prevCamRotY")
	void renderingportal$setPrevCamRotY(double value);
}
