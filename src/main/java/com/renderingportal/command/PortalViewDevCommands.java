package com.renderingportal.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.api.PortalApi;
import com.renderingportal.api.PortalInfo;
import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.portal.PortalLinks;
import java.util.Set;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Development scenes for the portal view renderer ({@code -Drenderingportal.dev=true}):
 * {@code /portalmod dev scene <faceA> <wA> <hA> <faceB> <wB> <hB> <same|nether>} builds a platform with portal A
 * (the viewer stands in front of it) and portal B somewhere else, surrounded by coloured pillars so that the picture
 * seen through A is easy to recognise, links them and puts the player in front of A.
 *
 * <p>Faces are the portal normals: north, south, east, west, up (floor portal) or down (ceiling portal).
 * {@code /portalmod dev view <dist> <side> <lift>} puts the eye in front of portal A of the last scene (see {@link #view}).
 */
final class PortalViewDevCommands {
	private PortalViewDevCommands() {
	}

	static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("portalmod")
				.then(Commands.literal("dev")
						.then(Commands.literal("scene")
								.then(Commands.argument("faceA", Args.word())
										.then(Commands.argument("wA", Args.integer(1, 16))
												.then(Commands.argument("hA", Args.integer(1, 16))
														.then(Commands.argument("faceB", Args.word())
																.then(Commands.argument("wB", Args.integer(1, 16))
																		.then(Commands.argument("hB", Args.integer(1, 16))
																				.then(Commands.argument("dim", Args.word()).executes(PortalViewDevCommands::scene)))))))))
						.then(Commands.literal("overworld").executes(ctx -> {
							ServerPlayer p = ctx.getSource().getPlayerOrException();
							ServerLevel ow = p.level().getServer().getLevel(Level.OVERWORLD);
							if (p.getRootVehicle() != p) {
								p.stopRiding();
							}
							p.teleportTo(ow, -40.5, 90.0, 300.0 * sceneCounter + 0.5, Set.<Relative>of(), 0.0f, 0.0f, true);
							return 1;
						}))
						.then(Commands.literal("do").then(Commands.argument("command", Args.greedy()).executes(ctx -> {
							// development only: run any command with full permission (a single-player world without cheats has none)
							ServerPlayer player = ctx.getSource().getPlayerOrException();
							CommandSourceStack source = ctx.getSource().getServer().createCommandSourceStack().withEntity(player).withLevel(player.level()).withPosition(player.position()).withRotation(player.getRotationVector());
							source.getServer().getCommands().performPrefixedCommand(source, StringArgumentType.getString(ctx, "command"));
							return 1;
						})))
						.then(Commands.literal("view")
								.then(Commands.argument("dist", Args.doubleArg(-60.0, 60.0))
										.then(Commands.argument("side", Args.doubleArg(-60.0, 60.0))
												.then(Commands.argument("lift", Args.doubleArg(-60.0, 60.0)).executes(PortalViewDevCommands::view)))))));
	}

	private static double num(CommandContext<CommandSourceStack> ctx, String name) {
		return com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, name);
	}

	private static int sceneCounter;
	private static Vec3 lastCenter;
	private static Vec3 lastNormal;
	private static Vec3 lastUp;

	/** Puts the eye at {@code dist} in front of portal A (negative: behind), {@code side} to its right and {@code lift} above its centre, looking at the centre. */
	private static int view(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		if (lastCenter == null) {
			return 0;
		}
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		if (player.getRootVehicle() != player) {
			player.stopRiding();
		}
		Vec3 right = lastNormal.cross(lastUp);
		Vec3 eye = lastCenter.add(lastNormal.scale(num(ctx, "dist"))).add(right.scale(num(ctx, "side"))).add(lastUp.scale(num(ctx, "lift")));
		Vec3 look = lastCenter.subtract(eye).normalize();
		double yaw = Math.toDegrees(Math.atan2(-look.x, look.z));
		double pitch = -Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, look.y))));
		player.teleportTo(player.level(), eye.x, eye.y - 1.62, eye.z, Set.<Relative>of(), (float) yaw, (float) pitch, true);
		player.getAbilities().flying = true;
		player.onUpdateAbilities();
		return 1;
	}

	private static Block block(String id) {
		return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(net.minecraft.resources.Identifier.withDefaultNamespace(id));
	}

	private static Direction face(String name) {
		return Direction.byName(name);
	}

	private static Direction plateUp(Direction face) {
		return face.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
	}

	private static int scene(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		ServerLevel level = player.level();
		Direction fa = face(StringArgumentType.getString(ctx, "faceA"));
		Direction fb = face(StringArgumentType.getString(ctx, "faceB"));
		if (fa == null || fb == null) {
			ctx.getSource().sendFailure(Component.literal("face must be north, south, east, west, up or down"));
			return 0;
		}
		int wa = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "wA");
		int ha = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "hA");
		int wb = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "wB");
		int hb = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "hB");
		boolean nether = "nether".equals(StringArgumentType.getString(ctx, "dim"));
		ServerLevel levelB = level;
		if (nether) {
			levelB = level.getServer().getLevel(Level.NETHER);
			if (levelB == null) {
				ctx.getSource().sendFailure(Component.literal("The Nether is not available"));
				return 0;
			}
		}

		Entity root = player.getRootVehicle();
		if (root != player) {
			player.stopRiding();
		}
		player.setGameMode(GameType.CREATIVE);
		level.getServer().getCommands().performPrefixedCommand(ctx.getSource().withSuppressedOutput(), "time set day");
		BlockPos o = new BlockPos(0, 80, 300 * sceneCounter++);
		int y0 = o.getY();
		BlockPos aPos = new BlockPos(o.getX(), y0 + 8, o.getZ());
		BlockPos bPos = nether ? new BlockPos(o.getX() + 200, 100, o.getZ()) : new BlockPos(o.getX() + 120, y0 + 8, o.getZ());

		stage(level, aPos, fa, false, block("white_concrete"), block("gray_concrete"));
		stage(levelB, bPos, fb, true, nether ? Blocks.NETHERRACK : Blocks.GRASS_BLOCK, null);
		PortalBlockEntity a = PortalBlock.place(level, aPos, fa, plateUp(fa), wa, ha);
		PortalBlockEntity b = PortalBlock.place(levelB, bPos, fb, plateUp(fb), wb, hb);
		if (a == null || b == null) {
			ctx.getSource().sendFailure(Component.literal("Could not place the portals"));
			return 0;
		}
		PortalLinks.link(a, b);
		if ("same2".equals(StringArgumentType.getString(ctx, "dim"))) {
			// a second pair: portal A2 beside A, its exit B2 beside B
			Direction side = perpendicular(fa)[1];
			BlockPos a2Pos = aPos.relative(side, 7);
			BlockPos b2Pos = bPos.relative(perpendicular(fb)[1], 50);
			stage(levelB, b2Pos, fb, true, block("sand"), null);
			PortalBlockEntity a2 = PortalBlock.place(level, a2Pos, fa, plateUp(fa), wa, ha);
			PortalBlockEntity b2 = PortalBlock.place(levelB, b2Pos, fb, plateUp(fb), wb, hb);
			if (a2 != null && b2 != null) {
				PortalLinks.link(a2, b2);
			}
		}

		PortalInfo info = PortalApi.getPortal(level, a.getPortalId()).orElse(null);
		Vec3 center = info != null ? info.center() : Vec3.atCenterOf(aPos);
		Vec3 n = new Vec3(fa.getStepX(), fa.getStepY(), fa.getStepZ());
		lastCenter = center;
		lastNormal = info != null ? info.normal() : n;
		lastUp = info != null ? info.up() : new Vec3(0.0, 1.0, 0.0);
		Vec3 viewer = center.add(n.scale(9.0));
		Vec3 look = n.scale(-1.0);
		double yaw = Math.toDegrees(Math.atan2(-look.x, look.z));
		double pitch = -Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, look.y))));
		// the eye should be at the plate centre height for wall plates; for floor / ceiling plates keep the offset
		double feetY = fa.getAxis() == Direction.Axis.Y ? viewer.y - 1.62 * (fa == Direction.UP ? 0.0 : 1.0) : viewer.y - 1.62;
		player.teleportTo(level, viewer.x, feetY, viewer.z, Set.<Relative>of(), (float) yaw, (float) pitch, true);
		player.getAbilities().flying = true;
		player.onUpdateAbilities();
		RenderingPortalMod.LOGGER.info("[portal-dev] scene A={}@{} {}x{} B={}@{} {}x{} nether={} viewer={} centerA={}", fa, aPos, wa, ha, fb, bPos, wb, hb, nether, viewer, center);
		ctx.getSource().sendSuccess(() -> Component.literal("scene ready"), false);
		return 1;
	}

	/**
	 * Clears a 41 x 41 x 41 box around a portal anchor, adds a floor / markers: pillars in four colours around the
	 * viewing side so the view is recognisable.
	 */
	private static void stage(ServerLevel level, BlockPos anchor, Direction face, boolean coloured, Block ground, Block alt) {
		int r = 20;
		for (int dx = -r; dx <= r; dx++) {
			for (int dy = -r; dy <= r; dy++) {
				for (int dz = -r; dz <= r; dz++) {
					BlockPos p = anchor.offset(dx, dy, dz);
					if (!level.getBlockState(p).isAir()) {
						level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
					}
				}
			}
		}
		// floor: a thick slab well below the anchor so floor / ceiling portals have room
		int floorY = anchor.getY() - 12;
		for (int dx = -r; dx <= r; dx++) {
			for (int dz = -r; dz <= r; dz++) {
				boolean checker = ((dx + dz) & 1) == 0;
				level.setBlock(new BlockPos(anchor.getX() + dx, floorY, anchor.getZ() + dz), (alt != null && checker ? alt : ground).defaultBlockState(), 2);
			}
		}
		if (!coloured) {
			// a ring of markers on the platform of the viewing side, so the viewer's own area is recognisable too
			for (int i = -r; i <= r; i += 5) {
				level.setBlock(new BlockPos(anchor.getX() + i, floorY + 1, anchor.getZ() - r), block("black_wool").defaultBlockState(), 2);
				level.setBlock(new BlockPos(anchor.getX() + i, floorY + 1, anchor.getZ() + r), block("black_wool").defaultBlockState(), 2);
			}
			return;
		}
		Block[] wools = {block("red_wool"), block("blue_wool"), block("yellow_wool"), block("lime_wool")};
		// pillars: in front of the portal (along its normal), at the four sides of the view axis
		int[][] sides = {{4, 0}, {-4, 0}, {0, 4}, {0, -4}};
		Direction[] perp = perpendicular(face);
		for (int k = 0; k < 4; k++) {
			for (int i = 0; i < 6; i++) {
				BlockPos p = anchor
						.relative(face, 10 + i)
						.relative(perp[0], sides[k][0])
						.relative(perp[1], sides[k][1]);
				level.setBlock(p, wools[k].defaultBlockState(), 2);
			}
		}
		// a glowing block straight ahead and one beam on the ground
		level.setBlock(anchor.relative(face, 16), Blocks.GLOWSTONE.defaultBlockState(), 2);
		for (int i = 0; i < 12; i++) {
			level.setBlock(new BlockPos(anchor.getX() + (face.getAxis() == Direction.Axis.X ? i * face.getStepX() : 0), floorY + 1,
					anchor.getZ() + (face.getAxis() == Direction.Axis.Z ? i * face.getStepZ() : 0)), block("orange_wool").defaultBlockState(), 2);
		}
	}

	private static Direction[] perpendicular(Direction face) {
		return switch (face.getAxis()) {
			case X -> new Direction[] {Direction.UP, Direction.SOUTH};
			case Y -> new Direction[] {Direction.EAST, Direction.SOUTH};
			case Z -> new Direction[] {Direction.UP, Direction.EAST};
		};
	}
}
