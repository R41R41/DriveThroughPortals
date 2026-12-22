package com.renderingportal.mixin.client;

import com.renderingportal.client.view.PortalViewContext;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

/** Right after a portal the new level has no light yet: the player's hand would be black until its chunks are there. */
@Mixin(EntityRenderer.class)
public abstract class ArrivalLightMixin {
	@WrapMethod(method = "getPackedLightCoords")
	private int renderingportal$arrivalLight(Entity entity, float partialTick, Operation<Integer> original) {
		Level lit = PortalViewContext.arrivalLight(entity);
		if (lit == null) {
			return original.call(entity, partialTick);
		}
		Level own = entity.level();
		((EntityLevelInvoker) entity).renderingportal$setLevel(lit);
		try {
			return original.call(entity, partialTick);
		} finally {
			((EntityLevelInvoker) entity).renderingportal$setLevel(own);
		}
	}
}
