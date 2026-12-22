package com.renderingportal.mixin.client.view121;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets the portal views drive a private {@link Camera} that looks into another place. */
@Mixin(Camera.class)
public interface CameraAccess121 {
	@Accessor("initialized")
	void renderingportal$setInitialized(boolean initialized);

	@Accessor("level")
	void renderingportal$setLevel(Level level);

	@Accessor("detached")
	void renderingportal$setDetached(boolean detached);

	@Accessor("entity")
	void renderingportal$setEntity(Entity entity);

	@Invoker("setPosition")
	void renderingportal$setPosition(Vec3 position);

	@Invoker("setRotation")
	void renderingportal$setRotation(float yRot, float xRot);
}
