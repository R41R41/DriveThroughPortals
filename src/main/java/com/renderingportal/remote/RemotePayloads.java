package com.renderingportal.remote;

import com.renderingportal.RenderingPortalMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Packets that keep a view-only copy of another dimension on the client. They carry the vanilla chunk, light
 * and block packets inside a dimension-tagged envelope; the client feeds them to the vanilla handlers with its
 * second level swapped in (see {@code RemoteWorlds}). Only sent to clients that can receive them.
 */
public final class RemotePayloads {
	private RemotePayloads() {
	}

	/** Starts (or refreshes) the copy of {@code dimension}; sent before the first chunk. */
	public record Open(ResourceKey<Level> dimension, Identifier dimensionType, boolean flat, int seaLevel, long biomeSeed,
					   long gameTime, long dayTime, int centerChunkX, int centerChunkZ, byte[] clocks) implements CustomPacketPayload {
		public static final Type<Open> TYPE = new Type<>(RenderingPortalMod.id("remote_open"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Open> CODEC = StreamCodec.of(
				(buf, p) -> {
					buf.writeResourceKey(p.dimension);
					buf.writeIdentifier(p.dimensionType);
					buf.writeBoolean(p.flat);
					buf.writeVarInt(p.seaLevel);
					buf.writeLong(p.biomeSeed);
					buf.writeLong(p.gameTime);
					buf.writeLong(p.dayTime);
					buf.writeInt(p.centerChunkX);
					buf.writeInt(p.centerChunkZ);
					buf.writeByteArray(p.clocks);
				},
				buf -> new Open(buf.readResourceKey(Registries.DIMENSION), buf.readIdentifier(), buf.readBoolean(), buf.readVarInt(), buf.readLong(),
						buf.readLong(), buf.readLong(), buf.readInt(), buf.readInt(), buf.readByteArray()));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** A chunk with its light. */
	public record Chunk(ResourceKey<Level> dimension, ClientboundLevelChunkWithLightPacket packet) implements CustomPacketPayload {
		public static final Type<Chunk> TYPE = new Type<>(RenderingPortalMod.id("remote_chunk"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Chunk> CODEC = StreamCodec.of(
				(buf, p) -> {
					buf.writeResourceKey(p.dimension);
					ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buf, p.packet);
				},
				buf -> new Chunk(buf.readResourceKey(Registries.DIMENSION), ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(buf)));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** The client may drop this chunk. */
	public record Forget(ResourceKey<Level> dimension, int chunkX, int chunkZ) implements CustomPacketPayload {
		public static final Type<Forget> TYPE = new Type<>(RenderingPortalMod.id("remote_forget"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Forget> CODEC = StreamCodec.of(
				(buf, p) -> {
					buf.writeResourceKey(p.dimension);
					buf.writeInt(p.chunkX);
					buf.writeInt(p.chunkZ);
				},
				buf -> new Forget(buf.readResourceKey(Registries.DIMENSION), buf.readInt(), buf.readInt()));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** One block changed in a chunk the client has. */
	public record Block(ResourceKey<Level> dimension, ClientboundBlockUpdatePacket packet) implements CustomPacketPayload {
		public static final Type<Block> TYPE = new Type<>(RenderingPortalMod.id("remote_block"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Block> CODEC = StreamCodec.of(
				(buf, p) -> {
					buf.writeResourceKey(p.dimension);
					ClientboundBlockUpdatePacket.STREAM_CODEC.encode(buf, p.packet);
				},
				buf -> new Block(buf.readResourceKey(Registries.DIMENSION), ClientboundBlockUpdatePacket.STREAM_CODEC.decode(buf)));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** New light for a chunk the client has. */
	public record Light(ResourceKey<Level> dimension, ClientboundLightUpdatePacket packet) implements CustomPacketPayload {
		public static final Type<Light> TYPE = new Type<>(RenderingPortalMod.id("remote_light"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Light> CODEC = StreamCodec.of(
				(buf, p) -> {
					buf.writeResourceKey(p.dimension);
					ClientboundLightUpdatePacket.STREAM_CODEC.encode(buf, p.packet);
				},
				buf -> new Light(buf.readResourceKey(Registries.DIMENSION), ClientboundLightUpdatePacket.STREAM_CODEC.decode(buf)));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Entity and block entity updates of a dimension, as the vanilla packets that would be sent for them. The client
	 * feeds them to the vanilla handlers with the copy swapped in.
	 */
	public record Entities(ResourceKey<Level> dimension, List<Packet<?>> packets) implements CustomPacketPayload {
		public static final Type<Entities> TYPE = new Type<>(RenderingPortalMod.id("remote_entities"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Entities> CODEC = StreamCodec.of(Entities::write, Entities::read);

		@SuppressWarnings({"unchecked", "rawtypes"})
		private static StreamCodec<RegistryFriendlyByteBuf, Packet<?>> codec(int kind) {
			StreamCodec c = switch (kind) {
				case 0 -> ClientboundAddEntityPacket.STREAM_CODEC;
				case 1 -> ClientboundSetEntityDataPacket.STREAM_CODEC;
				case 2 -> ClientboundTeleportEntityPacket.STREAM_CODEC;
				case 3 -> ClientboundSetEquipmentPacket.STREAM_CODEC;
				case 4 -> ClientboundSetPassengersPacket.STREAM_CODEC;
				case 5 -> ClientboundRemoveEntitiesPacket.STREAM_CODEC;
				default -> ClientboundBlockEntityDataPacket.STREAM_CODEC;
			};
			return c;
		}

		private static int kind(Packet<?> p) {
			if (p instanceof ClientboundAddEntityPacket) {
				return 0;
			} else if (p instanceof ClientboundSetEntityDataPacket) {
				return 1;
			} else if (p instanceof ClientboundTeleportEntityPacket) {
				return 2;
			} else if (p instanceof ClientboundSetEquipmentPacket) {
				return 3;
			} else if (p instanceof ClientboundSetPassengersPacket) {
				return 4;
			} else if (p instanceof ClientboundRemoveEntitiesPacket) {
				return 5;
			}
			return 6;
		}

		private static void write(RegistryFriendlyByteBuf buf, Entities p) {
			buf.writeResourceKey(p.dimension);
			buf.writeVarInt(p.packets.size());
			for (Packet<?> packet : p.packets) {
				int k = kind(packet);
				buf.writeByte(k);
				codec(k).encode(buf, packet);
			}
		}

		private static Entities read(RegistryFriendlyByteBuf buf) {
			ResourceKey<Level> dim = buf.readResourceKey(Registries.DIMENSION);
			int n = buf.readVarInt();
			List<Packet<?>> list = new ArrayList<>(n);
			for (int i = 0; i < n; i++) {
				list.add(codec(buf.readByte()).decode(buf));
			}
			return new Entities(dim, list);
		}

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** The client can throw the whole copy of the dimension away. */
	public record Close(ResourceKey<Level> dimension) implements CustomPacketPayload {
		public static final Type<Close> TYPE = new Type<>(RenderingPortalMod.id("remote_close"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Close> CODEC = StreamCodec.of(
				(buf, p) -> buf.writeResourceKey(p.dimension),
				buf -> new Close(buf.readResourceKey(Registries.DIMENSION)));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * The server has taken a vehicle through a portal inside this dimension, and the player rides it without steering it. Sent before
	 * anything else changes: the client moves the vehicle on the spot, and it still knows the entrance.
	 */
	public record Carried(int vehicle, UUID entrance, Vec3 position, float yaw, float pitch, Vec3 velocity) implements CustomPacketPayload {
		public static final Type<Carried> TYPE = new Type<>(RenderingPortalMod.id("carried"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Carried> CODEC = StreamCodec.of(
				(buf, p) -> {
					buf.writeVarInt(p.vehicle);
					buf.writeUUID(p.entrance);
					Vec3.STREAM_CODEC.encode(buf, p.position);
					buf.writeFloat(p.yaw);
					buf.writeFloat(p.pitch);
					Vec3.STREAM_CODEC.encode(buf, p.velocity);
				},
				buf -> new Carried(buf.readVarInt(), buf.readUUID(), Vec3.STREAM_CODEC.decode(buf), buf.readFloat(), buf.readFloat(), Vec3.STREAM_CODEC.decode(buf)));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** Registers all payload types (both sides; call from the common initializer). */
	static void register() {
		//? if >=26.1 {
		/*PayloadTypeRegistry<RegistryFriendlyByteBuf> reg = PayloadTypeRegistry.clientboundPlay();
		*///?} else {
		PayloadTypeRegistry<RegistryFriendlyByteBuf> reg = PayloadTypeRegistry.playS2C();
		//?}
		reg.register(Open.TYPE, Open.CODEC);
		reg.register(Chunk.TYPE, Chunk.CODEC);
		reg.register(Forget.TYPE, Forget.CODEC);
		reg.register(Block.TYPE, Block.CODEC);
		reg.register(Light.TYPE, Light.CODEC);
		reg.register(Close.TYPE, Close.CODEC);
		reg.register(Entities.TYPE, Entities.CODEC);
		reg.register(Carried.TYPE, Carried.CODEC);
	}
}
