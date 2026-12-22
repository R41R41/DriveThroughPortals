package com.renderingportal.block;

import com.mojang.serialization.MapCodec;
import com.renderingportal.item.PortalLinkerItem;
import com.renderingportal.portal.PortalMath;
import com.renderingportal.registry.ModBlocks;
import com.renderingportal.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class PortalSurfaceBlock extends Block {
	//? if <26.1 {
	public static final MapCodec<PortalSurfaceBlock> CODEC = simpleCodec(PortalSurfaceBlock::new);
	//?}
	public static final EnumProperty<Direction> FACING = BlockStateProperties.FACING;
	public static final BooleanProperty LINKED = BooleanProperty.create("linked");

	public PortalSurfaceBlock(Properties settings) {
		super(settings);
		registerDefaultState(getStateDefinition().any()
				.setValue(FACING, Direction.NORTH)
				.setValue(LINKED, false));
	}

	//? if <26.1 {
	@Override
	protected MapCodec<? extends Block> codec() {
		return CODEC;
	}
	//?}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING).add(LINKED);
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
			BlockPos anchorPos = findAnchor(world, pos, state.getValue(FACING));
			if (anchorPos != null) {
				return PortalLinkerItem.linkPortal(world, anchorPos, player);
			}
		}
		return InteractionResult.TRY_WITH_EMPTY_HAND;
	}

	/**
	 * Finds the anchor block whose plate contains {@code pos}. Looks along the plate's axes only (at most
	 * the largest plate size away).
	 */
	public static BlockPos findAnchor(Level world, BlockPos pos, Direction facing) {
		Direction[] ups = facing.getAxis() == Direction.Axis.Y
				? new Direction[] {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST}
				: new Direction[] {Direction.UP};
		for (Direction up : ups) {
			Direction right = PortalMath.rightDirection(facing, up);
			for (int x = -(PortalMath.MAX_SIZE - 1); x < PortalMath.MAX_SIZE; x++) {
				for (int y = 0; y < PortalMath.MAX_SIZE; y++) {
					BlockPos candidate = pos.relative(right, -x).relative(up, -y);
					BlockState candidateState = world.getBlockState(candidate);
					if (candidateState.is(ModBlocks.PORTAL_BLOCK)
							&& candidateState.getValue(PortalBlock.FACING) == facing
							&& world.getBlockEntity(candidate) instanceof PortalBlockEntity portal
							&& portal.getUpDir() == PortalMath.upDirection(facing, up)
							&& PortalRegion.contains(candidate, facing, portal.getUpDir(), portal.getWidth(), portal.getHeight(), pos)) {
						return candidate;
					}
				}
			}
		}
		return null;
	}
}
