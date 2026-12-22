package com.renderingportal.api;

import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * The geometry of one portal: a flat rectangle ("plate") in 3D space.
 *
 * <p>The three axes {@link #right()}, {@link #up()} and {@link #normal()} are orthonormal and always satisfy
 * {@code normal = up x right}. {@link #normal()} points to the <em>front</em> side of the portal: the side a
 * viewer standing in front of it sees. Wall portals always have {@code up = (0, 1, 0)}; floor and ceiling
 * portals have a horizontal {@code up}.
 *
 * <p>The plate is {@link #width()} blocks wide (along {@code right}) and {@link #height()} blocks tall (along
 * {@code up}) around {@link #center()}.
 */
public interface PortalPlane {
	/** Unique id of the portal. */
	UUID id();

	/** Dimension the portal is in. */
	ResourceKey<Level> dimension();

	/** Center of the plate in world coordinates. */
	Vec3 center();

	/** Unit vector pointing out of the front face. */
	Vec3 normal();

	/** Unit vector along the plate's height ("up" in the plate). */
	Vec3 up();

	/** Plate width in blocks. */
	double width();

	/** Plate height in blocks. */
	double height();

	/** Unit vector along the plate's width. Equals {@code normal x up}. */
	default Vec3 right() {
		return normal().cross(up());
	}
}
