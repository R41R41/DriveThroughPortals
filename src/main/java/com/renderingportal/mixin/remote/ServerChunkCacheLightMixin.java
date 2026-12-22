package com.renderingportal.mixin.remote;

import com.renderingportal.remote.RemoteChanges;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells the remote view that light changed in a chunk (it re-sends that chunk's light a few ticks later). */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheLightMixin {
	@Shadow
	@Final
	private ServerLevel level;

	@Inject(method = "onLightUpdate", at = @At("HEAD"))
	private void renderingportal$remoteLightChanged(LightLayer layer, SectionPos pos, CallbackInfo ci) {
		RemoteChanges.onLightChanged(this.level.dimension(), pos.x(), pos.z(), this.level.getServer().getTickCount());
	}
}
