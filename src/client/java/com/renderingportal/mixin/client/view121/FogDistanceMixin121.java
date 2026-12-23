package com.renderingportal.mixin.client.view121;

import com.renderingportal.client.view.PortalViewSettings;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Behind a portal the terrain ends earlier than in the main view, but the sky has the same colours. */
@Mixin(FogRenderer.class)
public abstract class FogDistanceMixin121 {
	private static final String UPDATE = "Lnet/minecraft/client/renderer/fog/FogRenderer;updateBuffer(Ljava/nio/ByteBuffer;ILorg/joml/Vector4f;FFFFFF)V";

	@ModifyArg(method = "setupFog", at = @At(value = "INVOKE", target = UPDATE), index = 5)
	private float renderingportal$terrainFogStart(float start) {
		int chunks = PortalViewSettings.terrainFog();
		return chunks > 0 ? PortalViewSettings.terrainFogStart(chunks) : start;
	}

	@ModifyArg(method = "setupFog", at = @At(value = "INVOKE", target = UPDATE), index = 6)
	private float renderingportal$terrainFogEnd(float end) {
		int chunks = PortalViewSettings.terrainFog();
		return chunks > 0 ? chunks * 16.0f : end;
	}
}
