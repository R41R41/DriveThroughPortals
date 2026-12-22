package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.render.PortalCamera;
import com.renderingportal.client.render.PortalRenderTarget;
import com.renderingportal.client.render.WorldRendererArgsCache;
import com.renderingportal.mixin.client.WorldRendererAccessor;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;

/**
 * Portal target に entity を描画する renderer（v0.9.7-pre1 foundation）。
 *
 * <h2>戦略</h2>
 * vanilla 1.21.11 の entity 描画 architecture は queue + dispatcher 方式:
 * <ol>
 *   <li>{@link EntityRenderDispatcher#submit(EntityRenderState, CameraRenderState, double, double, double, PoseStack, net.minecraft.client.renderer.SubmitNodeCollector)}
 *       で各 entity を {@code OrderedRenderCommandQueue} に submit。</li>
 *   <li>{@link FeatureRenderDispatcher#renderAllFeatures()} で queue を flush し、 各 sub-renderer
 *       （model / fire / label / leash / item / ...）が
 *       {@link MultiBufferSource.BufferSource} に batched 書き込み。</li>
 *   <li>{@code immediate.draw()} で各 RenderLayer ごとに RenderPass を作って
 *       framebuffer に flush。</li>
 * </ol>
 *
 * <p>portal target に書き込むため、 vanilla {@code RenderLayer.draw} の中で
 * 参照される {@link RenderSystem#outputColorTextureOverride} /
 * {@link RenderSystem#outputDepthTextureOverride} を一時的に portal target の
 * {@link GpuTextureView} に切り替える。 vanilla の {@code RenderLayer.draw} は:
 * <pre>
 *   GpuTextureView color = RenderSystem.outputColorTextureOverride != null
 *       ? RenderSystem.outputColorTextureOverride
 *       : framebuffer.getColorAttachmentView();
 * </pre>
 * となっているので、 override を立てるだけで vanilla 全 entity 描画が portal target
 * に書き込まれる（pipeline / shader を fork しなくてよい）。
 *
 * <h2>entity iteration</h2>
 * 当初 (v0.9.7-pre1) は vanilla の {@code worldRenderState.entityRenderStates} を
 * borrow したが、 vanilla の {@code fillEntityRenderStates} は<strong>本世界 camera の
 * frustum で cull 済み</strong>のため、 「本世界からは見えないが portal 越しには
 * 見えるはず」の entity が漏れた（角度・距離で消える問題）。
 *
 * <p>v0.9.7-pre1.1 から自前で {@link ClientLevel#entitiesForRendering()} を iterate して
 * 仮想カメラから半径 {@link #ENTITY_RENDER_DIST} 以内の entity を全部 render する。
 * frustum culling は v0.9.7-pre3 で追加予定。
 *
 * <p>同 frame で vanilla も {@code getAndUpdateRenderState} を呼んでいるので、
 * portal の呼び出しは 2 回目になる。 同じ {@code tickProgress} を渡せば結果は同じ
 * （entity の age / pos 等は entity 側に保存されており、 state はその snapshot）。
 * CPU コストが少し増えるだけで visual は同期する。
 *
 * <p>{@code entityRenderDispatcher} (= {@link FeatureRenderDispatcher}) は{@link WorldRendererAccessor}
 * で借用する。 portal frame は vanilla の entity 描画より<strong>前</strong>に実行される
 * （PortalBlockEntityRenderer は terrain pass の中で呼ばれる）ので、 dispatcher の
 * queue は空。 portal が submit → flush しても vanilla 後続と干渉しない。
 *
 * <h2>仮想カメラ姿勢の渡し方</h2>
 * vanilla {@code WorldRenderer.render} は {@code Matrix4fStack modelViewStack} に
 * camera の rotateX(pitch) → rotateY(yaw+180) を積んでから entity を render する。
 * portal でも同じ chain を modelViewStack に push してから {@link FeatureRenderDispatcher#renderAllFeatures()}
 * を呼ぶ。 entity 内部の matrix transformation はこの上に積まれるので、 仮想カメラから見た
 * 正しい view が得られる。
 *
 * <h2>進捗と挙動の補足</h2>
 * <ul>
 *   <li>pre1 (foundation): framebuffer override + matrix setup + entity iteration。</li>
 *   <li>pre1.1: vanilla の {@code worldRenderState.entityRenderStates} を使うのを止め、
 *       {@code world.getEntities()} を直接 iterate して距離 cull に切替。</li>
 *   <li>pre3: cone-based frustum culling。</li>
 *   <li>pre4: nameplate を仮想カメラ基準で再判定して {@code state.displayName} 等を override。</li>
 *   <li>pre5: 落ちアイテム / projectile は generic entity render で自動対応（特殊コード不要）。</li>
 *   <li>pre6: 自分自身（{@code client.cameraEntity} と {@code client.player}）も描画する。
 *       vanilla の {@code WorldRenderer.shouldRenderEntity} は first-person view で self を
 *       skip するが、 portal は {@link EntityRenderDispatcher#submit} を直接呼ぶためその skip を
 *       bypass する。 self は frustum cull の対象外（仮想カメラの後方に来ることが多い）。</li>
 * </ul>
 */
public final class PortalEntityRenderer {

	/**
	 * 仮想カメラから {@code this} 距離以内の entity だけ portal target に描画する。
	 * {@link SimplePortalChunkBatcher#RADIUS}（block 単位 32）と整合させて 64 block
	 * （= 32 + 32 マージン）。 これより遠い entity は portal 越しでもほぼ点にしかならず、
	 * かつ block も描画されないので意味がない。
	 */
	private static final double ENTITY_RENDER_DIST = 64.0;
	private static final double ENTITY_RENDER_DIST_SQ = ENTITY_RENDER_DIST * ENTITY_RENDER_DIST;

	/**
	 * 仮想カメラの forward 方向と (entity - cameraPos) を正規化した dot product が
	 * この値より小さい entity は「視野後方」として skip する（pre3: cone culling）。
	 * {@link SimplePortalChunkBatcher} と同じ方式・同じ閾値（{@code -0.3} ≈ 252°）。
	 *
	 * <p>厳密な frustum 面-による cull ではなく cone-based の近似だが、
	 * Minecraft FOV 70° に対して十分な余白を持って前方半球以上を残すので
	 * 視野境界の entity を消さない。
	 *
	 * <p>近接 entity（仮想カメラから {@link #CONE_NEAR_RADIUS} 以内）は
	 * 安全側で常に描画する（FOV 端で切れる回避）。
	 */
	private static final double FRUSTUM_DOT_THRESHOLD = -0.3;
	private static final double CONE_NEAR_RADIUS = 4.0;
	private static final double CONE_NEAR_RADIUS_SQ = CONE_NEAR_RADIUS * CONE_NEAR_RADIUS;

	/**
	 * vanilla {@code EntityRenderer.getAndUpdateRenderState} は本世界 camera からの
	 * 距離が {@code 4096.0} (= 64 block) 以内の entity だけ {@code state.displayName}
	 * をセットする。 portal 越しに見えるが本世界 camera からは 64+ block 離れている
	 * entity の nameplate を出すために、 portal 用に同じ閾値で再判定して上書きする。
	 *
	 * <p>vanilla と一致させるため {@code 4096.0} のまま。
	 */
	private static final double ENTITY_LABEL_DIST_SQ = 4096.0;

	/** HUD 用：直近 frame で render を試みた entity 数。 */
	private static volatile int lastSubmitted = 0;
	/** HUD 用：直近 frame で世界をスキャンした entity 数（cull 前）。 */
	private static volatile int lastScanned = 0;
	/** HUD 用：直近 frame で距離 cull した entity 数。 */
	private static volatile int lastCulledDist = 0;
	/** HUD 用：直近 frame で frustum (cone) cull した entity 数。 */
	private static volatile int lastCulledFrust = 0;
	/** HUD 用：直近 frame で entity render が成功したか。 */
	private static volatile boolean lastOk = false;
	/** HUD 用：直近 frame の失敗理由 / "ok"。 */
	private static volatile String lastReason = "init";

	/** 診断ログの throttling。 */
	private static volatile long lastDiagLogNanos = 0L;
	private static final long DIAG_LOG_INTERVAL_NANOS = 2_000_000_000L;

	private PortalEntityRenderer() {
	}

	public static int lastSubmitted() {
		return lastSubmitted;
	}

	public static int lastScanned() {
		return lastScanned;
	}

	public static int lastCulledDist() {
		return lastCulledDist;
	}

	public static int lastCulledFrust() {
		return lastCulledFrust;
	}

	public static boolean lastOk() {
		return lastOk;
	}

	public static String lastReason() {
		return lastReason;
	}

	/**
	 * portal target に世界中の entity を仮想カメラから描画する。
	 *
	 * <p>呼び出し側 ({@link SimplePortalWorldRenderer#renderSolidBlocks}) は
	 * block 描画完了後にこのメソッドを呼ぶ。 entity は block より手前にいる場合のみ
	 * 見える（vanilla の depth test で隠れる）。
	 */
	public static void render(
			ClientLevel world,
			PortalCamera virtualCamera,
			PortalRenderTarget target) {
		if (world == null || virtualCamera == null || target == null) {
			lastOk = false;
			lastReason = "null-arg";
			return;
		}
		if (!target.isReady()) {
			lastOk = false;
			lastReason = "target-not-ready";
			return;
		}
		Minecraft client = Minecraft.getInstance();
		LevelRenderer wr = client.levelRenderer;
		if (wr == null) {
			lastOk = false;
			lastReason = "no-world-renderer";
			return;
		}
		WorldRendererAccessor accessor = (WorldRendererAccessor) wr;
		LevelRenderState worldState = accessor.renderingportalmod$getWorldRenderState();
		FeatureRenderDispatcher dispatcher = accessor.renderingportalmod$getEntityRenderDispatcher();
		if (worldState == null || dispatcher == null) {
			lastOk = false;
			lastReason = "borrow-failed";
			return;
		}
		EntityRenderDispatcher manager = client.getEntityRenderDispatcher();
		RenderBuffers bufferBuilders = client.renderBuffers();
		if (manager == null || bufferBuilders == null) {
			lastOk = false;
			lastReason = "no-managers";
			return;
		}
		MultiBufferSource.BufferSource immediate = bufferBuilders.bufferSource();
		if (immediate == null) {
			lastOk = false;
			lastReason = "no-immediate";
			return;
		}
		DeltaTracker tickCounter = WorldRendererArgsCache.tickCounter();
		if (tickCounter == null) {
			lastOk = false;
			lastReason = "no-tick-counter";
			return;
		}
		float tickProgress = tickCounter.getGameTimeDeltaPartialTick(false);

		// 仮想カメラ用 CameraRenderState を構築。 vanilla state を copy して
		// pos / blockPos / orientation だけ仮想カメラ向けに差し替える。
		CameraRenderState virtualCamState = makeVirtualCameraState(worldState.cameraRenderState, virtualCamera);

		Matrix4fStack modelViewStack = RenderSystem.getModelViewStack();
		modelViewStack.pushMatrix();

		// v0.9.11-pre23 (Plan G): pre20 paradigm に戻す。 main fb depth を直接
		// 0.0 → polygon 1.0 で書いて portal world LESS test → 描画後に AABB の
		// main fb depth を MAIN_FB_BACKUP から復元、 という流れ。
		// entity 描画は main fb の depth/color attachment をそのまま使えば良いので、
		// outputColorTextureOverride / outputDepthTextureOverride を一切触らない
		// (= vanilla RenderLayer.draw のデフォルト挙動 = Iris ON なら override-color
		// に書く + main fb depth で LESS test、 Iris OFF なら main fb 直結)。
		//
		// pre21 で導入した「entity 描画中だけ outputDepthTextureOverride を専用
		// depth に向ける」 処理 + pre22 で導入した「outputColorTextureOverride を
		// 一時 null にする」 処理は、 専用 depth paradigm の漏れ問題が解消されない
		// ためロールバック。

		try {

			// 2. modelView matrix を仮想カメラに setup（vanilla WorldRenderer.render と同じ chain）。
			//    rotateX(pitch) → rotateY(yaw + 180) で「カメラ → 世界」の view matrix を作る。
			modelViewStack.identity();
			modelViewStack.rotate(Axis.XP.rotationDegrees(virtualCamera.pitch));
			modelViewStack.rotate(Axis.YP.rotationDegrees(virtualCamera.yaw + 180.0f));

			// 3. world.getEntities() を iterate して仮想カメラから半径 ENTITY_RENDER_DIST
			//    以内の entity を queue に submit する。
			//    pre6 から自分自身（cameraEntity / player）も描画する（portal 越しに
			//    自分が見える挙動）。 vanilla の WorldRenderer.shouldRenderEntity は
			//    first-person view で self を skip するが、 portal は EntityRenderManager.render
			//    を直接呼ぶためその skip を bypass する。 LivingEntityRenderer.hasLabel が
			//    self の nameplate を自動抑止するので「自分の名前を自分の portal で見る」
			//    奇妙な挙動は出ない。
			PoseStack matrices = new PoseStack();
			Vec3 camPos = virtualCamera.position;
			Entity selfCamera = client.getCameraEntity();
			Entity selfPlayer = client.player;
			float fwdX = virtualCamera.forward.x();
			float fwdY = virtualCamera.forward.y();
			float fwdZ = virtualCamera.forward.z();
			int submitted = 0;
			int scanned = 0;
			int culledDist = 0;
			int culledFrust = 0;
			for (Entity entity : world.entitiesForRendering()) {
				scanned++;
				if (entity == null || entity.isRemoved()) {
					continue;
				}
				boolean isSelf = entity == selfCamera || entity == selfPlayer;
				Vec3 ePos = entity.position();
				double dx = ePos.x - camPos.x;
				double dy = ePos.y - camPos.y;
				double dz = ePos.z - camPos.z;
				double dSq = dx * dx + dy * dy + dz * dz;
				if (dSq > ENTITY_RENDER_DIST_SQ) {
					if (!isSelf) {
						culledDist++;
					}
					continue;
				}
				// pre3: cone-based frustum culling。
				// 近接 entity (CONE_NEAR_RADIUS 以内) は常に描画 (FOV 端 / 自分の足元
				// 周辺 entity が消えるのを避ける)。 それ以外は forward と
				// (entity - camera) を正規化した dot product でカメラ後方を skip。
				//
				// pre6: self は frustum cull 対象外。 portal の正面に立つ普通の使い方では
				// self は仮想カメラの後方（forward の反対側）に来るが、 portal 越しに
				// 見えるべき位置関係（出口側にも自分が回り込めば見える等）なので常に submit する。
				if (!isSelf && dSq > CONE_NEAR_RADIUS_SQ) {
					double invLen = 1.0 / Math.sqrt(dSq);
					double dot = (dx * fwdX + dy * fwdY + dz * fwdZ) * invLen;
					if (dot < FRUSTUM_DOT_THRESHOLD) {
						culledFrust++;
						continue;
					}
				}
				EntityRenderState state;
				try {
					state = manager.extractEntity(entity, tickProgress);
				} catch (Throwable t) {
					diagLog("getAndUpdateRenderState failed",
							"entity", entity.getType(),
							"ex", t.getClass().getSimpleName(),
							"msg", t.getMessage());
					continue;
				}
				if (state == null) {
					continue;
				}
				// pre4: nameplate を仮想カメラ基準で再判定して上書き。
				// vanilla は本世界 camera から 64 block 以内の entity しか
				// state.displayName をセットしないので、 portal 越しに見えても
				// 本世界 camera から離れた entity の nameplate が submit されない。
				// portal frame 内だけ override し、 dispatcher.render() で queue が
				// clear() されるため vanilla 本世界 render に持ち越されない。
				// 後始末で元の値に戻して同 frame 内の vanilla 本世界 render の
				// 挙動を維持する。
				Component savedDisplayName = state.nameTag;
				Vec3 savedNameLabelPos = state.nameTagAttachment;
				double savedSqDist = state.distanceToCameraSq;

				state.distanceToCameraSq = dSq;
				if (dSq < ENTITY_LABEL_DIST_SQ
						&& (entity.shouldShowName() || entity.hasCustomName())) {
					if (state.nameTag == null) {
						state.nameTag = entity.getDisplayName();
					}
					if (state.nameTagAttachment == null) {
						state.nameTagAttachment = entity.getAttachments().getNullable(
								EntityAttachment.NAME_TAG, 0,
								entity.getYRot(tickProgress));
					}
				}

				try {
					manager.submit(state, virtualCamState, dx, dy, dz, matrices, dispatcher.getSubmitNodeStorage());
					submitted++;
				} catch (Throwable t) {
					diagLog("entity submit failed",
							"type", state.entityType,
							"ex", t.getClass().getSimpleName(),
							"msg", t.getMessage());
				} finally {
					state.nameTag = savedDisplayName;
					state.nameTagAttachment = savedNameLabelPos;
					state.distanceToCameraSq = savedSqDist;
				}
			}
			lastScanned = scanned;
			lastSubmitted = submitted;
			lastCulledDist = culledDist;
			lastCulledFrust = culledFrust;

			// 4. queue を flush（各 sub-renderer が immediate に書き込む）。
			dispatcher.renderAllFeatures();
			// 5. immediate.draw() で全 RenderLayer を flush（override 経由で portal target に書く）。
			immediate.endBatch();

			lastOk = true;
			lastReason = "ok";
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("PortalEntityRenderer.render failed", t);
			lastOk = false;
			lastReason = "exception:" + t.getClass().getSimpleName();
		} finally {
			modelViewStack.popMatrix();
		}
	}

	/**
	 * vanilla の {@link CameraRenderState} を仮想カメラ向けに作り直す。
	 * 各 EntityRenderer は cameraState から position / orientation を読んで
	 * entity の rotation や billboard 計算に使う（particle 等の always-face-camera 系）。
	 */
	private static CameraRenderState makeVirtualCameraState(
			CameraRenderState base, PortalCamera virtualCamera) {
		CameraRenderState s = new CameraRenderState();
		s.pos = virtualCamera.position;
		s.blockPos = BlockPos.containing(virtualCamera.position);
		s.entityPos = base != null ? base.entityPos : virtualCamera.position;
		// orientation: yaw + pitch を Quaternion に変換。 vanilla Camera と同じ規約:
		// rotateY(-yaw - 180) * rotateX(pitch) → camera の forward 方向を作る。
		Quaternionf orientation = new Quaternionf();
		orientation.rotateY((float) Math.toRadians(-virtualCamera.yaw - 180.0f));
		orientation.rotateX((float) Math.toRadians(virtualCamera.pitch));
		s.orientation = orientation;
		s.initialized = true;
		return s;
	}

	private static void diagLog(String label, Object... kv) {
		long now = System.nanoTime();
		if (now - lastDiagLogNanos < DIAG_LOG_INTERVAL_NANOS) {
			return;
		}
		lastDiagLogNanos = now;
		StringBuilder sb = new StringBuilder("[PortalEntityRenderer] ").append(label);
		for (int i = 0; i + 1 < kv.length; i += 2) {
			sb.append(' ').append(kv[i]).append('=').append(kv[i + 1]);
		}
		RenderingPortalMod.LOGGER.info(sb.toString());
	}
}
