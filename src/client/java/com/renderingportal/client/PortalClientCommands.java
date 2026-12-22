package com.renderingportal.client;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.renderingportal.client.render.PortalRenderer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;

/**
 * v0.10.0-pre3: Portal mod 設定の chat command。 Minecraft を再起動せずに
 * 動的に flag/数値を切り替えるための test/debug 用コマンド群。
 *
 * <h2>登録コマンド</h2>
 * <ul>
 * <li>{@code /portalmod status} — 現在の設定値を表示</li>
 * <li>{@code /portalmod recurse on|off|toggle} — 再帰描画 flag</li>
 * <li>{@code /portalmod budget <int>} — frame normal render budget</li>
 * <li>{@code /portalmod maxlayer <int>} — 再帰描画の最大深さ</li>
 * <li>{@code /portalmod ringclear on|off|toggle} — inverted ring depth reset
 * を有効化 (= 子 polygon area 外 leak 防止)。 pre9 で polygon mask shader 流用版
 * に修正したため default ON。 regression 切り分け時は off にして pre6 互換動作
 * (= leak あり再帰描画動作) と比較可能。</li>
 * <li>{@code /portalmod ringdebug on|off|toggle} — inverted ring の area を
 * 視覚的に debug する (= color write on で黒の ring を画面に描画)。 default off。
 * leak の root cause 切り分け用 (pre12 で導入)。</li>
 * <li>{@code /portalmod ringinset <ratio>} — inverted ring の inner hole を
 * child polygon area より中心方向に inset する比率 (0.0〜0.05)。 sliver leak
 * 回避用 (pre14 で導入)。 default 0.005 (= 0.5%)。</li>
 * <li>{@code /portalmod depthmask on|off|toggle} — Plan Z* depth mask clear
 * を有効化 (= polygon mask written area の外を 0 reset)。 default ON。 off で
 * pre15 互換 (= leak ありの recursive rendering) と比較可能。</li>
 * </ul>
 *
 * <p>
 * Fabric の client-side command (= {@link ClientCommandRegistrationCallback})
 * で登録するため、 server に届かず client 単独で動作する (= integrated server
 * 不要、 multiplayer でも動く)。
 */
public final class PortalClientCommands {
	private PortalClientCommands() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(ClientCommandManager.literal("portalmod")
					.then(ClientCommandManager.literal("status")
							.executes(ctx -> showStatus(ctx.getSource())))
					.then(ClientCommandManager.literal("recurse")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setRecurse(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setRecurse(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setRecurse(ctx.getSource(),
											!PortalRenderer.RECURSIVE_DRAW_ENABLED))))
					.then(ClientCommandManager.literal("budget")
							.then(ClientCommandManager.argument("value", IntegerArgumentType.integer(0, 64))
									.executes(ctx -> setBudget(ctx.getSource(),
											IntegerArgumentType.getInteger(ctx, "value")))))
					.then(ClientCommandManager.literal("maxlayer")
							.then(ClientCommandManager.argument("value", IntegerArgumentType.integer(0, 16))
									.executes(ctx -> setMaxLayer(ctx.getSource(),
											IntegerArgumentType.getInteger(ctx, "value")))))
					.then(ClientCommandManager.literal("ringclear")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setRingClear(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setRingClear(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setRingClear(ctx.getSource(),
											!PortalRenderer.INVERTED_RING_CLEAR_ENABLED))))
					.then(ClientCommandManager.literal("ringdebug")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setRingDebug(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setRingDebug(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setRingDebug(ctx.getSource(),
											!PortalRenderer.INVERTED_RING_DEBUG_VISUALIZE))))
					.then(ClientCommandManager.literal("ringinset")
							.then(ClientCommandManager.argument("ratio", DoubleArgumentType.doubleArg(0.0, 0.05))
									.executes(ctx -> setRingInset(ctx.getSource(),
											DoubleArgumentType.getDouble(ctx, "ratio")))))
					.then(ClientCommandManager.literal("depthmask")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setDepthMask(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setDepthMask(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setDepthMask(ctx.getSource(),
											!PortalRenderer.DEPTH_MASK_CLEAR_ENABLED))))
					.then(ClientCommandManager.literal("depthmaskdebug")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setDepthMaskDebug(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setDepthMaskDebug(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setDepthMaskDebug(ctx.getSource(),
											!PortalRenderer.DEPTH_MASK_DEBUG_VIZ))))
					.then(ClientCommandManager.literal("rtcomposite")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setRtComposite(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setRtComposite(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setRtComposite(ctx.getSource(),
											!PortalRenderer.RT_COMPOSITE_ENABLED))))
					.then(ClientCommandManager.literal("blockmesh")
							.then(ClientCommandManager.literal("on")
									.executes(ctx -> setBlockMeshForceOn(ctx.getSource(), true)))
							.then(ClientCommandManager.literal("off")
									.executes(ctx -> setBlockMeshForceOn(ctx.getSource(), false)))
							.then(ClientCommandManager.literal("toggle")
									.executes(ctx -> setBlockMeshForceOn(ctx.getSource(),
											!PortalRenderer.BLOCK_ENTITY_RENDERER_FORCE_ON)))));
		});
	}

	private static int showStatus(FabricClientCommandSource src) {
		src.sendFeedback(Component.literal(String.format(
				"[portalmod] recurse=%s  budget=%d  maxlayer=%d  ringclear=%s  ringdebug=%s  ringinset=%.4f  depthmask=%s  depthmaskdebug=%s  rtcomposite=%s  blockmesh=%s(force=%s)",
				PortalRenderer.RECURSIVE_DRAW_ENABLED ? "on" : "off",
				PortalRenderer.FRAME_NORMAL_RENDER_BUDGET,
				PortalRenderContext.maxLayer(),
				PortalRenderer.INVERTED_RING_CLEAR_ENABLED ? "on" : "off",
				PortalRenderer.INVERTED_RING_DEBUG_VISUALIZE ? "on" : "off",
				PortalRenderer.INVERTED_RING_INNER_INSET_RATIO,
				PortalRenderer.DEPTH_MASK_CLEAR_ENABLED ? "on" : "off",
				PortalRenderer.DEPTH_MASK_DEBUG_VIZ ? "on" : "off",
				PortalRenderer.RT_COMPOSITE_ENABLED ? "on" : "off",
				PortalRenderer.shouldRenderPortalBlockMesh() ? "on" : "off",
				PortalRenderer.BLOCK_ENTITY_RENDERER_FORCE_ON ? "on" : "off")));
		return 1;
	}

	private static int setRtComposite(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.RT_COMPOSITE_ENABLED = enabled;
		src.sendFeedback(Component.literal(
				"[portalmod] rtcomposite = " + (enabled ? "ON (= portal world → RT)" : "off (= K-δ paradigm)")));
		return 1;
	}

	private static int setBlockMeshForceOn(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.BLOCK_ENTITY_RENDERER_FORCE_ON = enabled;
		boolean effective = PortalRenderer.shouldRenderPortalBlockMesh();
		src.sendFeedback(Component.literal(String.format(
				"[portalmod] blockmesh force = %s  (effective = %s)",
				enabled ? "ON (= phase 1 動作 force, A/B test)" : "off (= follow rtcomposite)",
				effective ? "ON" : "off")));
		return 1;
	}

	private static int setDepthMask(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.DEPTH_MASK_CLEAR_ENABLED = enabled;
		src.sendFeedback(Component.literal(
				"[portalmod] depthmask = " + (enabled ? "ON" : "off")));
		return 1;
	}

	private static int setDepthMaskDebug(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.DEPTH_MASK_DEBUG_VIZ = enabled;
		src.sendFeedback(Component.literal(
				"[portalmod] depthmaskdebug = " + (enabled ? "ON (= viz mode)" : "off (= production mode)")));
		return 1;
	}

	private static int setRingInset(FabricClientCommandSource src, double ratio) {
		PortalRenderer.INVERTED_RING_INNER_INSET_RATIO = ratio;
		src.sendFeedback(Component.literal(
				String.format("[portalmod] ringinset = %.4f (= %.2f%%)", ratio, ratio * 100.0)));
		return 1;
	}

	private static int setRingClear(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.INVERTED_RING_CLEAR_ENABLED = enabled;
		src.sendFeedback(Component.literal(
				"[portalmod] ringclear = " + (enabled ? "ON" : "off")));
		return 1;
	}

	private static int setRingDebug(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.INVERTED_RING_DEBUG_VISUALIZE = enabled;
		src.sendFeedback(Component.literal(
				"[portalmod] ringdebug = " + (enabled ? "ON" : "off")));
		return 1;
	}

	private static int setRecurse(FabricClientCommandSource src, boolean enabled) {
		PortalRenderer.RECURSIVE_DRAW_ENABLED = enabled;
		src.sendFeedback(Component.literal(
				"[portalmod] recurse = " + (enabled ? "ON" : "off")));
		return 1;
	}

	private static int setBudget(FabricClientCommandSource src, int value) {
		PortalRenderer.FRAME_NORMAL_RENDER_BUDGET = value;
		src.sendFeedback(Component.literal("[portalmod] budget = " + value));
		return 1;
	}

	private static int setMaxLayer(FabricClientCommandSource src, int value) {
		PortalRenderContext.setMaxLayer(value);
		src.sendFeedback(Component.literal("[portalmod] maxlayer = " + value));
		return 1;
	}
}
