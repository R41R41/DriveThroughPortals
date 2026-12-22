package com.renderingportal.mixin.client.view121;

import com.renderingportal.client.view.v121.PortalViews121;
import com.renderingportal.client.world.RemoteGuard;
import com.renderingportal.client.world.RemoteWorlds;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A level tells only the main renderer about changes. The copy of another dimension is drawn by the renderers of the portal views:
 * they are told instead, and the main renderer never hears of the copy's coordinates.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelDirtyMixin121 {
	/**
	 * The queued light work of a chunk writes into the level the connection holds at that moment. The renderer of a view polls the copy's
	 * queue while the connection holds the real level: the light went into the wrong world, and the copy's chunk never became ready to draw.
	 */
	@Inject(method = "pollLightUpdates", at = @At("HEAD"), cancellable = true)
	private void renderingportal$pollIntoTheRightLevel(CallbackInfo ci) {
		if (!RemoteGuard.active() && renderingportal$copy()) {
			ci.cancel();
			RemoteWorlds.pollLight((ClientLevel) (Object) this);
		}
	}

	@Inject(method = "sendBlockUpdated", at = @At("HEAD"), cancellable = true)
	private void renderingportal$blockUpdated(BlockPos pos, BlockState old, BlockState current, int flags, CallbackInfo ci) {
		if (renderingportal$copy()) {
			ClientLevel self = (ClientLevel) (Object) this;
			PortalViews121.forwardTo(self, r -> r.blockChanged(self, pos, old, current, flags));
			ci.cancel();
		}
	}

	@Inject(method = "setBlocksDirty", at = @At("HEAD"), cancellable = true)
	private void renderingportal$blocksDirty(BlockPos pos, BlockState old, BlockState current, CallbackInfo ci) {
		if (renderingportal$copy()) {
			PortalViews121.forwardTo((ClientLevel) (Object) this, r -> r.setBlockDirty(pos, old, current));
			ci.cancel();
		}
	}

	@Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"), cancellable = true)
	private void renderingportal$sectionDirty(int x, int y, int z, CallbackInfo ci) {
		if (renderingportal$copy()) {
			PortalViews121.forwardTo((ClientLevel) (Object) this, r -> r.setSectionDirtyWithNeighbors(x, y, z));
			ci.cancel();
		}
	}

	@Inject(method = "setSectionRangeDirty", at = @At("HEAD"), cancellable = true)
	private void renderingportal$rangeDirty(int a, int b, int c, int d, int e, int f, CallbackInfo ci) {
		if (renderingportal$copy()) {
			PortalViews121.forwardTo((ClientLevel) (Object) this, r -> r.setSectionRangeDirty(a, b, c, d, e, f));
			ci.cancel();
		}
	}

	@Inject(method = "onSectionBecomingNonEmpty", at = @At("HEAD"), cancellable = true)
	private void renderingportal$nonEmpty(long section, CallbackInfo ci) {
		if (renderingportal$copy()) {
			PortalViews121.forwardTo((ClientLevel) (Object) this, r -> r.onSectionBecomingNonEmpty(section));
			ci.cancel();
		}
	}

	@org.spongepowered.asm.mixin.Unique
	private boolean renderingportal$copy() {
		return RemoteWorlds.isCopy((ClientLevel) (Object) this);
	}
}
