package com.renderingportal.remote;

import com.mojang.datafixers.util.Pair;
import com.renderingportal.RenderingPortalMod;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Entities (boats, mobs, other players, item frames, dropped items ...) and block entity data (sign text ...)
 * inside the area the player gets a remote copy of. The server sends the vanilla add, data, move, equipment,
 * passenger and remove packets inside {@link RemotePayloads.Entities}; the client lets the vanilla handlers put
 * them into the copy. Limits keep the load small: at most {@link #MAX_ENTITIES} entities and
 * {@link #MAX_PACKETS_PER_PASS} packets per dimension and player each pass (every {@link #INTERVAL} ticks).
 */
final class RemoteEntities {
	static final int INTERVAL = 2;
	static final int MAX_ENTITIES = 128;
	static final int MAX_PACKETS_PER_PASS = 200;
	private static final int PACKETS_PER_PAYLOAD = 100;
	private static final int BLOCK_ENTITY_INTERVAL = 10;
	private static final int MAX_BLOCK_ENTITY_SENDS = 64;

	private RemoteEntities() {
	}

	private static final class Known {
		double x;
		double y;
		double z;
		float yRot;
		float xRot;
		float head;
		List<SynchedEntityData.DataValue<?>> data;
		int equipHash;
		int[] passengers = new int[0];
	}

	/** What one player has been told about one dimension's entities. */
	static final class Tracker {
		private final Map<Integer, Known> known = new HashMap<>();
		private final Long2IntOpenHashMap blockEntityHashes = new Long2IntOpenHashMap();
		long packets;
		long bytes;
		int tracked;
		int skipped;

		int trackedCount() {
			return known.size();
		}
	}

	static void update(ServerPlayer player, ServerLevel target, ResourceKey<Level> dim, LongOpenHashSet sent, int t, Tracker tr, boolean dev) {
		if (sent.isEmpty()) {
			return;
		}
		int minCx = Integer.MAX_VALUE;
		int maxCx = Integer.MIN_VALUE;
		int minCz = Integer.MAX_VALUE;
		int maxCz = Integer.MIN_VALUE;
		for (long c : sent) {
			minCx = Math.min(minCx, RemoteRegion.unpackX(c));
			maxCx = Math.max(maxCx, RemoteRegion.unpackX(c));
			minCz = Math.min(minCz, RemoteRegion.unpackZ(c));
			maxCz = Math.max(maxCz, RemoteRegion.unpackZ(c));
		}
		AABB box = new AABB(minCx * 16.0, target.getMinY(), minCz * 16.0, (maxCx + 1) * 16.0, target.getMaxY(), (maxCz + 1) * 16.0);
		List<Entity> inside = new ArrayList<>(target.getEntities((Entity) null, box,
				e -> !e.isRemoved() && e.getRootVehicle() != player.getRootVehicle() && sent.contains(RemoteRegion.pack(e.blockPosition().getX() >> 4, e.blockPosition().getZ() >> 4))));
		if (inside.size() > MAX_ENTITIES) {
			// keep the ones nearest to the middle of the area (that is where the exit is)
			double cx = (minCx + maxCx + 1) * 8.0;
			double cz = (minCz + maxCz + 1) * 8.0;
			inside.sort(Comparator.comparingDouble(e -> (e.getX() - cx) * (e.getX() - cx) + (e.getZ() - cz) * (e.getZ() - cz)));
			tr.skipped = inside.size() - MAX_ENTITIES;
			inside = new ArrayList<>(inside.subList(0, MAX_ENTITIES));
		} else {
			tr.skipped = 0;
		}

		List<Packet<?>> out = new ArrayList<>();
		Set<Integer> seen = new HashSet<>();
		for (Entity e : inside) {
			if (out.size() >= MAX_PACKETS_PER_PASS) {
				break;
			}
			seen.add(e.getId());
			Known k = tr.known.get(e.getId());
			if (k == null) {
				k = new Known();
				tr.known.put(e.getId(), k);
				int data = e instanceof HangingEntity h ? h.getDirection().get3DDataValue() : 0;
				out.add(new ClientboundAddEntityPacket(e.getId(), e.getUUID(), e.getX(), e.getY(), e.getZ(), e.getXRot(), e.getYRot(),
						e.getType(), data, e.getDeltaMovement(), e.getYHeadRot()));
				remember(k, e);
				List<SynchedEntityData.DataValue<?>> values = e.getEntityData().getNonDefaultValues();
				if (values != null) {
					out.add(new ClientboundSetEntityDataPacket(e.getId(), values));
					k.data = copyData(values);
				}
				k.equipHash = equipment(e, out, true);
				k.passengers = passengerIds(e);
				if (k.passengers.length > 0) {
					out.add(new ClientboundSetPassengersPacket(e));
				}
				continue;
			}
			if (Math.abs(e.getX() - k.x) > 0.015 || Math.abs(e.getY() - k.y) > 0.015 || Math.abs(e.getZ() - k.z) > 0.015
					|| Math.abs(e.getYRot() - k.yRot) > 0.5f || Math.abs(e.getXRot() - k.xRot) > 0.5f || Math.abs(e.getYHeadRot() - k.head) > 0.5f) {
				out.add(ClientboundTeleportEntityPacket.teleport(e.getId(), PositionMoveRotation.of(e), Set.<Relative>of(), e.onGround()));
				remember(k, e);
			}
			List<SynchedEntityData.DataValue<?>> values = e.getEntityData().getNonDefaultValues();
			if (values != null && !sameData(values, k.data)) {
				out.add(new ClientboundSetEntityDataPacket(e.getId(), values));
				k.data = copyData(values);
			}
			int eq = equipment(e, out, false);
			if (eq != k.equipHash) {
				equipment(e, out, true);
				k.equipHash = eq;
			}
			int[] pass = passengerIds(e);
			if (!java.util.Arrays.equals(pass, k.passengers)) {
				out.add(new ClientboundSetPassengersPacket(e));
				k.passengers = pass;
			}
		}
		IntArrayList gone = new IntArrayList();
		var it = tr.known.keySet().iterator();
		while (it.hasNext()) {
			int id = it.next();
			if (!seen.contains(id)) {
				gone.add(id);
				it.remove();
			}
		}
		if (!gone.isEmpty()) {
			out.add(new ClientboundRemoveEntitiesPacket(gone.toIntArray()));
		}

		if (t % BLOCK_ENTITY_INTERVAL == 1) {
			blockEntities(target, sent, tr, out);
		}
		tr.tracked = tr.known.size();
		flush(player, target, dim, out, tr, dev);
	}

	/** Compares two lists of entity data; item stacks have no equals, so they are compared by content. */
	private static boolean sameData(List<SynchedEntityData.DataValue<?>> a, List<SynchedEntityData.DataValue<?>> b) {
		if (b == null || a.size() != b.size()) {
			return false;
		}
		for (int i = 0; i < a.size(); i++) {
			SynchedEntityData.DataValue<?> x = a.get(i);
			SynchedEntityData.DataValue<?> y = b.get(i);
			if (x.id() != y.id()) {
				return false;
			}
			Object vx = x.value();
			Object vy = y.value();
			if (vx instanceof ItemStack sx && vy instanceof ItemStack sy) {
				if (!ItemStack.matches(sx, sy)) {
					return false;
				}
			} else if (!java.util.Objects.equals(vx, vy)) {
				return false;
			}
		}
		return true;
	}

	private static List<SynchedEntityData.DataValue<?>> copyData(List<SynchedEntityData.DataValue<?>> values) {
		List<SynchedEntityData.DataValue<?>> copy = new ArrayList<>(values.size());
		for (SynchedEntityData.DataValue<?> v : values) {
			copy.add(v.value() instanceof ItemStack stack ? copyStack(v, stack) : v);
		}
		return copy;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static SynchedEntityData.DataValue<?> copyStack(SynchedEntityData.DataValue<?> v, ItemStack stack) {
		return new SynchedEntityData.DataValue(v.id(), v.serializer(), stack.copy());
	}

	private static void remember(Known k, Entity e) {
		k.x = e.getX();
		k.y = e.getY();
		k.z = e.getZ();
		k.yRot = e.getYRot();
		k.xRot = e.getXRot();
		k.head = e.getYHeadRot();
	}

	private static int[] passengerIds(Entity e) {
		List<Entity> p = e.getPassengers();
		int[] ids = new int[p.size()];
		for (int i = 0; i < ids.length; i++) {
			ids[i] = p.get(i).getId();
		}
		return ids;
	}

	/** Hash of the worn items; adds the packet when {@code add} and there is something worn. */
	private static int equipment(Entity e, List<Packet<?>> out, boolean add) {
		if (!(e instanceof LivingEntity living)) {
			return 0;
		}
		int hash = 1;
		List<Pair<EquipmentSlot, ItemStack>> items = new ArrayList<>();
		for (EquipmentSlot slot : EquipmentSlot.values()) {
			ItemStack stack = living.getItemBySlot(slot);
			if (!stack.isEmpty()) {
				items.add(Pair.of(slot, stack.copy()));
				hash = hash * 31 + slot.ordinal() * 1009 + net.minecraft.world.item.ItemStack.hashItemAndComponents(stack);
			}
		}
		if (add && !items.isEmpty()) {
			out.add(new ClientboundSetEquipmentPacket(e.getId(), items));
		}
		return hash;
	}

	private static void blockEntities(ServerLevel target, LongOpenHashSet sent, Tracker tr, List<Packet<?>> out) {
		int sends = 0;
		for (long c : sent) {
			LevelChunk chunk = target.getChunkSource().getChunkNow(RemoteRegion.unpackX(c), RemoteRegion.unpackZ(c));
			if (chunk == null) {
				continue;
			}
			for (BlockEntity be : chunk.getBlockEntities().values()) {
				if (be.isRemoved()) {
					continue;
				}
				ClientboundBlockEntityDataPacket packet = ClientboundBlockEntityDataPacket.create(be);
				if (packet == null) {
					continue;
				}
				long key = be.getBlockPos().asLong();
				int hash = be.getUpdateTag(target.registryAccess()).hashCode();
				if (!tr.blockEntityHashes.containsKey(key)) {
					tr.blockEntityHashes.put(key, hash);
				} else if (tr.blockEntityHashes.get(key) != hash && sends < MAX_BLOCK_ENTITY_SENDS) {
					tr.blockEntityHashes.put(key, hash);
					out.add(packet);
					sends++;
				}
			}
		}
	}

	private static void flush(ServerPlayer player, ServerLevel target, ResourceKey<Level> dim, List<Packet<?>> out, Tracker tr, boolean dev) {
		for (int i = 0; i < out.size(); i += PACKETS_PER_PAYLOAD) {
			List<Packet<?>> part = new ArrayList<>(out.subList(i, Math.min(out.size(), i + PACKETS_PER_PAYLOAD)));
			RemotePayloads.Entities payload = new RemotePayloads.Entities(dim, part);
			if (dev) {
				try {
					RegistryFriendlyByteBuf tmp = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), target.registryAccess());
					RemotePayloads.Entities.CODEC.encode(tmp, payload);
					tr.bytes += tmp.writerIndex();
					tmp.release();
				} catch (RuntimeException e) {
					RenderingPortalMod.LOGGER.warn("[remote-server] could not measure an entity payload", e);
				}
			}
			tr.packets += part.size();
			ServerPlayNetworking.send(player, payload);
		}
	}
}
