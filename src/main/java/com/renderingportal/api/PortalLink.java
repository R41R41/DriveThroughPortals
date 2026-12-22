package com.renderingportal.api;

import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * The exit side of a link: the plate an entity comes out of after going through the entrance portal.
 * It can be in another dimension.
 */
public record PortalLink(
		UUID id,
		ResourceKey<Level> dimension,
		Vec3 center,
		Vec3 normal,
		Vec3 up,
		double width,
		double height
) implements PortalPlane {
}
