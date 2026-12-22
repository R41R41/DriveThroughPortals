package com.renderingportal.portal;

import com.renderingportal.RenderingPortalMod;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Sent from a client to the server after the client decided that the entity it controls went through a
 * portal. The server checks it and makes the same move.
 *
 * @param portalId  the entrance portal
 * @param from      bounding box center before the move (end of the previous tick)
 * @param to        bounding box center after the move (before the portal was applied)
 * @param velocity  velocity of the root entity before the portal
 * @param result    the position the client moved the entity to (zero for a move to another dimension)
 * @param resultVelocity the velocity the client set after the portal
 * @param local     true when the client already moved the entity itself
 */
public record WarpRequestPayload(UUID portalId, Vec3 from, Vec3 to, Vec3 velocity, Vec3 result, Vec3 resultVelocity, boolean local)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<WarpRequestPayload> TYPE =
			new CustomPacketPayload.Type<>(RenderingPortalMod.id("warp_request"));

	public static final StreamCodec<RegistryFriendlyByteBuf, WarpRequestPayload> CODEC = StreamCodec.of(
			(buf, p) -> {
				buf.writeUUID(p.portalId);
				writeVec(buf, p.from);
				writeVec(buf, p.to);
				writeVec(buf, p.velocity);
				writeVec(buf, p.result);
				writeVec(buf, p.resultVelocity);
				buf.writeBoolean(p.local);
			},
			buf -> new WarpRequestPayload(buf.readUUID(), readVec(buf), readVec(buf), readVec(buf), readVec(buf), readVec(buf), buf.readBoolean()));

	private static void writeVec(RegistryFriendlyByteBuf buf, Vec3 v) {
		buf.writeDouble(v.x);
		buf.writeDouble(v.y);
		buf.writeDouble(v.z);
	}

	private static Vec3 readVec(RegistryFriendlyByteBuf buf) {
		return new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
	}

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
