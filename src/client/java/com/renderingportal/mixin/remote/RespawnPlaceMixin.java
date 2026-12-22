package com.renderingportal.mixin.remote;

import com.renderingportal.client.view.PortalViewContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The new player after a portal into another dimension starts where it comes out, not at 0, 0, 0 (see {@link PortalViewContext#placeNewPlayer}). */
@Mixin(ClientPacketListener.class)
public abstract class RespawnPlaceMixin {
	@Inject(method = "handleRespawn", at = @At("TAIL"))
	private void renderingportal$placeNewPlayer(ClientboundRespawnPacket packet, CallbackInfo ci) {
		PortalViewContext.placeNewPlayer(Minecraft.getInstance().player);
	}

	@Inject(method = "handleMovePlayer", at = @At("HEAD"))
	private void renderingportal$beforeServerPlace(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		PortalViewContext.beforeServerPlace();
	}

	@Inject(method = "handleMovePlayer", at = @At("TAIL"))
	private void renderingportal$afterServerPlace(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		PortalViewContext.afterServerPlace();
	}
}
