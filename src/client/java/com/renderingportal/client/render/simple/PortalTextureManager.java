package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.renderingportal.RenderingPortalMod;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

/**
 * Portal id → vanilla {@link Identifier} のマッピングと、対応する
 * {@link PortalDynamicTexture} の登録/更新/削除を一元管理する。
 *
 * <p>{@code Identifier} は {@code renderingportalmod:portal/<uuid>} の形式。
 * {@link net.minecraft.client.renderer.rendertype.RenderTypes#entityTranslucent(Identifier)}
 * にこの Identifier を渡すと、portal target を描画する RenderLayer が得られる。
 *
 * <p>スレッド安全性：すべて render thread からのみ呼ぶ前提。
 */
public final class PortalTextureManager {
	private static final String NAMESPACE = RenderingPortalMod.MOD_ID;
	private static final String PATH_PREFIX = "portal/";

	private static final Map<UUID, Identifier> IDENTIFIERS = new HashMap<>();
	private static final Map<UUID, PortalDynamicTexture> TEXTURES = new HashMap<>();

	private PortalTextureManager() {
	}

	/**
	 * 指定 portal id 用の {@link Identifier} を返す。初回呼び出しで生成 + 登録。
	 */
	public static Identifier identifierFor(UUID portalId) {
		return IDENTIFIERS.computeIfAbsent(portalId, id -> {
			Identifier identifier = Identifier.fromNamespaceAndPath(NAMESPACE, PATH_PREFIX + id.toString().replace('-', '_'));
			PortalDynamicTexture tex = new PortalDynamicTexture();
			TEXTURES.put(id, tex);

			TextureManager mgr = Minecraft.getInstance().getTextureManager();
			mgr.register(identifier, tex);
			return identifier;
		});
	}

	/**
	 * Portal target の最新フレームを texture にバインド。
	 *
	 * @return texture が ready なら {@code true}
	 */
	public static boolean update(UUID portalId, GpuTexture texture, GpuTextureView view) {
		identifierFor(portalId);
		PortalDynamicTexture tex = TEXTURES.get(portalId);
		if (tex == null) {
			return false;
		}
		tex.bind(texture, view);
		return tex.isReady();
	}

	/**
	 * 指定 portal の texture が render-ready かどうか。
	 */
	public static boolean isReady(UUID portalId) {
		PortalDynamicTexture tex = TEXTURES.get(portalId);
		return tex != null && tex.isReady();
	}

	public static void remove(UUID portalId) {
		Identifier id = IDENTIFIERS.remove(portalId);
		PortalDynamicTexture tex = TEXTURES.remove(portalId);
		if (id != null) {
			Minecraft client = Minecraft.getInstance();
			if (client != null) {
				try {
					client.getTextureManager().release(id);
				} catch (Throwable ignored) {
				}
			}
		}
		if (tex != null) {
			tex.close();
		}
	}

	public static void clear() {
		for (UUID id : Map.copyOf(IDENTIFIERS).keySet()) {
			remove(id);
		}
	}

	public static int registeredCount() {
		return IDENTIFIERS.size();
	}
}
