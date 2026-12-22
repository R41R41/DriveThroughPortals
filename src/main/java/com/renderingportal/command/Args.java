package com.renderingportal.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;

/**
 * Command argument types. Minecraft 26.x only accepts its own serializable wrappers in {@code Commands.argument},
 * so the factories differ by version; reading the values back works the same on both.
 */
final class Args {
	private Args() {
	}

	static ArgumentType<Integer> integer() {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.IntegerArgument.integer();
		*///?} else {
		return IntegerArgumentType.integer();
		//?}
	}

	static ArgumentType<Integer> integer(int min, int max) {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.IntegerArgument.integer(min, max);
		*///?} else {
		return IntegerArgumentType.integer(min, max);
		//?}
	}

	static ArgumentType<Double> doubleArg(double min, double max) {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.DoubleArgument.doubleArg(min, max);
		*///?} else {
		return DoubleArgumentType.doubleArg(min, max);
		//?}
	}

	static ArgumentType<String> word() {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.StringArgument.word();
		*///?} else {
		return StringArgumentType.word();
		//?}
	}

	static ArgumentType<String> greedy() {
		//? if >=26.1 {
		/*return net.minecraft.commands.arguments.StringArgument.greedyString();
		*///?} else {
		return StringArgumentType.greedyString();
		//?}
	}
}
