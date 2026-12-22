package com.renderingportal.mixin.client;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The level of an entity is read for its light; a held copy of the old vehicle must borrow the level the view shows. */
@Mixin(Entity.class)
public interface EntityLevelInvoker {
	@Invoker("setLevel")
	void renderingportal$setLevel(Level level);

	/** A rider without a vehicle is drawn standing; the held one still sits in the old vehicle. */
	@org.spongepowered.asm.mixin.gen.Accessor("vehicle")
	void renderingportal$setVehicle(Entity vehicle);
}
