package com.renderingportal.client.view;

import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Whether Iris is installed and a shader pack is active. Done by reflection: Iris is never a dependency, and the
 * answer does not depend on which graphics backend is used.
 */
public final class ShaderPackState {
	private static boolean resolved;
	private static Object api;
	private static Method isShaderPackInUse;
	private static boolean loggedFailure;

	private ShaderPackState() {
	}

	public static boolean irisInstalled() {
		return FabricLoader.getInstance().isModLoaded("iris");
	}

	public static boolean shaderPackActive() {
		if (!irisInstalled()) {
			return false;
		}
		if (!resolved) {
			resolved = true;
			try {
				Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
				api = apiClass.getMethod("getInstance").invoke(null);
				isShaderPackInUse = apiClass.getMethod("isShaderPackInUse");
			} catch (ReflectiveOperationException | LinkageError e) {
				api = null;
				isShaderPackInUse = null;
				if (!loggedFailure) {
					loggedFailure = true;
					com.renderingportal.RenderingPortalMod.LOGGER.warn("Iris is installed but its API could not be read; treating shader packs as active: {}", e.toString());
				}
			}
		}
		if (api == null) {
			// Iris is there but unreadable: be careful and take the simple path.
			return true;
		}
		try {
			return (Boolean) isShaderPackInUse.invoke(api);
		} catch (ReflectiveOperationException | RuntimeException e) {
			return true;
		}
	}
}
