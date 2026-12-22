package com.renderingportal.mixin.client;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A new player starts with an item it "just took": the hand would be lowered and raised again after every portal. */
@Mixin(Player.class)
public interface PlayerHandAccess {
	@Accessor("lastItemInMainHand")
	ItemStack renderingportal$getLastItemInMainHand();

	@Accessor("lastItemInMainHand")
	void renderingportal$setLastItemInMainHand(ItemStack stack);
}
