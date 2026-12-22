package com.renderingportal;

import com.renderingportal.registry.ModBlockEntities;
import com.renderingportal.registry.ModBlocks;
import com.renderingportal.registry.ModItems;
import com.renderingportal.command.PortalCommands;
import com.renderingportal.portal.PortalWarpManager;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RenderingPortalMod implements ModInitializer {
	public static final String MOD_ID = "renderingportalmod";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		ModBlocks.register();
		ModItems.register();
		ModBlockEntities.register();
		PortalWarpManager.register();
		PortalCommands.register();

		LOGGER.info("RenderingPortalMod initialized");
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
