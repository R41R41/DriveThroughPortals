package com.renderingportal.client.render;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.core.Direction;

public final class PortalBlockEntityRenderState extends BlockEntityRenderState {
	public Direction facing = Direction.NORTH;
	public boolean linked = false;
	public int width = 3;
	public int height = 3;
	@Nullable
	public UUID portalId = null;
}
