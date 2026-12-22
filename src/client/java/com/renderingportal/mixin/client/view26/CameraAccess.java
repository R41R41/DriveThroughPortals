package com.renderingportal.mixin.client.view26;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets the portal views drive a private {@link Camera} that looks into another place. */
@Mixin(Camera.class)
public interface CameraAccess {
	@Accessor("initialized")
	void renderingportal$setInitialized(boolean initialized);

	@Accessor("detached")
	void renderingportal$setDetached(boolean detached);

	@Accessor("fogType")
	void renderingportal$setFogType(FogType fogType);

	@Accessor("cullFrustum")
	void renderingportal$setCullFrustum(Frustum frustum);

	@Accessor("fov")
	void renderingportal$setFov(float fov);

	@Accessor("depthFar")
	void renderingportal$setDepthFar(float depthFar);

	@Accessor("projection")
	Projection renderingportal$projection();

	@Invoker("setPosition")
	void renderingportal$setPosition(Vec3 position);

	@Invoker("setRotation")
	void renderingportal$setRotation(float yRot, float xRot);
}
