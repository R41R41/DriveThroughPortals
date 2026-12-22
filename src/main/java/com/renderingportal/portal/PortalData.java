package com.renderingportal.portal;

import com.renderingportal.api.PortalInfo;
import com.renderingportal.api.PortalLink;
import com.renderingportal.api.PortalPlane;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Snapshot of one portal, as the renderer and the crossing code see it.
 *
 * <p>Shape of the data (for the renderer): {@code center}, {@code normal}, {@code up}, {@code right},
 * {@code width} and {@code height} fully describe the plate for every orientation. {@code facing} is the
 * normal as a block direction and can be {@code UP} or {@code DOWN} (floor / ceiling). Do not assume
 * {@code up} is {@code (0,1,0)}.
 *
 * @param link the exit this portal leads to; may be in another dimension (then the destination world is not
 *             loaded on the client)
 */
public record PortalData(
		UUID portalId,
		Optional<UUID> linkedPortalId,
		BlockPos originBlockPos,
		Vec3 center,
		Vec3 normal,
		Vec3 up,
		Vec3 right,
		double width,
		double height,
		Direction facing,
		ResourceKey<Level> dimension,
		Optional<PortalLink> link
) implements PortalPlane {
	@Override
	public UUID id() {
		return portalId;
	}

	/** Converts to the public API type. */
	public PortalInfo toInfo() {
		return new PortalInfo(portalId, dimension, center, normal, up, width, height, link);
	}
}
