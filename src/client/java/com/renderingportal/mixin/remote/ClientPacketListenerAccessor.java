package com.renderingportal.mixin.remote;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The connection's current level. The remote view swaps it for a moment so the vanilla chunk, light and block
 * handlers fill the second level instead of the real one.
 */
@Mixin(ClientPacketListener.class)
public interface ClientPacketListenerAccessor {
	@Accessor("level")
	ClientLevel renderingportal$getLevel();

	@Accessor("level")
	void renderingportal$setLevel(ClientLevel level);
}
