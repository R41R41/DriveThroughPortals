package com.renderingportal.mixin.client.view26;

import com.renderingportal.client.view.v26.LoadedChunks26;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hands the chunk array of the (private) storage to its chunk cache, see {@link LoadedChunks26}. */
@Mixin(targets = "net.minecraft.client.multiplayer.ClientChunkCache$Storage")
public abstract class ChunkStorageMixin26 {
	@Shadow
	@Final
	private AtomicReferenceArray<LevelChunk> chunks;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void renderingportal$shareChunks(ClientChunkCache cache, int chunkRadius, CallbackInfo ci) {
		((LoadedChunks26) cache).renderingportal$setChunks(this.chunks);
	}
}
