package com.renderingportal.mixin.client.view26;

import net.minecraft.client.player.FirstPersonHandsAndItems;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Since 26.x each player object has its own raised/lowered hands; a new player starts with them down. */
@Mixin(FirstPersonHandsAndItems.class)
public interface FirstPersonHandsAccess {
	@Accessor("mainHandItem")
	ItemStack renderingportal$getMainHandItem();

	@Accessor("mainHandItem")
	void renderingportal$setMainHandItem(ItemStack value);

	@Accessor("offHandItem")
	ItemStack renderingportal$getOffHandItem();

	@Accessor("offHandItem")
	void renderingportal$setOffHandItem(ItemStack value);

	@Accessor("mainHandHeight")
	float renderingportal$getMainHandHeight();

	@Accessor("mainHandHeight")
	void renderingportal$setMainHandHeight(float value);

	@Accessor("oMainHandHeight")
	float renderingportal$getOMainHandHeight();

	@Accessor("oMainHandHeight")
	void renderingportal$setOMainHandHeight(float value);

	@Accessor("offHandHeight")
	float renderingportal$getOffHandHeight();

	@Accessor("offHandHeight")
	void renderingportal$setOffHandHeight(float value);

	@Accessor("oOffHandHeight")
	float renderingportal$getOOffHandHeight();

	@Accessor("oOffHandHeight")
	void renderingportal$setOOffHandHeight(float value);
}
