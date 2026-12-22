package com.renderingportal.registry;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.block.PortalBlockEntity;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.entity.BlockEntityType;

public final class ModBlockEntities {
	public static final BlockEntityType<PortalBlockEntity> PORTAL_BLOCK_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE,
			RenderingPortalMod.id("portal_block"),
			FabricBlockEntityTypeBuilder.create(PortalBlockEntity::new, ModBlocks.PORTAL_BLOCK).build());

	private ModBlockEntities() {
	}

	public static void register() {
	}
}
