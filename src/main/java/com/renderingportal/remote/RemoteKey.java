package com.renderingportal.remote;

import com.renderingportal.RenderingPortalMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * The names of the copies in {@link RemotePayloads}. A copy of another dimension goes by the name of that dimension. A copy of a part of
 * the player's own dimension that is too far away to be loaded gets a name of its own: there may be more than one of them.
 */
public final class RemoteKey {
	private static final String FAR = "far/";

	private RemoteKey() {
	}

	/** The name of the {@code n}th copy of a far part of {@code dimension}. */
	public static ResourceKey<Level> far(int n, ResourceKey<Level> dimension) {
		Identifier d = dimension.identifier();
		return ResourceKey.create(Registries.DIMENSION, RenderingPortalMod.id(FAR + n + "/" + d.getNamespace() + "/" + d.getPath()));
	}

	public static boolean isFar(ResourceKey<Level> name) {
		return name.identifier().getNamespace().equals(RenderingPortalMod.MOD_ID) && name.identifier().getPath().startsWith(FAR);
	}

	/** The dimension a copy shows. */
	public static ResourceKey<Level> dimension(ResourceKey<Level> name) {
		if (!isFar(name)) {
			return name;
		}
		String[] parts = name.identifier().getPath().split("/", 4);
		return parts.length < 4 ? name : ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(parts[2], parts[3]));
	}
}
