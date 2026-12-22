package com.renderingportal.client.view;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
//? if >=26.1 {
/*import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
*///?} else {
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
//?}
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.network.chat.Component;

/**
 * Client-side tuning of the portal views while the game runs (nothing reaches the server):
 * {@code /portalview distance <chunks>}, {@code panes <n>}, {@code scale <0.25..1>}, {@code range <blocks>}, {@code on|off}.
 * The defaults come from {@link PortalViewSettings}; this is for trying values out and for the evidence runs.
 */
final class PortalViewClientCommands {
	private PortalViewClientCommands() {
	}

	static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(lit("portalview")
				.then(lit("distance").then(arg("chunks", IntegerArgumentType.integer(2, 32)).executes(ctx -> {
					PortalViewSettings.setDistance(IntegerArgumentType.getInteger(ctx, "chunks"));
					return done(ctx.getSource());
				})))
				.then(lit("panes").then(arg("n", IntegerArgumentType.integer(0, 8)).executes(ctx -> {
					PortalViewSettings.setPanes(IntegerArgumentType.getInteger(ctx, "n"));
					return done(ctx.getSource());
				})))
				.then(lit("range").then(arg("blocks", IntegerArgumentType.integer(8, 512)).executes(ctx -> {
					PortalViewSettings.setRange(IntegerArgumentType.getInteger(ctx, "blocks"));
					return done(ctx.getSource());
				})))
				.then(lit("scale").then(arg("factor", DoubleArgumentType.doubleArg(0.25, 1.0)).executes(ctx -> {
					PortalViewSettings.setScale((float) DoubleArgumentType.getDouble(ctx, "factor"));
					return done(ctx.getSource());
				})))
				.then(lit("on").executes(ctx -> {
					PortalViewSettings.setEnabled(true);
					return done(ctx.getSource());
				}))
				.then(lit("off").executes(ctx -> {
					PortalViewSettings.setEnabled(false);
					return done(ctx.getSource());
				}))));
	}

	private static com.mojang.brigadier.builder.LiteralArgumentBuilder<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> lit(String name) {
		//? if >=26.1 {
		/*return ClientCommands.literal(name);
		*///?} else {
		return ClientCommandManager.literal(name);
		//?}
	}

	private static <T> com.mojang.brigadier.builder.RequiredArgumentBuilder<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource, T> arg(String name, com.mojang.brigadier.arguments.ArgumentType<T> type) {
		//? if >=26.1 {
		/*return ClientCommands.argument(name, type);
		*///?} else {
		return ClientCommandManager.argument(name, type);
		//?}
	}

	private static int done(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
		source.sendFeedback(Component.literal("portal view: distance " + PortalViewSettings.distance() + " chunks, panes " + PortalViewSettings.panes()
				+ ", range " + PortalViewSettings.range() + ", scale " + PortalViewSettings.scale() + ", " + (PortalViewSettings.enabled() ? "on" : "off")));
		return 1;
	}
}
