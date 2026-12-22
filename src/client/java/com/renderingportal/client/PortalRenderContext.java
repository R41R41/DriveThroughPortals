package com.renderingportal.client;

import com.renderingportal.portal.PortalData;
import com.renderingportal.portal.PortalTransform;
import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.world.phys.Vec3;

public final class PortalRenderContext {
	private static final Deque<PortalData> PORTAL_STACK = new ArrayDeque<>();
	/**
	 * v0.10.0-pre1: 再帰描画の最大深さ。 portal A → 自身 (mirror) → 自身 → ... の
	 * 「向き合う 2 portal」 paradigm では maxDepth で打ち切る。 ライさん pre41
	 * 完了時の確認で 4 段。 visualy 十分 + GPU コスト合理的。
	 */
	private static int maxLayer = 4;

	private PortalRenderContext() {
	}

	public static void push(PortalData portal) {
		PORTAL_STACK.addLast(portal);
	}

	public static void pop() {
		if (!PORTAL_STACK.isEmpty()) {
			PORTAL_STACK.removeLast();
		}
	}

	public static int layer() {
		return PORTAL_STACK.size();
	}

	public static boolean isRenderingPortal() {
		return !PORTAL_STACK.isEmpty();
	}

	public static boolean canRenderMore() {
		return layer() < maxLayer;
	}

	/**
	 * v0.10.0-pre1: 再帰描画用の最大深さ getter。 {@link com.renderingportal.client.render.PortalRenderer#renderPortalRecursive}
	 * の打ち切り判定に使う。
	 */
	public static int maxLayer() {
		return maxLayer;
	}

	public static void setMaxLayer(int maxLayer) {
		PortalRenderContext.maxLayer = Math.max(0, maxLayer);
	}

	public static Vec3 transformCameraPos(Vec3 originalPos, PortalData linkedDestination) {
		Vec3 pos = originalPos;
		for (PortalData portal : PORTAL_STACK) {
			pos = PortalTransform.transformPoint(portal, linkedDestination, pos);
		}
		return pos;
	}
}
