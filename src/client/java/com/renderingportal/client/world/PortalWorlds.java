package com.renderingportal.client.world;

import com.renderingportal.api.PortalPlane;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Seam between the portal renderer and the code that keeps other dimensions on the client.
 * The renderer asks for the level behind a portal; the remote-world layer registers a provider
 * that returns a client-side level for dimensions other than the one the player is in.
 */
public final class PortalWorlds {
    /** Returns a client level for the given dimension, or null if none is loaded yet. */
    public interface Provider {
        ClientLevel get(ResourceKey<Level> dimension);
    }

    private static volatile java.util.function.Supplier<ClientLevel> bridgeProvider = () -> null;

    /**
     * The copy of the dimension the player has just arrived in, kept for a moment after the real level was replaced, so
     * the portal renderer can show it until the real chunks are there. Null when there is none.
     */
    public static ClientLevel bridge() {
        return bridgeProvider.get();
    }

    public static void setBridgeProvider(java.util.function.Supplier<ClientLevel> p) {
        bridgeProvider = p == null ? () -> null : p;
    }

    private static volatile Provider provider = dimension -> null;

    private PortalWorlds() {}

    private static volatile java.util.function.Function<PortalPlane, ClientLevel> farProvider = exit -> null;

    /** The level to draw behind a portal with this exit; null means "not available, draw a fallback". */
    public static ClientLevel get(PortalPlane exit) {
        ClientLevel current = Minecraft.getInstance().level;
        if (current != null && current.dimension().equals(exit.dimension())) {
            ClientLevel far = farProvider.apply(exit);
            return far != null ? far : current;
        }
        return provider.get(exit.dimension());
    }

    /** For exits in the player's own dimension: a level that shows them when they are too far away to be loaded, else null. */
    public static void setFarProvider(java.util.function.Function<PortalPlane, ClientLevel> p) {
        farProvider = p == null ? exit -> null : p;
    }

    public static void setProvider(Provider p) {
        provider = p == null ? (dimension -> null) : p;
    }
}
