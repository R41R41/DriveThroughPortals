package com.renderingportal.client.view.v26;

import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.world.level.chunk.LevelChunk;

/** Every chunk a client chunk cache holds right now; the game itself only reports the changes since the last frame. */
public interface LoadedChunks26 {
	void renderingportal$setChunks(AtomicReferenceArray<LevelChunk> chunks);

	AtomicReferenceArray<LevelChunk> renderingportal$chunks();
}
