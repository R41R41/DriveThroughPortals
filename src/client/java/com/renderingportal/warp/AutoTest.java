package com.renderingportal.warp;

import com.renderingportal.RenderingPortalMod;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

/**
 * Development aid: runs a script after joining a world, so portal tests need no hands. Only active with
 * {@code -Drenderingportal.autotest=<script file>}.
 *
 * <p>Script lines: {@code wait <ticks>}, {@code view <first|third|front>}, {@code cmd <command without slash>}, {@code shot <name>} (logs
 * {@code AUTOTEST_SHOT <name>}; an outside tool takes the picture), {@code quit}. Lines starting with
 * {@code #} are comments.
 */
final class AutoTest {
	private static List<String> lines = new ArrayList<>();
	private static int index;
	private static int waitTicks;
	private static int sinceJoin;

	private AutoTest() {
	}

	static void initFromProperty() {
		String path = System.getProperty("renderingportal.autotest");
		if (path == null || path.isBlank()) {
			return;
		}
		try {
			lines = Files.readAllLines(Path.of(path));
		} catch (IOException e) {
			RenderingPortalMod.LOGGER.error("AUTOTEST could not read {}", path, e);
			return;
		}
		RenderingPortalMod.LOGGER.info("AUTOTEST script loaded: {} lines", lines.size());
		ClientTickEvents.END_CLIENT_TICK.register(AutoTest::tick);
	}

	private static void tick(Minecraft mc) {
		if (mc.player == null || mc.level == null) {
			sinceJoin = 0;
			return;
		}
		if (++sinceJoin < 100) {
			return;
		}
		if (waitTicks > 0) {
			waitTicks--;
			return;
		}
		while (index < lines.size()) {
			String line = lines.get(index++).trim();
			if (line.isEmpty() || line.startsWith("#")) {
				continue;
			}
			String[] parts = line.split("\\s+", 2);
			String arg = parts.length > 1 ? parts[1] : "";
			switch (parts[0]) {
				case "wait" -> waitTicks = Integer.parseInt(arg);
				case "cmd" -> {
					RenderingPortalMod.LOGGER.info("AUTOTEST cmd {}", arg);
					mc.player.connection.sendCommand(arg);
				}
				case "shot" -> RenderingPortalMod.LOGGER.info("AUTOTEST_SHOT {}", arg);
				case "view" -> mc.options.setCameraType(switch (arg) {
					case "first" -> net.minecraft.client.CameraType.FIRST_PERSON;
					case "front" -> net.minecraft.client.CameraType.THIRD_PERSON_FRONT;
					default -> net.minecraft.client.CameraType.THIRD_PERSON_BACK;
				});
				case "quit" -> {
					RenderingPortalMod.LOGGER.info("AUTOTEST quit");
					mc.stop();
				}
				default -> RenderingPortalMod.LOGGER.warn("AUTOTEST unknown line: {}", line);
			}
			if (waitTicks > 0) {
				return;
			}
		}
	}
}
