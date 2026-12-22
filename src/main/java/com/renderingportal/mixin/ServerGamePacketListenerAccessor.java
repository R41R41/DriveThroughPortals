package com.renderingportal.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Lets the portal code tell the server's "vehicle moved too fast" check where a vehicle now is after it
 * went through a portal. Without this, the next move packet from the (already moved) client would look like
 * a huge jump.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public interface ServerGamePacketListenerAccessor {
	@Accessor("vehicleFirstGoodX")
	void renderingportal$setVehicleFirstGoodX(double value);

	@Accessor("vehicleFirstGoodY")
	void renderingportal$setVehicleFirstGoodY(double value);

	@Accessor("vehicleFirstGoodZ")
	void renderingportal$setVehicleFirstGoodZ(double value);

	@Accessor("vehicleLastGoodX")
	void renderingportal$setVehicleLastGoodX(double value);

	@Accessor("vehicleLastGoodY")
	void renderingportal$setVehicleLastGoodY(double value);

	@Accessor("vehicleLastGoodZ")
	void renderingportal$setVehicleLastGoodZ(double value);
}
