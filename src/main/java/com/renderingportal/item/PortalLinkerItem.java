package com.renderingportal.item;

import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.block.PortalSurfaceBlock;
import com.renderingportal.compat.Compat;
import com.renderingportal.portal.PortalLinks;
import com.renderingportal.registry.ModBlocks;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Links two portals: right-click the first, then the second (it may be in another dimension; the selection
 * is kept while you travel). Right-click a linked portal while sneaking to unlink it.
 */
public final class PortalLinkerItem extends Item {
	private record Selected(ResourceKey<Level> dimension, BlockPos pos) {
	}

	private static final Map<UUID, Selected> SELECTED_PORTALS = new HashMap<>();

	public PortalLinkerItem(Properties settings) {
		super(settings);
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Level world = context.getLevel();
		Player player = context.getPlayer();
		if (player == null) {
			return InteractionResult.PASS;
		}

		return linkPortal(world, context.getClickedPos(), player);
	}

	public static InteractionResult linkPortal(Level world, BlockPos clicked, Player player) {
		if (world.isClientSide()) {
			return InteractionResult.SUCCESS;
		}

		// Sneaking skips what the clicked block does with the item: any block of the plate stands for the portal here as well.
		BlockState state = world.getBlockState(clicked);
		BlockPos anchor = state.is(ModBlocks.PORTAL_SURFACE_BLOCK) ? PortalSurfaceBlock.findAnchor(world, clicked, state.getValue(PortalSurfaceBlock.FACING)) : null;
		BlockPos pos = anchor == null ? clicked : anchor;
		if (!(world.getBlockEntity(pos) instanceof PortalBlockEntity portal)) {
			Compat.overlayMessage(player, Component.translatable("renderingportalmod.linker.not_portal"));
			return InteractionResult.FAIL;
		}

		if (player.isShiftKeyDown()) {
			PortalLinks.unlink(portal);
			SELECTED_PORTALS.remove(player.getUUID());
			Compat.overlayMessage(player, Component.translatable("renderingportalmod.linker.unlinked"));
			return InteractionResult.SUCCESS;
		}

		UUID playerId = player.getUUID();
		Selected selected = SELECTED_PORTALS.get(playerId);
		if (selected == null || (selected.dimension().equals(world.dimension()) && selected.pos().equals(pos))) {
			SELECTED_PORTALS.put(playerId, new Selected(world.dimension(), pos.immutable()));
			Compat.overlayMessage(player, Component.translatable("renderingportalmod.linker.selected"));
			return InteractionResult.SUCCESS;
		}

		ServerLevel selectedLevel = ((ServerLevel) world).getServer().getLevel(selected.dimension());
		if (selectedLevel == null || !(selectedLevel.getBlockEntity(selected.pos()) instanceof PortalBlockEntity selectedPortal)) {
			SELECTED_PORTALS.remove(playerId);
			Compat.overlayMessage(player, Component.translatable("renderingportalmod.linker.first_gone"));
			return InteractionResult.FAIL;
		}

		PortalLinks.link(selectedPortal, portal);
		SELECTED_PORTALS.remove(playerId);

		Compat.overlayMessage(player, Component.translatable("renderingportalmod.linker.linked"));
		return InteractionResult.SUCCESS;
	}
}
