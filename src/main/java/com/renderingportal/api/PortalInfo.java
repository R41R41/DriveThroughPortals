package com.renderingportal.api;

import java.util.Optional;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * An immutable snapshot of one portal.
 *
 * @param id        unique id of the portal
 * @param dimension dimension the portal is in
 * @param center    center of the plate
 * @param normal    unit vector out of the front face
 * @param up        unit vector along the plate height
 * @param width     plate width in blocks
 * @param height    plate height in blocks
 * @param link      the exit this portal leads to, empty when unlinked
 */
public record PortalInfo(
		UUID id,
		ResourceKey<Level> dimension,
		Vec3 center,
		Vec3 normal,
		Vec3 up,
		double width,
		double height,
		Optional<PortalLink> link
) implements PortalPlane {
}
