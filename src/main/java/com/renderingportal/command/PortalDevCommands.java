package com.renderingportal.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.portal.PortalLinks;
import java.util.Set;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Development commands for trying portals without playing by hand. Only registered with
 * {@code -Drenderingportal.dev=true}.
 *
 * <ul>
 * <li>{@code /portaldev setup <wallwall|wallfloor|floorwall|wallceiling|nether>}: builds a blue-ice road
 * with two linked portals, puts a boat at its start and sits you in it</li>
 * <li>{@code /portaldev launch <speed> [forward|down|up]}: gives the boat you ride this speed (blocks per
 * tick) in the direction it faces (or down / up)</li>
 * </ul>
 */
final class PortalDevCommands {
	private PortalDevCommands() {
	}

	static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("portalmod")
				.then(Commands.literal("dev")
						.then(Commands.literal("setup")
								.then(Commands.argument("scenario", Args.word())
										.executes(PortalDevCommands::setup)))
						.then(Commands.literal("launch")
								.then(Commands.argument("speed", Args.doubleArg(0.0, 10.0))
										.executes(ctx -> launch(ctx, "forward"))
										.then(Commands.argument("direction", Args.word())
												.executes(ctx -> launch(ctx, StringArgumentType.getString(ctx, "direction"))))))));
	}

	private static int setup(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		ServerLevel level = player.level();
		String scenario = StringArgumentType.getString(ctx, "scenario");
		Entity base = player.getRootVehicle();
		BlockPos o = BlockPos.containing(base.getX(), base.getY() + 0.1, base.getZ());
		int x0 = o.getX();
		int y0 = o.getY();
		int z0 = o.getZ();

		player.setGameMode(GameType.CREATIVE);
		level.getServer().getCommands().performPrefixedCommand(ctx.getSource().withSuppressedOutput(), "time set day");

		buildRoad(level, x0, y0, z0, 4, 70);

		Direction aFacing = Direction.WEST;
		BlockPos aPos = new BlockPos(x0 + 12, y0, z0);
		Vec3 boatPos = new Vec3(x0 + 2.5, y0, z0 + 0.5);
		float boatYaw = 270.0f;
		PortalBlockEntity a;
		PortalBlockEntity b;
		switch (scenario) {
			case "wallwall" -> {
				a = PortalBlock.place(level, aPos, aFacing, Direction.UP, 3, 3);
				b = PortalBlock.place(level, new BlockPos(x0 + 36, y0, z0), Direction.EAST, Direction.UP, 3, 3);
			}
			case "wallfloor" -> {
				a = PortalBlock.place(level, aPos, aFacing, Direction.UP, 3, 3);
				b = PortalBlock.place(level, new BlockPos(x0 + 36, y0, z0), Direction.UP, Direction.NORTH, 3, 3);
			}
			case "wallceiling" -> {
				a = PortalBlock.place(level, aPos, aFacing, Direction.UP, 3, 3);
				b = PortalBlock.place(level, new BlockPos(x0 + 36, y0 + 14, z0), Direction.DOWN, Direction.NORTH, 3, 3);
			}
			case "floorwall" -> {
				a = PortalBlock.place(level, new BlockPos(x0 + 12, y0 + 4, z0), Direction.UP, Direction.NORTH, 3, 3);
				b = PortalBlock.place(level, new BlockPos(x0 + 30, y0, z0), Direction.EAST, Direction.UP, 3, 3);
				boatPos = new Vec3(x0 + 12.5, y0 + 14, z0 + 0.5);
			}
			case "nether" -> {
				ServerLevel nether = level.getServer().getLevel(Level.NETHER);
				if (nether == null) {
					ctx.getSource().sendFailure(Component.literal("The Nether is not available"));
					return 0;
				}
				buildRoad(nether, x0, 100, z0, 28, 70);
				a = PortalBlock.place(level, aPos, aFacing, Direction.UP, 3, 3);
				b = PortalBlock.place(nether, new BlockPos(x0 + 36, 100, z0), Direction.EAST, Direction.UP, 3, 3);
			}
			default -> {
				ctx.getSource().sendFailure(Component.literal("Unknown scenario. Use wallwall, wallfloor, wallceiling, floorwall or nether"));
				return 0;
			}
		}
		if (a == null || b == null) {
			ctx.getSource().sendFailure(Component.literal("Could not place the portals"));
			return 0;
		}
		PortalLinks.link(a, b);

		EntityType<?> boatType = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("oak_boat"));
		Entity boat = boatType.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
		boat.snapTo(boatPos.x, boatPos.y, boatPos.z, boatYaw, 0.0f);
		level.addFreshEntity(boat);
		player.teleportTo(level, boatPos.x, boatPos.y, boatPos.z, Set.<Relative>of(), boatYaw, 0.0f, true);
		player.startRiding(boat, true, false);
		RenderingPortalMod.LOGGER.info("[portal-dev] setup {} done: boat at {} portals {} and {}", scenario, boatPos, a.getPortalId(), b.getPortalId());
		ctx.getSource().sendSuccess(() -> Component.literal("Set up " + scenario), false);
		return 1;
	}

	private static void buildRoad(ServerLevel level, int x0, int y0, int z0, int xMinOffset, int length) {
		for (int x = x0 - xMinOffset; x <= x0 + length; x++) {
			for (int z = z0 - 8; z <= z0 + 8; z++) {
				level.setBlock(new BlockPos(x, y0 - 1, z), Blocks.BLUE_ICE.defaultBlockState(), 2);
				for (int y = y0; y <= y0 + 18; y++) {
					BlockPos pos = new BlockPos(x, y, z);
					if (!level.getBlockState(pos).isAir()) {
						level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
					}
				}
			}
		}
	}

	private static int launch(CommandContext<CommandSourceStack> ctx, String direction) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		double speed = DoubleArgumentType.getDouble(ctx, "speed");
		Entity root = player.getRootVehicle();
		Vec3 dir = switch (direction) {
			case "down" -> new Vec3(0.0, -1.0, 0.0);
			case "up" -> new Vec3(0.0, 1.0, 0.0);
			default -> Vec3.directionFromRotation(0.0f, root.getYRot());
		};
		Vec3 v = dir.scale(speed);
		root.setDeltaMovement(v);
		player.connection.send(new ClientboundSetEntityMotionPacket(root.getId(), v));
		RenderingPortalMod.LOGGER.info("[portal-dev] launch {} blocks/tick {} entity={}", speed, direction, root.getType());
		ctx.getSource().sendSuccess(() -> Component.literal("Launched at " + speed + " blocks/tick"), false);
		return 1;
	}

	// ---- more development commands: road, place, linklast, boat, list ----

	private static final java.util.List<net.minecraft.core.GlobalPos> PLACED = new java.util.ArrayList<>();

	static void registerExtra(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("portalmod")
				.then(Commands.literal("dev")
						.then(Commands.literal("road").executes(ctx -> {
							ServerPlayer p = ctx.getSource().getPlayerOrException();
							BlockPos o = p.blockPosition();
							buildRoad(p.level(), o.getX(), o.getY(), o.getZ(), 4, 70);
							return 1;
						}))
						.then(Commands.literal("place")
								.then(Commands.argument("face", Args.word())
										.then(Commands.argument("dx", Args.integer())
												.then(Commands.argument("dz", Args.integer())
														.executes(ctx -> place(ctx, 0, false))
														.then(Commands.argument("dy", Args.integer())
																.executes(ctx -> place(ctx, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dy"), false))
																.then(Commands.literal("sneak").executes(ctx -> place(ctx, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dy"), true))))))))
						.then(Commands.literal("legacy").executes(PortalDevCommands::legacy))
						.then(Commands.literal("linklast").executes(PortalDevCommands::linkLast))
						.then(Commands.literal("unlink")
								.then(Commands.argument("dx", Args.integer())
										.then(Commands.argument("dy", Args.integer())
												.then(Commands.argument("dz", Args.integer()).executes(PortalDevCommands::unlink)))))
						.then(Commands.literal("boat")
								.then(Commands.argument("dx", Args.integer())
										.executes(ctx -> boat(ctx, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dx"), 0))
										.then(Commands.argument("dy", Args.integer())
												.executes(ctx -> boat(ctx, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dx"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dy"))))))
						.then(Commands.literal("list").executes(PortalDevCommands::list))));
	}

	/** Uses a portal_block item on a block face, the same way a player does (placement rules and all). */
	private static int place(CommandContext<CommandSourceStack> ctx, int dy, boolean sneak) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		ServerLevel level = player.level();
		Direction face = Direction.byName(StringArgumentType.getString(ctx, "face"));
		int dx = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dx");
		int dz = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dz");
		if (face == null) {
			ctx.getSource().sendFailure(Component.literal("face must be north, south, east, west, up or down"));
			return 0;
		}
		BlockPos anchor = player.blockPosition().offset(dx, dy, dz);
		BlockPos clicked = anchor.relative(face.getOpposite());
		if (!level.getBlockState(clicked).isSolid()) {
			level.setBlock(clicked, Blocks.STONE.defaultBlockState(), 2);
		}
		level.setBlock(anchor, Blocks.AIR.defaultBlockState(), 2);
		net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(com.renderingportal.registry.ModBlocks.PORTAL_BLOCK_ITEM);
		player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
		player.setShiftKeyDown(sneak);
		Vec3 hitVec = Vec3.atCenterOf(clicked).add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5));
		net.minecraft.world.phys.BlockHitResult hit = new net.minecraft.world.phys.BlockHitResult(hitVec, face, clicked, false);
		var result = stack.useOn(new net.minecraft.world.item.context.UseOnContext(player, net.minecraft.world.InteractionHand.MAIN_HAND, hit));
		player.setShiftKeyDown(false);
		BlockPos placed = level.getBlockState(anchor).is(com.renderingportal.registry.ModBlocks.PORTAL_BLOCK) ? anchor : null;
		if (placed == null && level.getBlockState(clicked.relative(face)).is(com.renderingportal.registry.ModBlocks.PORTAL_BLOCK)) {
			placed = clicked.relative(face);
		}
		RenderingPortalMod.LOGGER.info("[portal-dev] place face={} sneak={} result={} placedAt={} describe={}", face, sneak, result, placed,
				placed != null && level.getBlockEntity(placed) instanceof PortalBlockEntity be ? be.describe().getString() : "-");
		if (placed != null) {
			PLACED.add(net.minecraft.core.GlobalPos.of(level.dimension(), placed));
		}
		return placed != null ? 1 : 0;
	}

	/** Links the last two portals placed with {@code dev place}, with the linker item code path. */
	private static int linkLast(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		if (PLACED.size() < 2) {
			return 0;
		}
		BlockPos a = PLACED.get(PLACED.size() - 2).pos();
		BlockPos b = PLACED.get(PLACED.size() - 1).pos();
		ServerLevel level = player.level().getServer().getLevel(PLACED.get(PLACED.size() - 2).dimension());
		ServerLevel levelB = player.level().getServer().getLevel(PLACED.get(PLACED.size() - 1).dimension());
		com.renderingportal.item.PortalLinkerItem.linkPortal(level, a, player);
		com.renderingportal.item.PortalLinkerItem.linkPortal(levelB, b, player);
		RenderingPortalMod.LOGGER.info("[portal-dev] linklast {} <-> {}: {} / {}", a, b,
				level.getBlockEntity(a) instanceof PortalBlockEntity pa ? pa.describe().getString() : "-",
				levelB.getBlockEntity(b) instanceof PortalBlockEntity pb ? pb.describe().getString() : "-");
		return 1;
	}

	/** Uses the linker on the given block (relative to the last portal placed) while sneaking. */
	private static int unlink(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		ServerLevel level = player.level();
		BlockPos last = PLACED.get(PLACED.size() - 1).pos();
		BlockPos at = last.offset(com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dx"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dy"), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "dz"));
		player.setShiftKeyDown(true);
		com.renderingportal.item.PortalLinkerItem.linkPortal(level, at, player);
		player.setShiftKeyDown(false);
		RenderingPortalMod.LOGGER.info("[portal-dev] unlink at {} ({}): {}", at, level.getBlockState(at).getBlock(),
				level.getBlockEntity(last) instanceof PortalBlockEntity be ? be.describe().getString() : "-");
		return 1;
	}

	private static int boat(CommandContext<CommandSourceStack> ctx, int dx, int dy) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		ServerLevel level = player.level();
		BlockPos o = player.blockPosition();
		Vec3 pos = new Vec3(o.getX() + dx + 0.5, o.getY() + dy, o.getZ() + 0.5);
		EntityType<?> boatType = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("oak_boat"));
		Entity boat = boatType.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
		boat.snapTo(pos.x, pos.y, pos.z, 270.0f, 0.0f);
		level.addFreshEntity(boat);
		player.teleportTo(level, pos.x, pos.y, pos.z, Set.<Relative>of(), 270.0f, 0.0f, true);
		player.startRiding(boat, true, false);
		return 1;
	}

	private static int list(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		for (var info : com.renderingportal.api.PortalApi.getPortals(player.level())) {
			RenderingPortalMod.LOGGER.info("[portal-dev] list {} dim={} center={} normal={} up={} size={}x{} link={}", info.id().toString().substring(0, 8),
					info.dimension().identifier(), info.center(), info.normal(), info.up(), info.width(), info.height(),
					info.link().map(l -> l.id().toString().substring(0, 8) + "@" + l.dimension().identifier() + " " + l.center()).orElse("-"));
		}
		return 1;
	}

	/** Loads two portals from NBT written by the old 3x3 mod (facing north/south, no dimension, no up direction). */
	private static int legacy(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerLevel level = ctx.getSource().getPlayerOrException().level();
		BlockPos o = ctx.getSource().getPlayerOrException().blockPosition();
		BlockPos a = o.offset(5, 2, 0);
		BlockPos b = o.offset(15, 2, 0);
		String ida = "11111111-1111-1111-1111-111111111111";
		String idb = "22222222-2222-2222-2222-222222222222";
		legacyBlock(level, a, Direction.NORTH, ida, idb, b);
		legacyBlock(level, b, Direction.SOUTH, idb, ida, a);
		return 1;
	}

	private static void legacyBlock(ServerLevel level, BlockPos pos, Direction facing, String id, String linked, BlockPos linkedPos) {
		level.setBlock(pos, com.renderingportal.registry.ModBlocks.PORTAL_BLOCK.defaultBlockState()
				.setValue(PortalBlock.FACING, facing), 2);
		net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
		tag.putString("PortalId", id);
		tag.putString("LinkedPortalId", linked);
		tag.putInt("LinkedPortalX", linkedPos.getX());
		tag.putInt("LinkedPortalY", linkedPos.getY());
		tag.putInt("LinkedPortalZ", linkedPos.getZ());
		tag.putInt("Width", 3);
		tag.putInt("Height", 3);
		var be = level.getBlockEntity(pos);
		if (be != null) {
			be.loadCustomOnly(net.minecraft.world.level.storage.TagValueInput.create(
					net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), tag));
			be.setChanged();
			level.sendBlockUpdated(pos, be.getBlockState(), be.getBlockState(), 3);
		}
		RenderingPortalMod.LOGGER.info("[portal-dev] legacy block loaded at {} facing {}", pos, facing);
	}
}
