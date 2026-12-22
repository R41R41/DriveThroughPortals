package com.renderingportal.compat;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * Thin layer for APIs that differ between Minecraft versions.
 * Branches are switched by Stonecutter conditions; the source is kept in the 1.21.11 form.
 */
public final class Compat {
	private Compat() {
	}

	/** Shows a message above the hotbar. */
	public static void overlayMessage(Player player, Component message) {
		//? if >=26.1 {
		/*player.sendOverlayMessage(message);
		*///?} else {
		player.displayClientMessage(message, true);
		//?}
	}
}
