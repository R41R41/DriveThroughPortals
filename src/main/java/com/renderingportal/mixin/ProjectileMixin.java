package com.renderingportal.mixin;

import com.renderingportal.portal.PortalCrossings;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * An arrow that flies into a plate hits the wall right behind it in the same tick, before the portal takes it at the end of the tick:
 * it would stick there, and a snowball would be gone. It has not reached that wall, it went through the plate.
 */
@Mixin(Projectile.class)
abstract class ProjectileMixin {
	@Inject(method = "hitTargetOrDeflectSelf", at = @At("HEAD"), cancellable = true)
	private void renderingportal$throughPlate(HitResult hit, CallbackInfoReturnable<ProjectileDeflection> cir) {
		if (hit.getType() == HitResult.Type.BLOCK && PortalCrossings.passedPlate((Entity) (Object) this)) {
			cir.setReturnValue(ProjectileDeflection.NONE);
		}
	}
}
