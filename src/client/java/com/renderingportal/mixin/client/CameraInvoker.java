package com.renderingportal.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Mojang の {@link Camera} は {@code setPos / setRotation} を {@code protected}
 * で隠していて、{@code pos} フィールドの getter も公開されていない。
 * Portal の仮想カメラ計算結果を実際の Camera に反映するために
 * Invoker / Accessor で外から触れるようにする。
 */
@Mixin(Camera.class)
public interface CameraInvoker {
	@Invoker("setPosition")
	void renderingportalmod$setPos(double x, double y, double z);

	@Invoker("setRotation")
	void renderingportalmod$setRotation(float yaw, float pitch);

	@Accessor("position")
	Vec3 renderingportalmod$getPos();
}
