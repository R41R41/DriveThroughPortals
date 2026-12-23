package com.renderingportal.client;

import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.portal.PortalData;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;

public final class PortalClientManager {
	private static final Map<BlockPos, PortalData> BY_POS = new ConcurrentHashMap<>();
	private static final Map<UUID, BlockPos> POS_BY_ID = new ConcurrentHashMap<>();

	private PortalClientManager() {
	}

	public static void update(PortalBlockEntity blockEntity) {
		PortalData data = blockEntity.toPortalData();
		BY_POS.put(blockEntity.getBlockPos().immutable(), data);
		POS_BY_ID.put(data.portalId(), blockEntity.getBlockPos().immutable());
	}

	public static void remove(BlockPos pos) {
		PortalData removed = BY_POS.remove(pos);
		if (removed != null) {
			POS_BY_ID.remove(removed.portalId());
		}
	}

	public static void removeIf(java.util.function.Predicate<PortalData> gone) {
		for (Map.Entry<BlockPos, PortalData> e : BY_POS.entrySet()) {
			if (gone.test(e.getValue())) {
				remove(e.getKey());
			}
		}
	}

	public static Optional<PortalData> get(UUID id) {
		BlockPos pos = POS_BY_ID.get(id);
		if (pos == null) {
			return Optional.empty();
		}
		return Optional.ofNullable(BY_POS.get(pos));
	}

	public static List<PortalData> getLoadedPortals() {
		return List.copyOf(BY_POS.values());
	}

	public static Collection<PortalData> getLinkedPortals() {
		return BY_POS.values().stream()
				.filter(portal -> portal.linkedPortalId().isPresent() && portal.facing().getAxis() != net.minecraft.core.Direction.Axis.Y)
				.toList();
	}

	public static void clear() {
		BY_POS.clear();
		POS_BY_ID.clear();
	}
}
