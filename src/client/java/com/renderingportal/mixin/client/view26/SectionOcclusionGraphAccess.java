package com.renderingportal.mixin.client.view26;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionOcclusionGraph.class)
public interface SectionOcclusionGraphAccess {
	@Accessor("emptySections")
	LongOpenHashSet renderingportal$emptySections();

	@Accessor("loadedChunks")
	LongOpenHashSet renderingportal$loadedChunks();
}
