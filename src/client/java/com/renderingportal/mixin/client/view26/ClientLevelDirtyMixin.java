package com.renderingportal.mixin.client.view26;

import com.renderingportal.client.view.v26.PortalViews26;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A level tells only its own extractor about changed blocks; the extractors of portal views are told too. */
@Mixin(ClientLevel.class)
public abstract class ClientLevelDirtyMixin {
	@Inject(method = "sendBlockUpdated", at = @At("HEAD"))
	private void renderingportal$blockUpdated(BlockPos pos, BlockState old, BlockState current, int flags, CallbackInfo ci) {
		PortalViews26.forwardBlockChanged((ClientLevel) (Object) this, pos, flags);
	}

	@Inject(method = "setBlocksDirty", at = @At("HEAD"))
	private void renderingportal$blocksDirty(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
		PortalViews26.forwardBlockDirty((ClientLevel) (Object) this, pos, oldState, newState);
	}

	@Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"))
	private void renderingportal$sectionDirty(int x, int y, int z, CallbackInfo ci) {
		PortalViews26.forwardSectionDirty((ClientLevel) (Object) this, x, y, z);
	}

	@Inject(method = "setSectionRangeDirty", at = @At("HEAD"))
	private void renderingportal$rangeDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CallbackInfo ci) {
		PortalViews26.forwardRangeDirty((ClientLevel) (Object) this, minX, minY, minZ, maxX, maxY, maxZ);
	}
}
