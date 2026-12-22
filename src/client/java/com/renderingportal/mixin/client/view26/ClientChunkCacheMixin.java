package com.renderingportal.mixin.client.view26;

import com.renderingportal.client.view.v26.LoadedChunks26;
import com.renderingportal.client.view.v26.PortalViews26;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin implements LoadedChunks26 {
	@Unique
	private AtomicReferenceArray<LevelChunk> renderingportal$chunks;

	@Shadow
	@Final
	ClientLevel level;

	@Inject(method = "onLightUpdate", at = @At("HEAD"))
	private void renderingportal$lightUpdate(LightLayer layer, SectionPos pos, CallbackInfo ci) {
		PortalViews26.forwardSectionDirtySingle(this.level, pos.x(), pos.y(), pos.z());
	}

	/**
	 * The chunk change sets are consumed (flipped) by whoever extracts. A portal view must read them without flipping:
	 * the main view and the other panes that show the same level need every change too.
	 */
	@Inject(method = "flipUpdateTrackingSets", at = @At("HEAD"), cancellable = true)
	private void renderingportal$keepSetsForTheMainView(CallbackInfo ci) {
		if (PortalViews26.extractingViewOf(this.level)) {
			ci.cancel();
		}
	}

	@Override
	public void renderingportal$setChunks(AtomicReferenceArray<LevelChunk> chunks) {
		this.renderingportal$chunks = chunks;
	}

	@Override
	public AtomicReferenceArray<LevelChunk> renderingportal$chunks() {
		return this.renderingportal$chunks;
	}
}
