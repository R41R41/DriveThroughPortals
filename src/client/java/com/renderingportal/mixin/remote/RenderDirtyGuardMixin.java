package com.renderingportal.mixin.remote;

import com.renderingportal.client.world.RemoteGuard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The second level shares the main level's renderer object. While the remote view is filling the second level
 * (see {@link RemoteGuard}), calls that mark sections of the main world dirty are skipped, so remote chunk
 * coordinates never touch the main world's render data.
 */
//? if >=26.1 {
/*@Mixin(net.minecraft.client.renderer.extract.LevelExtractor.class)
public abstract class RenderDirtyGuardMixin {
	@Inject(method = {"blockChanged", "setBlocksDirty", "setBlockDirty(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V",
			"setSectionDirtyWithNeighbors", "setSectionRangeDirty", "setSectionDirty(III)V"},
			at = @At("HEAD"), cancellable = true)
*///?} else {
@Mixin(net.minecraft.client.renderer.LevelRenderer.class)
public abstract class RenderDirtyGuardMixin {
	@Inject(method = {"blockChanged", "setBlocksDirty", "setBlockDirty(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V",
			"setSectionDirtyWithNeighbors", "setSectionRangeDirty", "setSectionDirty(III)V", "onSectionBecomingNonEmpty"},
			at = @At("HEAD"), cancellable = true)
//?}
	private void renderingportal$skipForRemote(CallbackInfo ci) {
		if (RemoteGuard.active()) {
			ci.cancel();
		}
	}
}
