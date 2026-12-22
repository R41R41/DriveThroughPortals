package com.renderingportal.mixin.client;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** See {@link PlayerHandAccess}. */
@Mixin(LivingEntity.class)
public interface LivingHandAccess {
	@Accessor("attackStrengthTicker")
	int renderingportal$getAttackStrengthTicker();

	@Accessor("attackStrengthTicker")
	void renderingportal$setAttackStrengthTicker(int ticks);

	@Accessor("itemSwapTicker")
	int renderingportal$getItemSwapTicker();

	@Accessor("itemSwapTicker")
	void renderingportal$setItemSwapTicker(int ticks);
}
