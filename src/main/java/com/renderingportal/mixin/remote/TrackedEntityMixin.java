package com.renderingportal.mixin.remote;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.renderingportal.portal.PortalServerWarp;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Right after a portal to a far part of the same dimension the chunk the player is in now has not been sent yet. The game would take the
 * vehicle away from its rider until it has been, and make it again at the last place the client was told: in front of the portal.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class TrackedEntityMixin {
	@Shadow
	@Final
	Entity entity;

	@ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ChunkMap;isChunkTracked(Lnet/minecraft/server/level/ServerPlayer;II)Z"))
	private boolean renderingportal$keepTheVehicle(boolean tracked, ServerPlayer player) {
		return tracked || PortalServerWarp.stillRides(player, this.entity);
	}
}
