package com.renderingportal.mixin.remote;

import com.renderingportal.remote.RemoteChanges;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tells the remote view that a block changed (it sends the change to players who have this chunk). Hooked in
 * the chunk, not in {@code ServerLevel.sendBlockUpdated}: the vanilla level only calls that for chunks that
 * tick, and the chunks kept for the remote view are only loaded.
 */
@Mixin(LevelChunk.class)
public abstract class LevelChunkBlockMixin {
	@Inject(method = "setBlockState", at = @At("RETURN"))
	private void renderingportal$remoteBlockChanged(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
		if (cir.getReturnValue() == null) {
			return;
		}
		Level level = ((LevelChunk) (Object) this).getLevel();
		if (level instanceof ServerLevel serverLevel) {
			RemoteChanges.onBlockChanged(serverLevel.dimension(), pos);
		}
	}
}
