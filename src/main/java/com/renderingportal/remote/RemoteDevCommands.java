package com.renderingportal.remote;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.renderingportal.RenderingPortalMod;
import java.util.Set;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * Development commands for trying the remote view without op rights (only with {@code -Drenderingportal.dev=true}):
 * <ul>
 * <li>{@code /remotedev tp <overworld|nether|end> <x> <y> <z>}: leaves any vehicle and moves there.</li>
 * <li>{@code /remotedev block <dim> <x> <y> <z> <block>}: sets a block (like {@code /setblock}).</li>
 * <li>{@code /remotedev launch <speed in tenths of a block per tick> <yaw>}: sets the speed of the vehicle (or the player).</li>
 * </ul>
 */
final class RemoteDevCommands {
	private RemoteDevCommands() {
	}

	static void register() {
		if (!Boolean.getBoolean("renderingportal.dev")) {
			return;
		}
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> dispatcher.register(Commands.literal("remotedev")
				.then(Commands.literal("tp")
						.then(Commands.argument("dim", word())
								.then(Commands.argument("x", integer())
										.then(Commands.argument("y", integer())
												.then(Commands.argument("z", integer()).executes(RemoteDevCommands::tp))))))
				.then(Commands.literal("block")
						.then(Commands.argument("dim", word())
								.then(Commands.argument("x", integer())
										.then(Commands.argument("y", integer())
												.then(Commands.argument("z", integer())
														.then(Commands.argument("block", word()).executes(RemoteDevCommands::block)))))))
				.then(Commands.literal("spawn")
						.then(Commands.argument("dim", word())
								.then(Commands.argument("x", integer())
										.then(Commands.argument("y", integer())
												.then(Commands.argument("z", integer())
														.then(Commands.argument("what", word()).executes(RemoteDevCommands::spawn)))))))
				.then(Commands.literal("sign")
						.then(Commands.argument("dim", word())
								.then(Commands.argument("x", integer())
										.then(Commands.argument("y", integer())
												.then(Commands.argument("z", integer())
														.then(Commands.argument("text", word()).executes(RemoteDevCommands::sign)))))))
				.then(Commands.literal("hash").executes(ctx -> {
					RemoteViewServer.devHash(ctx.getSource().getPlayerOrException());
					return 1;
				}))
				.then(Commands.literal("launch")
						.then(Commands.argument("speed", integer())
								.then(Commands.argument("yaw", integer()).executes(RemoteDevCommands::launch))))));
	}

	private static ArgumentType<Integer> integer() {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.IntegerArgument.integer();
		*///?} else {
		return IntegerArgumentType.integer();
		//?}
	}

	private static ArgumentType<String> word() {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.StringArgument.word();
		*///?} else {
		return StringArgumentType.word();
		//?}
	}

	private static ServerLevel level(CommandContext<CommandSourceStack> ctx) {
		String name = StringArgumentType.getString(ctx, "dim");
		return ctx.getSource().getServer().getLevel(switch (name) {
			case "nether" -> Level.NETHER;
			case "end" -> Level.END;
			default -> Level.OVERWORLD;
		});
	}

	private static int tp(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		ServerLevel level = level(ctx);
		double x = IntegerArgumentType.getInteger(ctx, "x") + 0.5;
		double y = IntegerArgumentType.getInteger(ctx, "y");
		double z = IntegerArgumentType.getInteger(ctx, "z") + 0.5;
		player.stopRiding();
		player.teleportTo(level, x, y, z, Set.<Relative>of(), player.getYRot(), player.getXRot(), true);
		RenderingPortalMod.LOGGER.info("[remote-dev] tp to {} {} {} {}", level.dimension().identifier(), x, y, z);
		return 1;
	}

	private static int block(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerLevel level = level(ctx);
		BlockPos pos = new BlockPos(IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "y"), IntegerArgumentType.getInteger(ctx, "z"));
		Block block = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(StringArgumentType.getString(ctx, "block")));
		level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true);
		level.setBlock(pos, block.defaultBlockState(), 3);
		RenderingPortalMod.LOGGER.info("[remote-dev] block {} at {} {}", block, level.dimension().identifier(), pos);
		return 1;
	}

	private static int spawn(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerLevel level = level(ctx);
		BlockPos pos = new BlockPos(IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "y"), IntegerArgumentType.getInteger(ctx, "z"));
		String what = StringArgumentType.getString(ctx, "what");
		level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true);
		Entity entity;
		if (what.equals("clear")) {
			var all = level.getEntities((Entity) null, new net.minecraft.world.phys.AABB(pos).inflate(40.0), e -> !(e instanceof net.minecraft.world.entity.player.Player));
			all.forEach(Entity::discard);
			RenderingPortalMod.LOGGER.info("[remote-dev] cleared {} entities at {}", all.size(), pos);
			return 1;
		}
		switch (what) {
			case "item" -> entity = new net.minecraft.world.entity.item.ItemEntity(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
					new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 3));
			case "frame" -> {
				// a stone wall behind it, the frame faces west, holds a diamond
				level.setBlock(pos.east(), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
				net.minecraft.world.entity.decoration.ItemFrame frame = new net.minecraft.world.entity.decoration.ItemFrame(level, pos, net.minecraft.core.Direction.WEST);
				frame.setItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
				entity = frame;
			}
			default -> {
				var type = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(what));
				//? if >=26.1 {
				/*entity = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				*///?} else {
				entity = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				//?}
				if (entity == null) {
					return 0;
				}
				entity.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
				if (entity instanceof net.minecraft.world.entity.Mob mob) {
					mob.setPersistenceRequired();
				}
			}
		}
		level.addFreshEntity(entity);
		RenderingPortalMod.LOGGER.info("[remote-dev] spawn {} id {} at {} {}", what, entity.getId(), level.dimension().identifier(), pos);
		return 1;
	}

	private static int sign(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerLevel level = level(ctx);
		BlockPos pos = new BlockPos(IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "y"), IntegerArgumentType.getInteger(ctx, "z"));
		level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true);
		if (!(level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.SignBlockEntity)) {
			level.setBlock(pos, net.minecraft.world.level.block.Blocks.OAK_SIGN.defaultBlockState(), 3);
		}
		if (!(level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.SignBlockEntity sign)) {
			return 0;
		}
		//? if >=26.1 {
		/*RenderingPortalMod.LOGGER.info("[remote-dev] sign text is not wired for this version");
		*///?} else {
		net.minecraft.world.level.block.entity.SignText text = sign.getFrontText().setMessage(0, Component.literal(StringArgumentType.getString(ctx, "text")));
		sign.setText(text, true);
		//?}
		level.sendBlockUpdated(pos, sign.getBlockState(), sign.getBlockState(), 3);
		RenderingPortalMod.LOGGER.info("[remote-dev] sign text set at {} {}", level.dimension().identifier(), pos);
		return 1;
	}

	private static int launch(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		double speed = IntegerArgumentType.getInteger(ctx, "speed") / 10.0;
		float yaw = IntegerArgumentType.getInteger(ctx, "yaw");
		Entity root = player.getRootVehicle();
		Vec3 v = Vec3.directionFromRotation(0.0f, yaw).scale(speed);
		root.setDeltaMovement(v);
		player.connection.send(new ClientboundSetEntityMotionPacket(root.getId(), v));
		RenderingPortalMod.LOGGER.info("[remote-dev] launch {} blocks/tick yaw {} entity={}", speed, yaw, root.getType());
		ctx.getSource().sendSuccess(() -> Component.literal("Launched"), false);
		return 1;
	}
}
