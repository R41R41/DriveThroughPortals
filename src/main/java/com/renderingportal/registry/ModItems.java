package com.renderingportal.registry;

import com.renderingportal.RenderingPortalMod;
import com.renderingportal.item.PortalLinkerItem;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;

public final class ModItems {
	public static final ResourceKey<Item> PORTAL_LINKER_KEY =
			ResourceKey.create(Registries.ITEM, RenderingPortalMod.id("portal_linker"));

	public static final PortalLinkerItem PORTAL_LINKER = Registry.register(
			BuiltInRegistries.ITEM,
			PORTAL_LINKER_KEY,
			new PortalLinkerItem(new Item.Properties().stacksTo(1).setId(PORTAL_LINKER_KEY)));

	private ModItems() {
	}

	public static void register() {
		ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(entries -> entries.accept(PORTAL_LINKER));
	}
}
