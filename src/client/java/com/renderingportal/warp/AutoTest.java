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
 * <p>Script lines: {@code wait <ticks>}, {@code view <first|third|front>}, {@code cmd <command without slash>},
 * {@code server <command>} (the same with all permissions, on the own computer only),
 * {@code sync} (waits until the server has done everything before it), {@code shot <name>} (saves
 * {@code <name>.png} next to the script), {@code look <yaw> <pitch>}, {@code push <x> <y> <z>} (speed of the own vehicle), {@code walk <ticks>} (forward, the script goes on meanwhile),
 * {@code arrive <name> <ticks> [log]} (at the next change of level: a line in the log and, without {@code log}, a picture for each tick; a number: each so many ticks),
 * {@code quit}. Lines starting
 * with {@code #} are comments.
 */
final class AutoTest {
	private static List<String> lines = new ArrayList<>();
	private static int index;
	private static int waitTicks;
	private static volatile boolean syncing;
	private static int sinceJoin;
	private static int walkTicks;
	private static Path folder;
	private static String arriveName;
	private static int arriveTicks;
	private static int arriveCount;
	private static int arrivePictures;
	private static Object arriveFrom;
	private static String lastScreen = "";

	private AutoTest() {
	}

	static void initFromProperty() {
		String path = System.getProperty("renderingportal.autotest");
		if (path == null || path.isBlank()) {
			return;
		}
		try {
			lines = Files.readAllLines(Path.of(path));
			folder = Path.of(path).toAbsolutePath().getParent();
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
		if (walkTicks > 0) {
			mc.options.keyUp.setDown(--walkTicks > 0);
		}
		watchArrival(mc);
		if (syncing) {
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
				case "server" -> {
					var server = mc.getSingleplayerServer();
					var id = mc.player.getUUID();
					server.execute(() -> {
						var source = server.getPlayerList().getPlayer(id).createCommandSourceStack()
								.withPermission(net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS);
						server.getCommands().performPrefixedCommand(source, arg);
					});
				}
				case "sync" -> {
					// a command goes through the network first: let the server tick a few times
					syncing = true;
					waitTicks = 3;
					serverTicks(mc.getSingleplayerServer(), 3);
				}
				case "shot" -> {
					RenderingPortalMod.LOGGER.info("AUTOTEST_SHOT {}", arg);
					save(mc, arg);
				}
				case "look" -> {
					String[] a = arg.split("\\s+");
					mc.player.setYRot(Float.parseFloat(a[0]));
					mc.player.setXRot(Float.parseFloat(a[1]));
				}
				case "push" -> {
					String[] a = arg.split("\\s+");
					mc.player.getRootVehicle().setDeltaMovement(Double.parseDouble(a[0]), Double.parseDouble(a[1]), Double.parseDouble(a[2]));
				}
				case "walk" -> walkTicks = Integer.parseInt(arg);
				case "arrive" -> {
					String[] a = arg.split("\\s+");
					arriveName = a[0];
					arriveTicks = Integer.parseInt(a[1]);
					arriveCount = 0;
					arrivePictures = a.length < 3 ? 1 : a[2].equals("log") ? 0 : Integer.parseInt(a[2]);
					arriveFrom = mc.level;
				}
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

	private static void serverTicks(net.minecraft.server.MinecraftServer server, int left) {
		int now = server.getTickCount();
		server.execute(() -> {
			if (left == 0) {
				syncing = false;
			} else {
				Thread.ofVirtual().start(() -> {
					while (server.isRunning() && server.getTickCount() == now) {
						Thread.yield();
					}
					serverTicks(server, left - 1);
				});
			}
		});
	}

	private static void watchArrival(Minecraft mc) {
		String screen = screen(mc);
		if (!screen.equals(lastScreen)) {
			RenderingPortalMod.LOGGER.info("AUTOTEST screen {} -> {}", lastScreen, screen);
			lastScreen = screen;
		}
		if (arriveName == null || mc.level == arriveFrom) {
			return;
		}
		var root = mc.player.getRootVehicle();
		RenderingPortalMod.LOGGER.info("AUTOTEST arrive {} {} screen={} pos={} v={} riding={} ground={} chunk={} bridge={}", arriveName, arriveCount, screen, root.position(),
				root.getDeltaMovement(), root != mc.player, root.onGround(), mc.level.getChunkSource().hasChunk(root.blockPosition().getX() >> 4, root.blockPosition().getZ() >> 4),
				com.renderingportal.client.view.PortalViewContext.bridgeState(mc));
		if (arrivePictures > 0 && arriveCount % arrivePictures == 0) {
			save(mc, arriveName + "_" + (arriveCount < 10 ? "0" : "") + arriveCount);
		}
		if (++arriveCount >= arriveTicks) {
			arriveName = null;
			arriveFrom = null;
		}
	}

	private static String screen(Minecraft mc) {
		//? if >=26.1 {
		/*var screen = mc.gui.screen();
		*///?} else {
		var screen = mc.screen;
		//?}
		return screen == null ? "none" : screen.getClass().getSimpleName();
	}

	private static void save(Minecraft mc, String name) {
		//? if >=26.1 {
		/*var target = mc.gameRenderer.mainRenderTarget();
		*///?} else {
		var target = mc.getMainRenderTarget();
		//?}
		net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
			try (var img = image) {
				img.writeToFile(folder.resolve(name + ".png"));
			} catch (IOException e) {
				RenderingPortalMod.LOGGER.warn("AUTOTEST could not save {}", name, e);
			}
		});
	}
}
