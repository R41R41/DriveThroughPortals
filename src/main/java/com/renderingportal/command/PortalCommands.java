package com.renderingportal.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.block.PortalSizes;
import com.renderingportal.block.PortalSurfaceBlock;
import com.renderingportal.portal.PortalMath;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * {@code /portalsize <width> <height>}: sets the size of the portals you place next, and resizes the
 * portal you are looking at (1 to 16 blocks each). The development commands under {@code /portaldev}
 * exist only when the game is started with {@code -Drenderingportal.dev=true}.
 */
public final class PortalCommands {
	private PortalCommands() {
	}

	public static void register() {
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
			dispatcher.register(Commands.literal("portalmod")
					.then(Commands.literal("size")
							.then(Commands.argument("width", Args.integer(1, PortalMath.MAX_SIZE))
									.then(Commands.argument("height", Args.integer(1, PortalMath.MAX_SIZE))
											.executes(PortalCommands::size)))));
			if (Boolean.getBoolean("renderingportal.dev")) {
				PortalDevCommands.register(dispatcher);
				PortalDevCommands.registerExtra(dispatcher);
				PortalViewDevCommands.register(dispatcher);
			}
			// The client has its own /portalmod command (renderer settings) that would swallow ours, so the
			// server commands are also reachable under their own roots.
			var tree = dispatcher.getRoot().getChild("portalmod");
			dispatcher.register(Commands.literal("portalsize").redirect(tree.getChild("size")));
			if (tree.getChild("dev") != null) {
				dispatcher.register(Commands.literal("portaldev").redirect(tree.getChild("dev")));
			}
		});
	}

	private static int size(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		int width = IntegerArgumentType.getInteger(ctx, "width");
		int height = IntegerArgumentType.getInteger(ctx, "height");
		PortalSizes.set(player, width, height);
		PortalBlockEntity target = lookedAtPortal(player);
		if (target != null && player.level() instanceof ServerLevel level) {
			PortalBlock.resize(level, target, width, height);
			ctx.getSource().sendSuccess(() -> Component.translatable("renderingportalmod.size.resized", width, height), false);
		} else {
			ctx.getSource().sendSuccess(() -> Component.translatable("renderingportalmod.size.next", width, height), false);
		}
		return 1;
	}

	/** The portal the player is looking at (within 8 blocks), or null. */
	private static PortalBlockEntity lookedAtPortal(ServerPlayer player) {
		HitResult hit = player.pick(8.0, 0.0f, false);
		if (!(hit instanceof BlockHitResult blockHit)) {
			return null;
		}
		BlockPos pos = blockHit.getBlockPos();
		ServerLevel level = player.level();
		BlockEntity be = level.getBlockEntity(pos);
		if (be instanceof PortalBlockEntity portal) {
			return portal;
		}
		var state = level.getBlockState(pos);
		if (state.getBlock() instanceof PortalSurfaceBlock) {
			BlockPos anchor = PortalSurfaceBlock.findAnchor(level, pos, state.getValue(PortalSurfaceBlock.FACING));
			if (anchor != null && level.getBlockEntity(anchor) instanceof PortalBlockEntity portal) {
				return portal;
			}
		}
		return null;
	}
}
