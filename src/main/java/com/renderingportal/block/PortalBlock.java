package com.renderingportal.block;

import com.mojang.serialization.MapCodec;
import com.renderingportal.compat.Compat;
import com.renderingportal.item.PortalLinkerItem;
import com.renderingportal.portal.PortalLinks;
import com.renderingportal.portal.PortalMath;
import com.renderingportal.registry.ModBlocks;
import com.renderingportal.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * The anchor block of a portal. How it is placed:
 * <ul>
 * <li>The portal faces the face you click: click the side of a wall and the plate faces out of that wall;
 * click the top of a floor for a floor portal (plate faces up); click the underside of a ceiling for a
 * ceiling portal (faces down).</li>
 * <li>Sneak while placing to get a vertical portal that faces you instead (the old behavior).</li>
 * <li>The size is the one set with {@code /portalsize} (3x3 at first); resize an existing one with
 * {@code /portalsize <w> <h>} while looking at it.</li>
 * </ul>
 */
public final class PortalBlock extends BaseEntityBlock {
	//? if <26.1 {
	public static final MapCodec<PortalBlock> CODEC = simpleCodec(PortalBlock::new);
	//?}
	public static final EnumProperty<Direction> FACING = BlockStateProperties.FACING;
	public static final BooleanProperty LINKED = BooleanProperty.create("linked");
	private static final VoxelShape NORTH_SOUTH_OUTLINE = Block.box(0.0, 0.0, 7.5, 16.0, 16.0, 8.5);
	private static final VoxelShape EAST_WEST_OUTLINE = Block.box(7.5, 0.0, 0.0, 8.5, 16.0, 16.0);
	private static final VoxelShape UP_DOWN_OUTLINE = Block.box(0.0, 7.5, 0.0, 16.0, 8.5, 16.0);

	public PortalBlock(Properties settings) {
		super(settings);
		registerDefaultState(getStateDefinition().any()
				.setValue(FACING, Direction.NORTH)
				.setValue(LINKED, false));
	}

	//? if <26.1 {
	@Override
	protected MapCodec<? extends BaseEntityBlock> codec() {
		return CODEC;
	}
	//?}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING).add(LINKED);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext ctx) {
		Direction facing = ctx.getClickedFace();
		if (ctx.isSecondaryUseActive()) {
			facing = ctx.getHorizontalDirection().getOpposite();
		}
		return defaultBlockState().setValue(FACING, facing).setValue(LINKED, false);
	}

	@Override
	public RenderShape getRenderShape(BlockState state) {
		return RenderShape.MODEL;
	}

	@Override
	protected VoxelShape getCollisionShape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
		return Shapes.empty();
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
		return switch (state.getValue(FACING).getAxis()) {
			case X -> EAST_WEST_OUTLINE;
			case Y -> UP_DOWN_OUTLINE;
			case Z -> NORTH_SOUTH_OUTLINE;
		};
	}

	@Nullable
	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new PortalBlockEntity(pos, state);
	}

	@Override
	public void setPlacedBy(Level world, BlockPos pos, BlockState state, LivingEntity placer, ItemStack itemStack) {
		super.setPlacedBy(world, pos, state, placer, itemStack);
		if (!world.isClientSide() && world.getBlockEntity(pos) instanceof PortalBlockEntity portal) {
			if (state.getValue(FACING).getAxis() == Direction.Axis.Y && placer != null) {
				// Floor / ceiling: the plate's "up" is the way the placer looks.
				portal.setUpDir(placer.getDirection());
			}
			if (placer instanceof Player player) {
				int[] size = PortalSizes.get(player);
				portal.setSize(size[0], size[1]);
			}
			placeSurfaceBlocks(world, portal);
		}
	}

	@Override
	public BlockState playerWillDestroy(Level world, BlockPos pos, BlockState state, Player player) {
		if (!world.isClientSide() && world.getBlockEntity(pos) instanceof PortalBlockEntity portal) {
			PortalLinks.unlink(portal);
			removeSurfaceBlocks(world, portal);
		}
		return super.playerWillDestroy(world, pos, state, player);
	}

	@Override
	protected InteractionResult useItemOn(
			ItemStack stack,
			BlockState state,
			Level world,
			BlockPos pos,
			Player player,
			InteractionHand hand,
			BlockHitResult hit
	) {
		if (stack.is(ModItems.PORTAL_LINKER)) {
			return PortalLinkerItem.linkPortal(world, pos, player);
		}

		return InteractionResult.TRY_WITH_EMPTY_HAND;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level world, BlockPos pos, Player player, BlockHitResult hit) {
		if (!world.isClientSide() && world.getBlockEntity(pos) instanceof PortalBlockEntity portal) {
			Compat.overlayMessage(player, portal.describe());
			portal.sync((ServerLevel) world);
		}

		return InteractionResult.SUCCESS;
	}

	/** Fills the plate with surface blocks where there is air. */
	public static void placeSurfaceBlocks(Level world, PortalBlockEntity portal) {
		Direction facing = portal.getFacing();
		BlockState surfaceState = ModBlocks.PORTAL_SURFACE_BLOCK.defaultBlockState()
				.setValue(PortalSurfaceBlock.FACING, facing)
				.setValue(PortalSurfaceBlock.LINKED, portal.getLink().isPresent());
		for (BlockPos surfacePos : PortalRegion.positions(portal.getBlockPos(), facing, portal.getUpDir(), portal.getWidth(), portal.getHeight())) {
			if (surfacePos.equals(portal.getBlockPos())) {
				continue;
			}
			if (world.getBlockState(surfacePos).isAir()) {
				world.setBlock(surfacePos, surfaceState, Block.UPDATE_ALL);
			}
		}
	}

	/** Removes the surface blocks that belong to the plate (same facing only). */
	public static void removeSurfaceBlocks(Level world, PortalBlockEntity portal) {
		Direction facing = portal.getFacing();
		for (BlockPos surfacePos : PortalRegion.positions(portal.getBlockPos(), facing, portal.getUpDir(), portal.getWidth(), portal.getHeight())) {
			if (surfacePos.equals(portal.getBlockPos())) {
				continue;
			}
			BlockState surfaceState = world.getBlockState(surfacePos);
			if (surfaceState.is(ModBlocks.PORTAL_SURFACE_BLOCK) && surfaceState.getValue(PortalSurfaceBlock.FACING) == facing) {
				world.removeBlock(surfacePos, false);
			}
		}
	}

	/** Changes the size of an existing portal and keeps its partner's copy up to date. */
	public static void resize(ServerLevel world, PortalBlockEntity portal, int width, int height) {
		removeSurfaceBlocks(world, portal);
		portal.setSize(width, height);
		placeSurfaceBlocks(world, portal);
		portal.sync(world);
		PortalLinks.updatePartner(portal);
	}

	/** Sets the "linked" look of the anchor and its surface blocks. */
	public static void setLinkedState(Level world, BlockPos anchorPos, boolean linked) {
		if (!(world.getBlockEntity(anchorPos) instanceof PortalBlockEntity portal)) {
			return;
		}
		Direction facing = portal.getFacing();
		for (BlockPos pos : PortalRegion.positions(anchorPos, facing, portal.getUpDir(), portal.getWidth(), portal.getHeight())) {
			BlockState state = world.getBlockState(pos);
			if (pos.equals(anchorPos)) {
				if (state.is(ModBlocks.PORTAL_BLOCK) && state.getValue(LINKED) != linked) {
					world.setBlock(pos, state.setValue(LINKED, linked), Block.UPDATE_ALL);
				}
			} else if (state.is(ModBlocks.PORTAL_SURFACE_BLOCK)
					&& state.getValue(PortalSurfaceBlock.FACING) == facing
					&& state.getValue(PortalSurfaceBlock.LINKED) != linked) {
				world.setBlock(pos, state.setValue(PortalSurfaceBlock.LINKED, linked), Block.UPDATE_ALL);
			}
		}
	}


	/**
	 * Places a complete portal (anchor, block entity, surface blocks) from code. Used by commands and tests.
	 */
	public static PortalBlockEntity place(ServerLevel world, BlockPos anchor, Direction facing, Direction upDir, int width, int height) {
		world.setBlock(anchor, ModBlocks.PORTAL_BLOCK.defaultBlockState().setValue(FACING, facing).setValue(LINKED, false), Block.UPDATE_ALL);
		if (world.getBlockEntity(anchor) instanceof PortalBlockEntity portal) {
			portal.setUpDir(upDir);
			portal.setSize(width, height);
			placeSurfaceBlocks(world, portal);
			portal.sync(world);
			return portal;
		}
		return null;
	}
}
