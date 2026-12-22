package com.renderingportal.block;

import com.renderingportal.portal.PortalMath;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * The blocks that one portal plate covers. The anchor block (with the block entity) is the origin.
 * Along the "right" axis the plate spans {@link PortalMath#minIndex} .. {@link PortalMath#maxIndex}
 * blocks around the anchor, along "up" it spans 0 .. height-1.
 */
public final class PortalRegion {
	private PortalRegion() {
	}

	/** All block positions of the plate, including the anchor itself. */
	public static List<BlockPos> positions(BlockPos anchor, Direction facing, Direction upDir, int width, int height) {
		Direction up = PortalMath.upDirection(facing, upDir);
		Direction right = PortalMath.rightDirection(facing, upDir);
		List<BlockPos> list = new ArrayList<>(width * height);
		for (int x = PortalMath.minIndex(width); x <= PortalMath.maxIndex(width); x++) {
			for (int y = 0; y < height; y++) {
				list.add(anchor.relative(right, x).relative(up, y));
			}
		}
		return list;
	}

	/** True when {@code pos} is inside the plate of the given portal. */
	public static boolean contains(BlockPos anchor, Direction facing, Direction upDir, int width, int height, BlockPos pos) {
		Direction up = PortalMath.upDirection(facing, upDir);
		Direction right = PortalMath.rightDirection(facing, upDir);
		BlockPos d = pos.subtract(anchor);
		int x = d.getX() * right.getStepX() + d.getY() * right.getStepY() + d.getZ() * right.getStepZ();
		int y = d.getX() * up.getStepX() + d.getY() * up.getStepY() + d.getZ() * up.getStepZ();
		int normal = d.getX() * facing.getStepX() + d.getY() * facing.getStepY() + d.getZ() * facing.getStepZ();
		return normal == 0 && x >= PortalMath.minIndex(width) && x <= PortalMath.maxIndex(width) && y >= 0 && y < height;
	}
}
