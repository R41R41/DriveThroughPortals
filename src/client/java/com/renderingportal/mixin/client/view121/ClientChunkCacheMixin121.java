package com.renderingportal.mixin.client.view121;

import com.renderingportal.client.view.v121.PortalViews121;
import com.renderingportal.client.world.RemoteWorlds;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Changed light in the copy of another dimension concerns the portal views, not the main renderer. */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin121 {
	@Shadow
	@Final
	ClientLevel level;

	@Inject(method = "onLightUpdate", at = @At("HEAD"), cancellable = true)
	private void renderingportal$lightUpdate(LightLayer layer, SectionPos pos, CallbackInfo ci) {
		if (RemoteWorlds.isCopy(this.level)) {
			PortalViews121.forwardTo(this.level, r -> r.setSectionDirty(pos.x(), pos.y(), pos.z()));
			ci.cancel();
		}
	}
}
