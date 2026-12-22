package com.renderingportal.registry;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.block.PortalBlock;
import com.renderingportal.block.PortalSurfaceBlock;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;

public final class ModBlocks {
	public static final ResourceKey<Block> PORTAL_BLOCK_KEY =
			ResourceKey.create(Registries.BLOCK, RenderingPortalMod.id("portal_block"));
	public static final ResourceKey<Item> PORTAL_BLOCK_ITEM_KEY =
			ResourceKey.create(Registries.ITEM, RenderingPortalMod.id("portal_block"));
	public static final ResourceKey<Block> PORTAL_SURFACE_BLOCK_KEY =
			ResourceKey.create(Registries.BLOCK, RenderingPortalMod.id("portal_surface_block"));

	public static final PortalBlock PORTAL_BLOCK = Registry.register(
			BuiltInRegistries.BLOCK,
			PORTAL_BLOCK_KEY,
			new PortalBlock(BlockBehaviour.Properties.of()
					.strength(1.5f)
					.noCollision()
					.noOcclusion()
					.setId(PORTAL_BLOCK_KEY)));

	public static final PortalSurfaceBlock PORTAL_SURFACE_BLOCK = Registry.register(
			BuiltInRegistries.BLOCK,
			PORTAL_SURFACE_BLOCK_KEY,
			new PortalSurfaceBlock(BlockBehaviour.Properties.of()
					.strength(0.3f)
					.noCollision()
					.noOcclusion()
					.noLootTable()
					.setId(PORTAL_SURFACE_BLOCK_KEY)));

	public static final BlockItem PORTAL_BLOCK_ITEM = Registry.register(
			BuiltInRegistries.ITEM,
			PORTAL_BLOCK_ITEM_KEY,
			new BlockItem(PORTAL_BLOCK, new Item.Properties().setId(PORTAL_BLOCK_ITEM_KEY)));

	private ModBlocks() {
	}

	public static void register() {
		ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(entries -> entries.accept(PORTAL_BLOCK_ITEM));
	}
}
