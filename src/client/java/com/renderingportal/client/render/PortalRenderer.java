package com.renderingportal.client.render;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.PortalClientManager;
import com.renderingportal.client.PortalRenderContext;
import com.renderingportal.client.render.simple.PortalTextureManager;
import com.renderingportal.client.render.simple.SimplePortalWorldRenderer;
import com.renderingportal.mixin.client.CameraInvoker;
import com.renderingportal.portal.PortalData;
import com.renderingportal.portal.PortalTransform;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * Portal の本体描画ロジック。
 *
 * <h2>v0.9.11+ (K-δ paradigm)</h2>
 * 毎フレーム {@code WorldRenderEvents.AFTER_TRANSLUCENT} で全 linked portal
 * について仮想カメラから world を **main framebuffer に直接** 描画する
 * (= portal target framebuffer は使わない、 K-δ paradigm)。 Iris の
 * post-process が main fb 全体に効くので、 portal 内外で atmospheric が揃う。
 *
 * <p>
 * portal world は clipping plane (= portal 平面より手前を discard) と
 * screen-space region check (= portal 領域外を discard) で portal block 領域
 * 内だけに絞られる。 詳細は {@code docs/iris-integration-design.md} 参照。
 *
 * <h2>v0.9.10 までの旧 paradigm (RTT)</h2>
 * portal target framebuffer に portal world を描画 →
 * {@link PortalRenderTarget} に格納 → {@code PortalBlockEntityRenderer} が
 * portal block 表面に screen-space UV で texture 貼り付け、 という 2 段構成。
 * shader pack の post-process が portal target には届かないため、 portal 内外
 * で色味が違う問題があった。 v0.9.11 で paradigm 変更。
 *
 * <p>
 * 再帰描画 (v0.10.0) は K-δ paradigm の上で 1 frame 内に portal-in-portal
 * を展開する予定。 再入防止は {@link PortalRenderContext#canRenderMore()}。
 */
public final class PortalRenderer {
	@SuppressWarnings("unused")
	private static final int MAX_LAYERS = 3;
	private static final Map<UUID, PortalRenderTarget> TARGETS = new HashMap<>();
	private static int targetWidth = -1;
	private static int targetHeight = -1;

	/**
	 * v0.9.11-pre3 (K-δ-step1 (b)): main framebuffer backup。
	 *
	 * <p>
	 * portal 描画前に main fb の color/depth を backup fb にコピーしておき、
	 * 描画後に portal 領域外を backup fb から main fb に blit 復元する
	 * (= step1 (c)) ための snapshot。
	 *
	 * <p>
	 * {@link PortalRenderTarget} クラスを使い回しているが、 portal target
	 * ではなく main fb backup として使う点に注意。 step2 で
	 * {@code MainFbBackup} 等にリネーム予定。
	 *
	 * <p>
	 * サイズは main fb と同じ。 frame ごとに「ensureSize → copy」 の流れ。
	 * 確保に失敗した場合は {@link #mainFbBackupAvailable} = false にして、
	 * step1 (c) の復元処理は skip する (= portal 描画は続行)。
	 */
	private static final PortalRenderTarget MAIN_FB_BACKUP = new PortalRenderTarget("main-fb-backup");
	private static volatile boolean mainFbBackupAvailable = false;
	private static volatile String mainFbBackupStatus = "init";
	private static volatile int mainFbBackupWidth = 0;
	private static volatile int mainFbBackupHeight = 0;

	/**
	 * v0.9.11-pre30 (Plan H1): polygon 内 sky 部分の depth=1.0 を保つために、
	 * portal world rendering 完了時点の main fb depth を累積 snapshot する depth texture。
	 *
	 * <p>
	 * pre23-pre28 で導入した {@code restorePortalAabbDepth} は AABB 内の depth を
	 * 全部 main world depth に上書きしてしまい、 polygon 内 sky 部分 (= depth=1.0 のまま
	 * 残っていた領域) も main world block depth に化けることで、 shader pack の deferred
	 * lighting が「ここは main world block」 と判断して main world block の albedo + lighting
	 * で塗り替える sky 透明問題が発生していた (= ライさん pre27 報告)。
	 *
	 * <p>
	 * pre30 paradigm:
	 * <ol>
	 * <li>portal-loop 開始時に {@link #PORTAL_DEPTH_SNAPSHOT} を 0.0 で初期 clear する</li>
	 * <li>各 portal 描画完了直後に {@code snapshotPortalDepth(portalAabb)} で main fb
	 * depth (= portal world rendering 完了時点) を AABB 内のみ snapshot に copy</li>
	 * <li>portal-loop 完了後、 {@code restorePortalAabbDepth} で AABB 内の main fb depth
	 * を main world に restore (= 既存挙動)</li>
	 * <li>{@code recoverSkyDepth} で snapshot を sampler に bind し、 AABB rect quad を
	 * 描画して fsh で「snapshot >= 0.999 (= sky)」 のみ {@code gl_FragDepth=1.0} を
	 * 書き戻す。 terrain 部分 (= snapshot < 0.999) は discard で main world depth が
	 * 維持されるため、 雲 post-process は portal frame 手前で正しく描画される</li>
	 * </ol>
	 *
	 * <p>
	 * {@link PortalRenderTarget} は color + depth 両方を持つが、 ここでは depth のみ
	 * 利用する (= color attachment は使わない)。 color attachment は無駄なメモリだが、
	 * MAIN_FB_BACKUP と同じ構造を再利用することで bookkeeping を簡素化する。
	 */
	private static final PortalRenderTarget PORTAL_DEPTH_SNAPSHOT = new PortalRenderTarget("portal-depth-snapshot");
	private static volatile boolean portalDepthSnapshotAvailable = false;
	// pre32 (Plan H1 撤回) では disable していたが、 v0.10.0-pre16 (Plan Z*) で再活性化。
	// 用途: 各 portal 段の depth state を snapshot し、 polygon mask written area の
	// 判定 (= snap == V_d) に使う。 PortalSkyDepthRecoverPipeline (= Plan H1) は今も
	// 呼ばれていない (= line 1609 LSP WARNING 通り) が、 PortalDepthMaskClearPipeline
	// (= Plan Z*) が同じ snapshot texture を sampler bind する。
	private static volatile String portalDepthSnapshotStatus = "n/a";
	private static volatile String skyDepthRecoverStatus = "disabled-pre32";
	/**
	 * v0.10.0-pre16 (Plan Z*): {@link #clearPolygonMaskExteriorDepth} の結果。 値:
	 * <ul>
	 * <li>{@code n/a}: まだ実行されていない (= recursion 段で呼ばれる paradigm)</li>
	 * <li>{@code disabled}: portalDepthSnapshotAvailable=false で skip</li>
	 * <li>{@code no-rect / rect-empty / no-mainfb / no-device / no-fb-views /
	 * no-snapshot-view / no-sampler:Xxx / build-null}: 各種 early return</li>
	 * <li>{@code ok WxH V=N}: 成功 (= NDC AABB rect 範囲を 0 reset、 V=N は polygon
	 * mask marker の alpha encoding)</li>
	 * <li>{@code fail:Xxx(yyy)}: render pass 例外</li>
	 * </ul>
	 */
	private static volatile String depthMaskClearStatus = "n/a";
	/**
	 * pre30 debug: snapshotPortalDepth 実行時に
	 * {@code RenderSystem.outputDepthTextureOverride}
	 * が non-null だったかを記録する。 HUD で「override が立っているか」 を確認することで
	 * Plan H1 が正しく shader pack 環境で動作しているか診断できる。
	 *
	 * <ul>
	 * <li>{@code "main"} = override null、 main fb depth attachment から copy</li>
	 * <li>{@code "override"} = override non-null、 shader pack の gbuffer depth から
	 * copy</li>
	 * <li>{@code "n/a"} = まだ snapshot 未実行</li>
	 * </ul>
	 */
	private static volatile String depthSnapshotSourceTag = "n/a";

	/**
	 * v0.9.11-pre23 (Plan G): pre21〜pre22 で導入していた「portal world rendering 用の
	 * 専用 depth texture」 paradigm を撤回。 専用 depth と main fb color を組み合わせた
	 * RenderPass で polygon mask の depth=1.0 が portal world LESS test に届かない
	 * (= GPU framebuffer cache が別 FBO 扱い、 attachment cache の barrier 問題)
	 * 症状で portal world が polygon 外に漏れたため (ライさん pre21/pre22 報告)。
	 *
	 * <h2>pre23 paradigm: pre20 + 描画後 depth 復元</h2>
	 * <ol>
	 * <li>main fb の color と <strong>depth</strong> を {@link #MAIN_FB_BACKUP} に
	 * backup</li>
	 * <li>main fb の depth attachment 自体を 0.0 で clear
	 * ({@link #clearMainFbDepth})</li>
	 * <li>polygon mask で polygon 内に depth=1.0 を main fb depth に書く</li>
	 * <li>portal world rendering は main fb depth で LESS test (= polygon 内のみ通過)</li>
	 * <li><strong>新規:</strong> 描画完了後、 AABB 内の main fb depth を backup から元の
	 * main world depth に復元 ({@link #restorePortalAabbDepth})。 これにより
	 * shader pack post-process は元の main world depth を見る → 雲・霧・bloom が
	 * AABB に依存せず正しく再描画される</li>
	 * <li>AABB 外の color は backup から復元
	 * ({@link #restoreMainFramebufferOutsideRegion})</li>
	 * </ol>
	 *
	 * <p>
	 * polygon 内の元 main world depth は通常 portal frame block の near depth
	 * なので、 cloud post-process は「block の手前」 と判定して polygon 内に雲を描かない
	 * (= portal の絵が雲で隠れない)。 visual artifact として、 shader pack の bloom/SSR
	 * 等が portal 内の絵を「block depth」 として処理する可能性はあるが、 雲問題のような
	 * 致命的破綻ではない。
	 */

	/**
	 * v0.9.11-pre5 (K-δ-step1 (c)): portal 領域外復元の最終ステータス。
	 *
	 * <p>
	 * HUD / debug 用。 値:
	 * <ul>
	 * <li>{@code disabled}: backup unavailable で復元 skip</li>
	 * <li>{@code no-portal-visible}: 全 portal が camera 後方 → 全画面 backup を blit</li>
	 * <li>{@code full-region}: portal が画面全体を占める → 復元不要 (skip)</li>
	 * <li>{@code restored:N}: N 矩形を復元 (N=1..4)</li>
	 * <li>{@code restore-fail:Xxx}: copyTextureToTexture が throw した</li>
	 * </ul>
	 */
	private static volatile String mainFbRestoreStatus = "init";
	private static volatile int lastPortalRectX = 0;
	private static volatile int lastPortalRectY = 0;
	private static volatile int lastPortalRectW = 0;
	private static volatile int lastPortalRectH = 0;

	/**
	 * v0.9.11-pre10 (K-δ-step1 (e)): main fb depth=0.0 clear + portal polygon mask
	 * の
	 * ステータス。
	 *
	 * <p>
	 * portal world fragment は **仮想カメラ視点** の NDC depth を持ち、 main fb の
	 * 既存 depth は **player camera 視点** の NDC depth で書かれている。 同じ projection
	 * を使っても camera origin が違うので NDC depth は coordinate space が異なり、
	 * 直接比較は意味を成さない。 そのため main fb の既存 depth を {@code LESS} test の
	 * 比較対象として使うと、 portal world fragment が偶然「奥」 と判定されて discard
	 * される。
	 *
	 * <h2>pre9 paradigm (= depth 全画面 1.0 clear) の問題</h2>
	 * pre9 では「main fb depth を全画面 1.0 で clear」 して portal world rendering の
	 * LESS test を全 fragment 通過させた。 これは portal の中を見せるには成功したが、
	 * **portal polygon の AABB 全体 + その外** にも portal world が見えるようになり、
	 * 後段 {@link #restoreMainFramebufferOutsideRegion} の AABB 矩形復元では polygon
	 * と AABB の隔たりに portal world が漏れて視認できる jagged edge が発生した。
	 *
	 * <h2>pre10 paradigm (= step1 (e))</h2>
	 * <ol>
	 * <li>main fb depth を全画面 **0.0** (= 一番手前) で clear</li>
	 * <li>{@link #writePortalPolygonMask} で各 portal の 4 corner を NDC 直接で受け取り、
	 * polygon 内 depth を 1.0 (= 一番遠) で書き戻す</li>
	 * <li>portal world rendering は LESS test で:
	 * <ul>
	 * <li>polygon 内 (depth=1.0): fragment depth &lt; 1.0 で大半通過 → 描画</li>
	 * <li>polygon 外 (depth=0.0): fragment depth &gt; 0 で確実に discard</li>
	 * </ul>
	 * </li>
	 * <li>後段 {@link #restoreMainFramebufferOutsideRegion} で AABB 外 を backup から
	 * 復元 (= main world depth+color が戻る、 polygon 外 + AABB 内 は portal world
	 * が描かれていないので元の terrain pass の color のまま)</li>
	 * </ol>
	 *
	 * <p>
	 * 値:
	 * <ul>
	 * <li>{@code disabled}: backup unavailable で clear skip</li>
	 * <li>{@code ok}: 全画面 depth=0.0 で clear 成功</li>
	 * <li>{@code clear-fail:Xxx}: clearDepthTexture が throw した</li>
	 * </ul>
	 */
	private static volatile String mainFbDepthClearStatus = "init";

	/**
	 * v0.9.11-pre23 (Plan G): 描画完了後の AABB depth 復元ステータス。
	 *
	 * <p>
	 * {@link #restorePortalAabbDepth} の結果。 値:
	 * <ul>
	 * <li>{@code disabled}: backup unavailable で復元 skip</li>
	 * <li>{@code no-rect}: portal が camera 後方等で AABB 計算不能 (= 復元不要)</li>
	 * <li>{@code rect-empty}: AABB が画面外でクリップされて空</li>
	 * <li>{@code ok WxH}: AABB 範囲 WxH を main fb depth に復元成功</li>
	 * <li>{@code restore-fail:Xxx}: copyTextureToTexture が throw した</li>
	 * </ul>
	 */
	private static volatile String mainFbDepthRestoreStatus = "init";

	/**
	 * v0.9.11-pre10 (K-δ-step1 (e)): portal polygon depth mask 書込のステータス。
	 *
	 * <p>
	 * {@link #writePortalPolygonMask} の結果。 値:
	 * <ul>
	 * <li>{@code disabled}: backup unavailable で skip</li>
	 * <li>{@code no-mvp}: camera / mvp 取得失敗</li>
	 * <li>{@code no-mainfb}: main fb null</li>
	 * <li>{@code no-fb-views}: color/depth view が null</li>
	 * <li>{@code no-device}: GpuDevice null</li>
	 * <li>{@code no-triangles}: 描画する portal が 1 つもない (= 全部 camera 後方等)</li>
	 * <li>{@code build-null}: BufferBuilder.endNullable() が null</li>
	 * <li>{@code ok-NportalsM}: N portal の polygon mask 描画成功 (=
	 * M=fullscreen-fallback の有無)</li>
	 * <li>{@code mask-fail:Xxx}: 描画 throw</li>
	 * </ul>
	 */
	private static volatile String portalPolygonMaskStatus = "init";
	private static volatile int portalPolygonMaskTrianglesEmitted = 0;
	private static volatile int portalPolygonMaskPortalsCovered = 0;
	private static volatile boolean portalPolygonMaskFallbackUsed = false;

	/**
	 * v0.9.11-pre36 (window モデル debug): 直近フレームで描画された portal の
	 * 4 corner NDC を main camera 視点と virtual camera 視点でそれぞれ計算した
	 * 値、 およびその差分。 {@link #computePortalCornerNdcDelta} で更新される。
	 *
	 * <p>
	 * window モデルが正しく動作しているなら、 各 corner で {@code NDC_A == NDC_B}
	 * となるはず。 {@code |NDC_A - NDC_B|} が大きい corner は計算 bug の存在を示す。
	 *
	 * <p>
	 * 配列 layout: {@code [TL.x, TL.y, TR.x, TR.y, BL.x, BL.y, BR.x, BR.y]} (= 8 要素)。
	 */
	private static volatile float[] cornerNdcA = new float[8];
	private static volatile float[] cornerNdcB = new float[8];
	private static volatile float[] cornerNdcDelta = new float[8];
	private static volatile boolean cornerNdcValid = false;
	private static volatile String cornerNdcReason = "init";

	/**
	 * v0.9.11-pre6 (K-δ-step1 (c) debug): portal screen-space union 計算の
	 * 内部状態。 HUD で表示して「なぜ rect が null になるのか」 を実機で
	 * 切り分けるため。
	 *
	 * <p>
	 * {@link #screenUnionMvpSource} の値:
	 * <ul>
	 * <li>{@code none}: WorldRendererArgsCache が ready でない</li>
	 * <li>{@code cached}: cached mvpMatrix() を使った</li>
	 * <li>{@code fallback}: mvpMatrix() が null だったので modelView × projection
	 * を合成した</li>
	 * <li>{@code no-mv-or-proj}: modelView または projection も null で諦めた</li>
	 * <li>{@code no-camera}: camera が null</li>
	 * </ul>
	 *
	 * <p>
	 * {@link #screenUnionVisibleCorners} は「全 portal の corner 16 個 (= 2 portal x 4
	 * corner) のうち何個が clip.w &gt; threshold だったか」 を示す。
	 *
	 * <p>
	 * {@link #screenUnionSampleClipW} は最後にチェックした corner 1 つの
	 * clip.w 値 (= 計算がそもそも negative になっているのか、 positive で小さいのかの判別)。
	 */
	private static volatile String screenUnionMvpSource = "init";
	private static volatile int screenUnionVisibleCorners = 0;
	private static volatile int screenUnionTotalCorners = 0;
	private static volatile float screenUnionSampleClipW = 0.0f;

	/**
	 * v0.9.11-pre7 (K-δ-step1 (c) debug): mvp に渡す座標形式の検証。
	 *
	 * <p>
	 * vanilla MC の {@code WorldRenderer.render(... Matrix4f mvpMatrix ...)} の
	 * {@code mvpMatrix} 引数が「world position を直接 transform する」 か
	 * 「camera-relative position を transform する」 かは慣習依存で、 1.21.11
	 * では確証なし。 pre6 で `corner - camPos` (= camera-relative) を試したが
	 * vis=2/8 で大半が camera 後方判定 → 計算ミスの疑い。
	 *
	 * <p>
	 * pre7 では両 path を同時に compute して、 どちらが正しいかを HUD で
	 * 切り分ける:
	 * <ul>
	 * <li>{@code visibleWorld}: 「corner を world position 直接 mvp.transform」
	 * で前方判定された数</li>
	 * <li>{@code visibleLocal}: 「corner - camPos = camera-relative にしてから
	 * mvp.transform」 で前方判定された数</li>
	 * </ul>
	 *
	 * <p>
	 * portal が画面に大きく映っていて、 link=2 portal なら corner 総数 8。
	 * 期待: 正しい path で {@code visible == total} (= 全 corner 前方)。
	 *
	 * <p>
	 * portal の geometry が壊れている可能性も切り分けるため、 sample portal
	 * の center / width / height / facing も HUD に出す。
	 */
	private static volatile int screenUnionVisibleWorld = 0;
	private static volatile int screenUnionVisibleLocal = 0;
	private static volatile float screenUnionSampleClipWWorld = 0.0f;
	private static volatile String screenUnionPortalGeom = "init";

	/**
	 * v0.9.11-pre19 (K-δ debug): off-screen corner detection。
	 *
	 * <p>
	 * polygon が画面外に拡張する状況を切り分けるための diagnostic。 対応関係:
	 * <ul>
	 * <li>{@code offLeft / offRight}: corner の {@code ndcX < -1.0} / {@code > 1.0}
	 * の数</li>
	 * <li>{@code offTop / offBottom}: corner の {@code ndcY > 1.0} / {@code < -1.0}
	 * の数</li>
	 * </ul>
	 *
	 * <p>
	 * 注意: NDC y 軸は標準では「上正、 下負」 (= ndcY = +1 が画面上端)。 GL の
	 * pixel 座標 ({@code copyTextureToTexture}) は bottom-up なので、 polygon が
	 * 画面上方向に拡張 (= ndcY > 1) は GL pixel y > screenH に対応する。
	 *
	 * <p>
	 * これらは「visibleCorners == totalCorners」 のとき、 AABB が画面外に
	 * 拡張しているかどうかを示す。 例えば player が portal に近づき、 全 corner
	 * は前方だが top corner が ndcY > 1 で画面上に飛び出す場合: {@code offTop > 0}。
	 */
	private static volatile int screenUnionOffLeft = 0;
	private static volatile int screenUnionOffRight = 0;
	private static volatile int screenUnionOffTop = 0;
	private static volatile int screenUnionOffBottom = 0;

	public static String screenUnionMvpSource() {
		return screenUnionMvpSource;
	}

	public static int screenUnionVisibleCorners() {
		return screenUnionVisibleCorners;
	}

	public static int screenUnionTotalCorners() {
		return screenUnionTotalCorners;
	}

	public static float screenUnionSampleClipW() {
		return screenUnionSampleClipW;
	}

	public static int screenUnionVisibleWorld() {
		return screenUnionVisibleWorld;
	}

	public static int screenUnionVisibleLocal() {
		return screenUnionVisibleLocal;
	}

	public static float screenUnionSampleClipWWorld() {
		return screenUnionSampleClipWWorld;
	}

	public static String screenUnionPortalGeom() {
		return screenUnionPortalGeom;
	}

	public static int screenUnionOffLeft() {
		return screenUnionOffLeft;
	}

	public static int screenUnionOffRight() {
		return screenUnionOffRight;
	}

	public static int screenUnionOffTop() {
		return screenUnionOffTop;
	}

	public static int screenUnionOffBottom() {
		return screenUnionOffBottom;
	}

	/**
	 * Vanilla {@link LevelRenderer#renderLevel} を END_MAIN コールバック内で再呼出する
	 * 「Daniel Ilett 方式 / outputColorTextureOverride 方式」は、Mojang/Sodium/Iris の
	 * 内部キャッシュが「1 フレームに 1 回」前提で書かれているため、再呼出しで
	 * Weather/Precipitation の固定長 1024 バッファが overflow する等のクラッシュを起こす。
	 *
	 * <p>
	 * v0.9.3 でこのモードを既定無効化し、{@code SimplePortalWorldRenderer}
	 * （vanilla とは独立した simplified renderer）への移行を進める。
	 *
	 * <p>
	 * {@code true} にすると旧モード（要 vanilla / 軽量 mod 環境）が再有効化される。
	 */
	public static volatile boolean RECURSIVE_VANILLA_RENDER_ENABLED = false;

	/**
	 * v0.10.0-pre2: 再帰描画 (= portal-in-portal、 K-δ paradigm の DFS 拡張) を
	 * 有効化するかどうか。 {@code false} なら {@link #findVisibleChildPortalsForCamera}
	 * が常に空 list を返し、 root portal のみ描画する pre41 互換挙動。
	 *
	 * <p>
	 * pre1 で recursion を入れた直後 「重い + portal の中が壊れる」 regression
	 * が出たため、 root cause 切り分け用に flag 化。 まず {@code false} で
	 * pre41 互換が再現できることを確認、 その後 {@code true} に切り替えて
	 * recursion path を 1 段ずつ debug する。
	 */
	public static volatile boolean RECURSIVE_DRAW_ENABLED = false;

	/**
	 * v0.10.0-pre2: 1 frame 内で normal render (= chunk batcher を回す段) の
	 * 最大数。 これを超えると以降の portal は leaf fallback (= sky color fill)
	 * に強制移行する。 portal が複数 + 再帰でツリーが広がっても CPU/GPU
	 * 予算を持たせるための保険。
	 */
	public static volatile int FRAME_NORMAL_RENDER_BUDGET = 6;

	/**
	 * v0.10.0-pre8: 子 segment 開始時の inverted ring depth reset (= pre7 で導入)
	 * を有効化する flag。 v0.10.0-pre9 で実装方式を変更 (= polygon mask shader
	 * 流用、 bound ProjMat 共有)。
	 *
	 * <p>
	 * pre7/pre8 では NDC bypass shader で inverted ring を描画していたが、
	 * shader pack ON 環境 (= Iris による ProjMat uniform 置き換え) で CPU 計算
	 * NDC が polygon mask の screen 投影と一致せず、 child polygon area まで
	 * depth=0 にしてしまい再帰描画が消える regression が発生 (= ライさん pre8
	 * 報告)。 pre9 で polygon mask shader 流用版に変更し、 bound ProjMat を
	 * 共有することで shader pack ON でも screen 投影が一致するようにした。
	 *
	 * <p>
	 * <ul>
	 * <li>{@code true} (= default): pre7 paradigm + pre9 修正版。 子 segment
	 * 開始時に inverted ring で「親 polygon area 内 子 polygon area 外」 area
	 * の depth を 0 にリセット。 leak 解消 + 再帰描画も動く想定。</li>
	 * <li>{@code false}: pre6 と同じ flow。 子 segment 開始時に depth clear を
	 * 全くしない。 親 polygon area 内 子 polygon area 外 area の marker
	 * (= V_0=1.0) が保持され、 孫 polygon mask の LESS test で leak
	 * (= 「奥の portal が手前」 症状)。 但し再帰描画自体は動く。</li>
	 * </ul>
	 */
	public static volatile boolean INVERTED_RING_CLEAR_ENABLED = true;

	/**
	 * v0.10.0-pre12: inverted ring の area を視覚的に debug するための flag。
	 *
	 * <p>
	 * {@code true} (= chat command {@code /portalmod ringdebug on} で有効化)
	 * のとき、 {@link #clearMainFbInvertedRing} が
	 * {@link PortalInvertedRingDebugPipeline} を使って描画する (= color write
	 * on、 depth write も on)。 inverted ring の area が画面上で黒の ring として
	 * 視認できる。 leak area が黒で覆われているかを目視確認するために導入。
	 */
	public static volatile boolean INVERTED_RING_DEBUG_VISUALIZE = false;

	/**
	 * v0.10.0-pre14: inverted ring の inner hole を child polygon area より
	 * **中心方向に inset** する比率。 0.005 = 0.5%、 0.01 = 1% など。 0.0 で
	 * inset なし (= polygon area exact match、 sliver leak の可能性あり)。
	 *
	 * <p>
	 * pre13 で 「再帰描画 OK + leak 残る」 状態のうち leak の root cause が
	 * 「polygon mask と inverted ring の境界 pixel が GL raster の fill rule で
	 * 両方ともカバーされない sliver」 と特定された (= ライさん D1 確認: maxlayer=2
	 * で leak ある = depth=2 で leak、 即ち depth=1 inverted ring の sliver が
	 * depth=2 polygon mask V_2 を pass させて grandchild が leak)。
	 *
	 * <p>
	 * inset で inner hole を polygon area より少し小さく取り、 inverted ring が
	 * polygon area の boundary まで完全に cover することで sliver を消す。 副作用:
	 * portal の縁が inset 比率で削れる (= polygon mask V が boundary で fall
	 * → portal world の縁数 pixel が描画されない)。
	 *
	 * <p>
	 * chat command {@code /portalmod ringinset <ratio>} で動的調整可能。
	 * 既定 0.005 (= 0.5%、 3m portal で 1.5cm)。
	 */
	public static volatile double INVERTED_RING_INNER_INSET_RATIO = 0.005;

	/**
	 * v0.10.0-pre16 (Plan Z*): polygon mask written area の **外** の depth を
	 * 0 reset する mechanism (= snapshot + sampler-bind shader-discard) の有効化 flag。
	 *
	 * <p>
	 * pre6〜pre15 で「奥のポータルが手前 block を隠す」 leak を depth-based gating
	 * + inverted ring で fix しようとしたが、 hand analysis で root cause が判明:
	 * <strong>portal world rendering が polygon mask area で gating されない</strong>。
	 * GL の depth test paradigm では「polygon mask area を skip しつつ block area の
	 * depth を 0 reset」 logic を 1〜2 pass で実装できない (= test/write の value 分離
	 * が GL spec で不可能)。 Mojang は 1.21.11 で stencil buffer support を blaze3d
	 * 抽象から削除しており、 stencil 解は不可。
	 *
	 * <p>
	 * Plan Z* は fragment shader で sampler bind した main fb depth snapshot を read
	 * することで GL の depth test 制約を bypass する。 各 portal 段で polygon mask +
	 * portal world rendering の **直後** に:
	 * <ol>
	 * <li>{@link #snapshotPortalDepth} で main fb depth → PORTAL_DEPTH_SNAPSHOT 累積
	 * copy</li>
	 * <li>{@link #clearPolygonMaskExteriorDepth} で snapshot.z と V_d marker を
	 * fragment shader 内で comparison し、 polygon mask area (= snap == V_d) なら
	 * discard、 それ以外 (= block area + AABB 外) なら gl_FragDepth=0.0 を出力</li>
	 * </ol>
	 *
	 * <p>
	 * これで grandchild rendering の LESS depth test
	 * ({@code grandchild_world.z < existing=0}) が fall し、 grandchild が「polygon
	 * mask not written area」 (= block area) に描画されない (= leak 解消)。 K-δ
	 * paradigm を keep するため、 pre41 milestone (= Complementary level mostly fine)
	 * の visual quality は維持される。
	 *
	 * <p>
	 * chat command {@code /portalmod depthmask on|off|toggle} で動的切替可能。 既定
	 * {@code true} (= 有効)。 false にすると pre15 までと同じ leak 状態に戻る (=
	 * regression 比較用)。
	 *
	 * @see PortalDepthMaskClearPipeline
	 */
	public static volatile boolean DEPTH_MASK_CLEAR_ENABLED = false;

	/**
	 * v0.10.0-pre17 (Plan Z* diagnostic): depth mask clear shader を visualize モードに
	 * 切替えるための flag。 default {@code false}。
	 *
	 * <p>
	 * 切替時の挙動:
	 * <ul>
	 * <li>{@code false} (production): {@link PortalDepthMaskClearPipeline} で
	 * polygon mask area を discard、 それ以外で gl_FragDepth=0 を write (= leak fix)</li>
	 * <li>{@code true} (debug viz): {@link PortalDepthMaskClearDebugPipeline} で
	 * fragment color に snap 比較結果を出力 (= 緑=polygon mask area = V_d、
	 * 赤=block area、 青=outside)。 leak fix は無効化される (= depth write off、
	 * color write on)</li>
	 * </ul>
	 *
	 * <p>
	 * pre16 で「depthmask on で再帰描画消失」 が発生したため、 sampler bind が driver
	 * で正しく機能しているかを視覚診断するために導入。 {@code /portalmod depthmaskdebug
	 * on} で有効化し、 ライさん実機で:
	 * <ul>
	 * <li>**polygon area が緑色** → sampler bind OK、 root cause は別 (epsilon、
	 * vertex Color.a 等)</li>
	 * <li>**全画面青** → snap=0 全部、 sampler bind 失敗 (= driver issue or copy
	 * format mismatch)</li>
	 * <li>**全画面シアン** → 部分的失敗、 別の bug</li>
	 * </ul>
	 */
	public static volatile boolean DEPTH_MASK_DEBUG_VIZ = false;

	/**
	 * v0.10.0-pre19 (Plan B Phase 1): RT composite paradigm flag。
	 *
	 * <p>
	 * {@code true} で {@link SimplePortalWorldRenderer#mainOutputColorView()} /
	 * {@link SimplePortalWorldRenderer#mainOutputDepthView()} が「render() の
	 * scope 内のみ」 portal RT views を返すようになる (= ThreadLocal
	 * {@code ACTIVE_RT} で実現)。 結果、 portal world は main fb ではなく portal
	 * 専用の {@link PortalRenderTarget} に rendering される (= K-δ paradigm から
	 * RT paradigm への移行 step 1)。
	 *
	 * <p>
	 * Phase 1 単独 (= composite step なし) では portal world が main fb に
	 * 反映されず、 main fb の portal area は polygon mask color (= K-δ で
	 * 書かれた灰色等) のままになる。 ただし {@link PortalBlockEntityRenderer}
	 * が target.colorTexture() を portal block 表面に貼る path (= v0.9.4
	 * paradigm の名残) が有効なので、 ある程度の visual feedback は得られる。
	 *
	 * <p>
	 * Phase 2 で polygon area への composite pipeline を追加し、 K-δ polygon
	 * mask 処理と RT 出力を同居させる。 Phase 4 で K-δ を完全 disable して
	 * default true 化する。
	 *
	 * <p>
	 * chat command: {@code /portalmod rtcomposite on|off|toggle}。
	 * 設計詳細は {@code docs/portal-rt-composite.md}。
	 */
	public static volatile boolean RT_COMPOSITE_ENABLED = false;

	/**
	 * v0.10.0-pre21 (Plan B Phase 3.2): {@link PortalBlockEntityRenderer} の
	 * portal mesh 描画 (= v0.9.4 paradigm の portal block 表面に portal RT
	 * texture を貼る path) を、 RT composite paradigm でも強制 ON にする
	 * diagnostic flag。
	 *
	 * <p>
	 * 通常 ({@link #shouldRenderPortalBlockMesh()} の default 動作) は
	 * {@link #RT_COMPOSITE_ENABLED} = {@code true} 時に portal mesh 描画を
	 * disable する (= phase 2 の compositePortalRT が portal の唯一経路に
	 * なる、 二重描画 + leak path 解消)。
	 *
	 * <p>
	 * 本 flag を {@code true} にすると {@link #RT_COMPOSITE_ENABLED} に関わらず
	 * portal mesh 描画を強制 ON にし、 phase 1 動作 (= rtComp on でも何も
	 * 変わらない) を再現できる。 Phase 2 が機能しているかの A/B test に使う。
	 *
	 * <p>
	 * chat command: {@code /portalmod blockmesh on|off|toggle}。
	 */
	public static volatile boolean BLOCK_ENTITY_RENDERER_FORCE_ON = false;

	/**
	 * v0.10.0-pre21 (Plan B Phase 3.2): {@link PortalBlockEntityRenderer} が
	 * portal mesh を main fb に描画すべきかを判定する。
	 *
	 * <p>
	 * <strong>診断結果 (= pre20 ライさん test より):</strong>
	 * pre20 (= phase 2 戦略 2) では shader pack ON 時 leak が phase 1 と同じ、
	 * shader pack OFF 時 portal が真っ黒、 という症状。 原因は
	 * {@link PortalBlockEntityRenderer} が vanilla の entity translucent pass
	 * (= {@code WorldRenderEvents.END_MAIN} の **前**) で portal mesh を
	 * main fb に描画する path が並走していたこと。 portal の見た目は
	 * BlockEntityRenderer 経路が作っており、 phase 2 の composite はそれと
	 * 並行に動く形になっていた (= 二重描画 + 1 frame ずれ)。
	 *
	 * <p>
	 * 本メソッドが {@code false} を返すと {@link PortalBlockEntityRenderer
	 * #render} が早期 return し portal mesh は描画されない。 結果、 portal の
	 * 見た目は phase 2 の {@link #compositePortalRT} が唯一の経路になり、
	 * 子・孫 portal は各 portal RT 内で独立 rendering されるため leak は
	 * 構造的に不可能になる (Plan B 設計目的の達成)。
	 *
	 * <ul>
	 * <li>{@link #BLOCK_ENTITY_RENDERER_FORCE_ON} が {@code true} → 常に
	 * {@code true} (= phase 1 動作 force、 A/B test 用)。</li>
	 * <li>{@link #RT_COMPOSITE_ENABLED} が {@code false} (= K-δ paradigm) →
	 * {@code true} (= 旧 paradigm では portal mesh 描画も visual feedback の
	 * 一部だった)。</li>
	 * <li>{@link #RT_COMPOSITE_ENABLED} が {@code true} (= phase 2 paradigm) →
	 * {@code false} (= composite が portal の唯一経路、 二重描画解消)。</li>
	 * </ul>
	 */
	public static boolean shouldRenderPortalBlockMesh() {
		if (BLOCK_ENTITY_RENDERER_FORCE_ON) {
			return true;
		}
		return !RT_COMPOSITE_ENABLED;
	}

	/**
	 * 現在表示可能な portal texture（前フレームの世界スナップショット）。
	 * 初フレームは空。
	 */
	private static final Map<UUID, GpuTexture> READY_TEXTURES = new HashMap<>();

	private PortalRenderer() {
	}

	public static GpuTexture getTextureFor(UUID portalId) {
		return READY_TEXTURES.get(portalId);
	}

	public static void register() {
		// v0.9.11 (K-δ paradigm): timing は END_MAIN のまま。
		//
		// vanilla LevelRenderer.render の order:
		// solid → cutout → entities → translucent → clouds → particles → END_MAIN
		// → (Iris の composite/final = post-process)
		//
		// END_MAIN は「terrain + entity + translucent 全部終わった後、
		// post-process 前」 のタイミング。 ここで portal world を main fb に
		// 描画すると、 後段の Iris composite/final が main fb 全体 (= portal
		// world も含む) に効くので、 portal 内外で atmospheric (= color tone,
		// fog tint, bloom, tonemap) が揃う。
		//
		// AFTER_TRANSLUCENT は Fabric API 16.x で symbol が存在しないので
		// 使わず、 END_MAIN を継続使用。
		WorldRenderEvents.END_MAIN.register(context -> {
			if (PortalRenderContext.isRenderingPortal()) {
				return;
			}
			renderPortalSnapshots();
		});

		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			for (PortalRenderTarget target : TARGETS.values()) {
				target.close();
			}
			TARGETS.clear();
			READY_TEXTURES.clear();
			PortalTextureManager.clear();
			try {
				MAIN_FB_BACKUP.close();
			} catch (Throwable ignored) {
			}
			mainFbBackupAvailable = false;
			mainFbBackupStatus = "stopped";
			try {
				PORTAL_DEPTH_SNAPSHOT.close();
			} catch (Throwable ignored) {
			}
			portalDepthSnapshotAvailable = false;
			portalDepthSnapshotStatus = "stopped";
			PortalObliqueProjection.close();
		});
	}

	/**
	 * v0.9.11-pre3 (K-δ-step1 (b)): main fb の color/depth を backup fb に
	 * 取得する。 portal 描画後に portal 領域外を復元する (= step1 (c)) ための
	 * snapshot。
	 *
	 * <p>
	 * 呼ばれるタイミング: {@link #renderPortalSnapshots()} の冒頭、 portal
	 * が 1 個以上存在することが確定した後。
	 *
	 * <p>
	 * 失敗時の挙動: {@link #mainFbBackupAvailable} = false に設定。 portal
	 * 描画は続行する (= step1 (b) では復元は行わない)。 step1 (c) で復元を
	 * 追加するときに、 backup が available でない場合は復元を skip する分岐を入れる。
	 *
	 * <p>
	 * format mismatch の懸念: Iris ON+pack 環境で main fb の format が
	 * vanilla と異なる可能性があるが、 {@link RenderSystem#outputColorTextureOverride}
	 * は composite 後の最終 main fb なので format は vanilla 互換のはず。
	 * もし format mismatch で {@code copyTextureToTexture} が throw したら catch
	 * して backup を諦める。
	 */
	private static void backupMainFramebuffer(Minecraft client) {
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			mainFbBackupAvailable = false;
			mainFbBackupStatus = "no-mainfb";
			return;
		}
		int w = mainFb.width;
		int h = mainFb.height;
		if (w <= 0 || h <= 0) {
			mainFbBackupAvailable = false;
			mainFbBackupStatus = "size=0";
			return;
		}

		if (!MAIN_FB_BACKUP.ensureSize(w, h) || !MAIN_FB_BACKUP.isReady()) {
			mainFbBackupAvailable = false;
			mainFbBackupStatus = "ensureSize-fail";
			mainFbBackupWidth = 0;
			mainFbBackupHeight = 0;
			return;
		}

		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			mainFbBackupAvailable = false;
			mainFbBackupStatus = "no-device";
			return;
		}

		GpuTexture mainColor = mainFb.getColorTexture();
		GpuTexture backupColor = MAIN_FB_BACKUP.colorTexture();
		GpuTexture mainDepth = mainFb.getDepthTexture();
		GpuTexture backupDepth = MAIN_FB_BACKUP.depthTexture();
		if (mainColor == null || backupColor == null || mainDepth == null || backupDepth == null) {
			mainFbBackupAvailable = false;
			mainFbBackupStatus = "tex-null";
			return;
		}

		try {
			CommandEncoder encoder = device.createCommandEncoder();
			// pre23 (Plan G): color と depth の両方を backup する。 depth は portal 描画
			// 完了後に AABB 内を復元するために必要 (= shader pack post-process が
			// 元 main world depth を見て雲・霧を正しく再描画できるようにするため)。
			encoder.copyTextureToTexture(mainColor, backupColor, 0, 0, 0, 0, 0, w, h);
			encoder.copyTextureToTexture(mainDepth, backupDepth, 0, 0, 0, 0, 0, w, h);
			mainFbBackupAvailable = true;
			mainFbBackupStatus = "ok";
			mainFbBackupWidth = w;
			mainFbBackupHeight = h;
		} catch (Throwable t) {
			mainFbBackupAvailable = false;
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			mainFbBackupStatus = "copy-fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			mainFbBackupWidth = w;
			mainFbBackupHeight = h;
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-step1(b)] main fb backup copyTextureToTexture failed: {}",
					t.toString());
		}
	}

	/**
	 * v0.9.11-pre30 (Plan H1): {@link #PORTAL_DEPTH_SNAPSHOT} のサイズを main fb と
	 * 揃え、 全画面 0.0 で clear する。 portal-loop の冒頭、 portal が 1 個以上存在する
	 * ことが確定した後に呼ぶ。
	 *
	 * <p>
	 * 各 portal の描画完了直後に {@link #snapshotPortalDepth} で AABB 内のみ累積で
	 * snapshot に copy するため、 ここで全体を 0.0 で clear して「portal-loop で touch
	 * していない領域は 0.0」 を保証する (= recoverSkyDepth の sky 判定 {@code snap >=
	 * 0.999} で false になる、 = depth=1.0 を書かない)。
	 */
	private static void clearPortalDepthSnapshot(Minecraft client) {
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			portalDepthSnapshotAvailable = false;
			portalDepthSnapshotStatus = "no-mainfb";
			return;
		}
		int w = mainFb.width;
		int h = mainFb.height;
		if (w <= 0 || h <= 0) {
			portalDepthSnapshotAvailable = false;
			portalDepthSnapshotStatus = "size=0";
			return;
		}

		if (!PORTAL_DEPTH_SNAPSHOT.ensureSize(w, h) || !PORTAL_DEPTH_SNAPSHOT.isReady()) {
			portalDepthSnapshotAvailable = false;
			portalDepthSnapshotStatus = "ensureSize-fail";
			return;
		}

		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			portalDepthSnapshotAvailable = false;
			portalDepthSnapshotStatus = "no-device";
			return;
		}

		GpuTexture snapDepth = PORTAL_DEPTH_SNAPSHOT.depthTexture();
		if (snapDepth == null) {
			portalDepthSnapshotAvailable = false;
			portalDepthSnapshotStatus = "tex-null";
			return;
		}

		try {
			CommandEncoder encoder = device.createCommandEncoder();
			encoder.clearDepthTexture(snapDepth, 0.0);
			portalDepthSnapshotAvailable = true;
			portalDepthSnapshotStatus = "cleared " + w + "x" + h;
		} catch (Throwable t) {
			portalDepthSnapshotAvailable = false;
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			portalDepthSnapshotStatus = "clear-fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-pre30] PortalDepthSnapshot clear failed: {}", t.toString());
		}
	}

	/**
	 * v0.9.11-pre30 (Plan H1): portal world rendering 完了直後の main fb depth を
	 * AABB 内のみ {@link #PORTAL_DEPTH_SNAPSHOT} に累積 copy する。 各 portal について
	 * {@code clearMainFbDepth → writePortalPolygonMask → renderSinglePortal} の直後に
	 * 呼ぶ。
	 *
	 * <p>
	 * main fb depth の AABB 内の状態:
	 * <ul>
	 * <li>polygon 内 sky 部分: 1.0 (= polygon mask で書いた depth=1.0 が portal world
	 * terrain で上書きされず残った)</li>
	 * <li>polygon 内 terrain 部分: terrain block の depth (= 通常 0.0〜0.99)</li>
	 * <li>polygon 外 (= AABB 内 polygon 外): 0.0 (= clearMainFbDepth が 0.0 で
	 * clear)</li>
	 * </ul>
	 *
	 * <p>
	 * これを snapshot に累積していくことで、 portal-loop 完了後に「snapshot >= 0.999
	 * の領域 = 全 portal の polygon 内 sky 部分」 を判定できる。
	 */
	private static void snapshotPortalDepth(Minecraft client, ScreenRect rect) {
		if (!portalDepthSnapshotAvailable || rect == null) {
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			return;
		}
		int screenW = mainFb.width;
		int screenH = mainFb.height;
		int px = Math.max(0, rect.x);
		int py = Math.max(0, rect.y);
		int pxe = Math.min(screenW, rect.x + rect.w);
		int pye = Math.min(screenH, rect.y + rect.h);
		int rw = pxe - px;
		int rh = pye - py;
		if (rw <= 0 || rh <= 0) {
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return;
		}
		// pre30 重要修正: portal world rendering は SimplePortalWorldRenderer.drawLayerPass
		// 経由で {@code mainOutputDepthView()} (= shader pack の override depth が立っていれば
		// それ、 null なら main fb depth) に depth を書き込む。 ここで snapshot 元を
		// {@code mainFb.getDepthAttachment()} 直結にしてしまうと、 shader pack ON で
		// {@code outputDepthTextureOverride != null} の場合、 portal world rendering の
		// depth
		// は **override 側に書かれて main fb depth attachment は触られない** ため、 snapshot
		// 内容が「main world depth のまま」 になり sky=1.0 が記録されない (= recoverSkyDepth
		// で全 fragment が discard される、 = 何も書き戻されない) → ライさん pre30 報告
		// 「変わってない、 背後の block が見える」 の原因仮説 (A)。
		//
		// 修正: portal world rendering と同じ source (= mainOutputDepthView()) から copy する
		// ことで、 override の有無にかかわらず portal world 描画後の depth を snapshot に
		// 拾える。
		boolean overrideActive = RenderSystem.outputDepthTextureOverride != null;
		GpuTextureView srcDepthView = SimplePortalWorldRenderer.mainOutputDepthView();
		GpuTexture srcD = srcDepthView != null ? srcDepthView.texture() : mainFb.getDepthTexture();
		GpuTexture dstD = PORTAL_DEPTH_SNAPSHOT.depthTexture();
		if (srcD == null || dstD == null) {
			depthSnapshotSourceTag = overrideActive ? "override?(null-tex)" : "main?(null-tex)";
			return;
		}
		try {
			CommandEncoder encoder = device.createCommandEncoder();
			encoder.copyTextureToTexture(srcD, dstD, 0, px, py, px, py, rw, rh);
			depthSnapshotSourceTag = overrideActive ? "override" : "main";
		} catch (Throwable t) {
			depthSnapshotSourceTag = (overrideActive ? "override" : "main") + "/copy-fail";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-pre30] PortalDepthSnapshot copy failed: rect={},{} {}x{} err={}",
					px, py, rw, rh, t.toString());
		}
	}

	public static String portalDepthSnapshotStatus() {
		return portalDepthSnapshotStatus;
	}

	public static String skyDepthRecoverStatus() {
		return skyDepthRecoverStatus;
	}

	public static String depthSnapshotSourceTag() {
		return depthSnapshotSourceTag;
	}

	public static boolean mainFbBackupAvailable() {
		return mainFbBackupAvailable;
	}

	public static String mainFbBackupStatus() {
		return mainFbBackupStatus;
	}

	public static int mainFbBackupWidth() {
		return mainFbBackupWidth;
	}

	public static int mainFbBackupHeight() {
		return mainFbBackupHeight;
	}

	public static GpuTextureView mainFbBackupColorView() {
		return mainFbBackupAvailable ? MAIN_FB_BACKUP.colorView() : null;
	}

	public static String mainFbRestoreStatus() {
		return mainFbRestoreStatus;
	}

	public static String mainFbDepthClearStatus() {
		return mainFbDepthClearStatus;
	}

	public static String portalPolygonMaskStatus() {
		return portalPolygonMaskStatus;
	}

	public static int portalPolygonMaskTrianglesEmitted() {
		return portalPolygonMaskTrianglesEmitted;
	}

	public static int portalPolygonMaskPortalsCovered() {
		return portalPolygonMaskPortalsCovered;
	}

	public static boolean portalPolygonMaskFallbackUsed() {
		return portalPolygonMaskFallbackUsed;
	}

	public static float[] cornerNdcA() {
		return cornerNdcA;
	}

	public static float[] cornerNdcB() {
		return cornerNdcB;
	}

	public static float[] cornerNdcDelta() {
		return cornerNdcDelta;
	}

	public static boolean cornerNdcValid() {
		return cornerNdcValid;
	}

	public static String cornerNdcReason() {
		return cornerNdcReason;
	}

	/**
	 * v0.9.11-pre24 (Plan T): portal の screen-space AABB 内の main fb depth を 0.0
	 * (= 一番手前) に書き戻す。 pre10〜pre23 では「全画面 0.0 clear」 だったが、 これが
	 * shader pack の cloud post-process と相性が悪く (= 全画面の depth=0 が Iris 中間
	 * depth fb に snapshot されて、 描画完了後に AABB 内 depth を復元しても composite
	 * pass が古い snapshot を参照する)、 雲が AABB 矩形で「切り取られる」 現象が発生
	 * していた (= pre20 / pre23 報告)。
	 *
	 * <p>
	 * pre24 では全画面 clear をやめ、 AABB 内のみ {@link PortalAabbDepthClearPipeline}
	 * で AABB rect quad を描画して depth=0 を書く。 AABB 外の main fb depth は portal mod
	 * が一切触らない → shader pack の cloud composite が AABB 外の元 main world depth を
	 * 確実に見る → 雲は AABB 外で切れない。
	 *
	 * <p>
	 * AABB 内については相変わらず「0.0 → polygon 内 1.0 → portal world depth → 復元」
	 * の流れだが、 影響は portal 周辺の局所的な領域 (= polyMask AABB) のみに限定される。
	 *
	 * <p>
	 * 呼び順は {@link #backupMainFramebuffer} → 本メソッド →
	 * {@link #writePortalPolygonMask} → portal world rendering →
	 * {@link #restorePortalAabbDepth} →
	 * {@link #restoreMainFramebufferOutsideRegion}。
	 *
	 * @param rect portal の screen-space AABB (GL pixel 座標、 下原点)。 null の場合は
	 *             portal が見えない (= clear skip)。 全画面 (= visibleCorners &lt; total
	 *             による fallback) の場合は全画面範囲を clear する。
	 */
	private static void clearMainFbDepth(Minecraft client, ScreenRect rect) {
		if (!mainFbBackupAvailable) {
			mainFbDepthClearStatus = "disabled";
			return;
		}
		if (rect == null) {
			mainFbDepthClearStatus = "no-rect";
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			mainFbDepthClearStatus = "no-mainfb";
			return;
		}
		int screenW = mainFb.width;
		int screenH = mainFb.height;
		int px = Math.max(0, rect.x);
		int py = Math.max(0, rect.y);
		int pxe = Math.min(screenW, rect.x + rect.w);
		int pye = Math.min(screenH, rect.y + rect.h);
		int rw = pxe - px;
		int rh = pye - py;
		if (rw <= 0 || rh <= 0) {
			mainFbDepthClearStatus = "rect-empty";
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			mainFbDepthClearStatus = "no-device";
			return;
		}
		// v0.9.11-pre28: writePortalPolygonMask と同様に SimplePortalWorldRenderer の
		// output view helper を経由する (= shader pack の override が立っていればそれを
		// 使う)。 clear の color は pipeline が color write off なので shader pack の
		// gbuffer に何も書かないが、 depth は portal world rendering の LESS test に
		// 直結するので「polygon mask / portal world / clear が全て同じ depth attachment
		// を共有する」 が必須。 ここの outDepth が main fb depth で polygon mask が
		// override depth に書く、 という不一致が起きると LESS test が機能しなくなる。
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			mainFbDepthClearStatus = "no-fb-views";
			return;
		}

		// AABB rect (GL pixel 座標、 下原点) → NDC [-1, 1] へ変換。
		// (px, py) bottom-left, (pxe, pye) top-right で 2 triangle = 6 vertex を発行。
		float ndcX0 = ((float) px / (float) screenW) * 2.0f - 1.0f;
		float ndcX1 = ((float) pxe / (float) screenW) * 2.0f - 1.0f;
		float ndcY0 = ((float) py / (float) screenH) * 2.0f - 1.0f;
		float ndcY1 = ((float) pye / (float) screenH) * 2.0f - 1.0f;

		ByteBufferBuilder allocator = null;
		BufferBuilder builder = null;
		MeshData built = null;
		try {
			allocator = ByteBufferBuilder.exactlySized(
					DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 6);
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			// 4 corner of AABB rect, 2 triangles。 z 値は vsh が無視するので 0。
			builder.addVertex(ndcX0, ndcY0, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX1, ndcY0, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX0, ndcY1, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX0, ndcY1, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX1, ndcY0, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX1, ndcY1, 0.0f).setColor(0, 0, 0, 0);

			built = builder.build();
			if (built == null) {
				mainFbDepthClearStatus = "build-null";
				return;
			}

			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				mainFbDepthClearStatus = "build-null";
				return;
			}

			VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			CommandEncoder encoder = device.createCommandEncoder();
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalAabbDepthClear",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(PortalAabbDepthClearPipeline.PIPELINE);
				// AABB clear vsh は uniform を一切使わないが、 pipeline の snippet
				// (POSITION_COLOR_SNIPPET) が DynamicTransforms / Projection / Globals
				// / Fog を declare しているため、 念のため bindDefaultUniforms を呼ぶ。
				RenderSystem.bindDefaultUniforms(pass);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}

			mainFbDepthClearStatus = "ok " + rw + "x" + rh;
		} catch (Throwable t) {
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			mainFbDepthClearStatus = "clear-fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-pre24] AABB depth clear failed: rect={},{} {}x{} err={}",
					px, py, rw, rh, t.toString());
		} finally {
			if (built != null) {
				try {
					built.close();
				} catch (Throwable ignored) {
				}
			}
			if (allocator != null) {
				try {
					allocator.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	/**
	 * v0.10.0-pre7: 子 segment 開始時に「親 polygon area 内 子 polygon area 外」
	 * area の depth を 0 に書き戻す inverted ring clear。 scissor によって実効
	 * area = (∩ 親段 AABB) - 子 polygon area に絞られる。
	 *
	 * <h2>役割 (= depth-test 階層 AND 制約の実現)</h2>
	 * <p>
	 * pre6 では子 polygon mask に LESS=V_1=0.996 test を使い、 親 polygon area
	 * 内 (= 親 marker = V_0=1.0) のみ V_1 を書く paradigm に変更したが、 親 polygon
	 * area 内 子 polygon area <b>外</b> area は親 mask が書いた V_0=1.0 が保持
	 * された まま (= 子 polygon mask は子 polygon shape の rasterization で
	 * fragment が出ないので touched せず)。 結果、 後段の孫 polygon mask
	 * LESS=V_2=0.992 test で「current=V_0=1.0 area」 が通り (= 0.992&lt;1.0 ✓)、
	 * V_2 が書かれて孫の絵が親 polygon area 内 子 polygon area 外 area に leak
	 * する (= ライさん pre6 報告 「奥のポータル(再帰されてる子、 孫ポータル)が
	 * 手前に描画」)。
	 *
	 * <p>
	 * pre7 では子 segment 開始時に inverted ring clear を実行することで、 親
	 * polygon area 内 子 polygon area 外 area の depth を 0 にリセット。 後段の
	 * polygon mask LESS test では「current=0 area で fragment.z=V_i&lt;0 fall」
	 * となり、 孫の絵が子 polygon area 外に描画されない。 階層的に AND 制約 (=
	 * 親 ∩ 子 ∩ 孫) が成立する。
	 *
	 * <h2>v0.10.0-pre9 改修: polygon mask shader 流用 + world coord 投影</h2>
	 * <p>
	 * pre7/pre8 では NDC bypass shader ({@link PortalAabbDepthClearPipeline}) を
	 * 流用し、 inner hole (= 子 polygon の screen 投影) を CPU で
	 * {@link WorldRendererArgsCache#projection} を使って計算していた。 しかし
	 * shader pack ON (BSL/Complementary、 Iris) 環境で <b>再帰描画自体が消える</b>
	 * regression が発生した (= ライさん pre8 報告 「ringclear on で再帰描画が
	 * 消えました」)。
	 *
	 * <p>
	 * <b>原因</b>: Iris は polygon mask shader の {@code ProjMat} uniform を
	 * 独自 matrix に置き換える (= shader pack の deferred composite が要求する
	 * projection)。 polygon mask の draw は Iris の置き換え後 ProjMat で行われる
	 * ため screen 投影は shader pack 風になるが、 inverted ring の inner hole は
	 * CPU 計算 NDC (= 置き換え前 raw projection) を使うので polygon mask の screen
	 * 投影と <b>ズレる</b>。 → inner hole が child polygon area の <b>外側</b> に
	 * 投影される → child polygon area 内の depth が inverted ring によって 0 に
	 * 上書きされる → 子 polygon mask LESS=V_1&lt;0 fall → V_1 marker 書かれない
	 * → child portal world rendering の LESS test (current=0) で全 fragment が
	 * 通らない → 子の絵が描画されない (= 再帰描画消失)。
	 *
	 * <p>
	 * <b>解</b>: inverted ring も polygon mask と同じ {@code core/portal_polygon_mask}
	 * shader で描画し、 {@link PortalInvertedRingClearPipeline} (= color write off
	 * + LEQUAL + depth write on) で wrap する。 vsh は {@code ProjMat *
	 * ModelViewMat * Position} で投影するため、 polygon mask の draw と同じ
	 * projection chain を共有 → inner hole が child polygon area と <b>pixel-perfect
	 * に一致</b>。
	 *
	 * <h2>shape</h2>
	 * <ul>
	 * <li>inner: 子 portal の 4 corner を world coord (camera-relative) で渡す
	 *     (= polygon mask の draw と完全に同じ vertex)</li>
	 * <li>outer: 子 portal の plane を 200x scale した「巨大な portal 仮想 plane」
	 *     の 4 corner を world coord で渡す。 polygon mask shader の MVP 投影で
	 *     NDC frustum 外に投影 → GL clip pipeline が screen 端で clip → 実効
	 *     outer 境界 = scissor 矩形</li>
	 * <li>4 trapezoid (top / right / bottom / left) で ring 形状を構成、 各
	 *     trapezoid を 2 triangle に triangulate、 計 8 triangle = 24 vertex</li>
	 * </ul>
	 *
	 * <p>
	 * scissor stack の top (= ∩ 全段 AABB) によって draw が clip されるので、
	 * outer = 巨大 plane を渡しても実効 area = 親段 scissor area となる。
	 *
	 * <h2>shader / pipeline</h2>
	 * <p>
	 * {@link PortalInvertedRingClearPipeline} は {@code core/portal_polygon_mask}
	 * shader を使い、 vsh が {@code ProjMat * ModelViewMat * vec4(Position, 1.0)}
	 * で投影、 {@code Color.a} を depth marker として {@code NDC.z = (Color.a *
	 * 2 - 1)} に encode する。 inverted ring では全 vertex の {@code Color.a = 0}
	 * を渡すので depth = 0 が書かれる。 fsh は vertex color を出力するが pipeline
	 * の color write off で破棄される。
	 *
	 * <p>
	 * uniform 設定は polygon mask draw と同じく {@code DynamicTransforms} を
	 * 親 camera の rotation-only modelView で write し、 {@code bindDefaultUniforms}
	 * で {@code Projection} (= shader pack ON なら Iris の置き換え後 matrix が
	 * 入っている) を bind する。
	 *
	 * <h2>子 polygon が camera 後方の場合</h2>
	 * <p>
	 * 子 polygon の corner が camera の後方 (= clip space {@code w&le;0}) にある
	 * 場合、 perspective divide が不安定になり ring 形状が崩れる。 その場合は
	 * inverted ring clear を skip する (= leak 残るが、 通常は visible portal で
	 * 全 corner が camera 前方なので問題は限定的)。 outer corner も同様に check
	 * する (= portal plane で 200x scale された巨大 corner が camera 後方になる
	 * 極端な viewing angle では skip)。
	 *
	 * @param childPortal 子 portal (= polygon mask の対象)
	 * @param camPos 親 camera の world position (= camera-relative の base)
	 * @param modelView 親 camera の rotation-only modelView (=
	 *     {@link #computeRotationOnlyModelView})。 polygon mask draw と同じ matrix
	 *     を渡すこと。
	 */
	private static void clearMainFbInvertedRing(Minecraft client, PortalData childPortal,
			Vec3 camPos, Matrix4f modelView) {
		if (childPortal == null || modelView == null) {
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return;
		}
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			return;
		}

		// outer rect: camera の right/up world vector (= modelView^T の column 0/1)
		// に沿って portal 距離の 5x scale で広げる。 これで outer corner は確実に
		// camera 軸方向 (= in-front) で portal 距離より少し遠い距離に配置され、
		// MVP 投影で screen 外に飛ぶ (= GL clip pipeline で screen 端 clip)。
		//
		// pre10 修正: pre9 の portal-plane 200x scale だと typical viewing angle
		// (= portal を斜め から見るとき) で outer corner の 1 つが camera 後方に
		// 行きやすく、 w-check で全 frame で skip される regression が発生 (=
		// ライさん pre9 報告 「再帰描画は出るが leak 残る」 = pre6 互換動作)。
		// camera-axis-aligned outer なら viewing angle に依存せず確実に in-front。
		//
		// world camera right = modelView^T * (1,0,0) = modelView の row 0 = (m00, m10, m20)
		// world camera up    = modelView^T * (0,1,0) = modelView の row 1 = (m01, m11, m21)
		// (JOML: m_ij は column i の row j。 row 0 は m00/m10/m20/m30。)
		Vec3 c = childPortal.center();
		double dx = c.x - camPos.x;
		double dy = c.y - camPos.y;
		double dz = c.z - camPos.z;
		double portalDist = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (portalDist < 1.0e-3) {
			// camera が portal center とほぼ同じ位置 → projection 不安定 → skip
			frameInvertedRingSkips++;
			return;
		}

		// camera right/up (world coord)。 normalize 不要 (= rotation-only modelView
		// の row は orthonormal)。
		double crx = modelView.m00();
		double cry = modelView.m10();
		double crz = modelView.m20();
		double cux = modelView.m01();
		double cuy = modelView.m11();
		double cuz = modelView.m21();

		// outer 半幅 = portal 距離 * 5 (= FOV ≤ 158° までは確実に screen 外、
		// typical FOV 70-110° では十分余裕)。
		final double OUTER_SCALE = 5.0;
		double outerHalf = portalDist * OUTER_SCALE;

		// v0.10.0-pre14: inner hole の corner を child polygon area より少し
		// 「中心方向に inset」 する。 これで inverted ring が polygon area の
		// boundary まで完全に cover され、 GL raster の fill rule で polygon mask
		// と inverted ring の境界 pixel が両方ともカバーされない sliver leak が
		// 消える。 sliver は depth >= 2 で leak (= 「奥のポータル手前描画」) の
		// root cause だった (= ライさん pre13 報告 D1: maxlayer=2 で leak ある)。
		//
		// 副作用: portal の縁が INSET_RATIO 比率で削れる。 0.005 (= 0.5%) は
		// 3m portal で 1.5cm = 近距離なら 数 pixel、 遠距離なら 1 pixel 未満。
		// chat command {@code /portalmod ringinset <0.0-0.05>} で動的調整可能。
		double insetRatio = INVERTED_RING_INNER_INSET_RATIO;
		double halfWFactor = 0.5 * (1.0 - insetRatio);
		double halfHFactor = 0.5 * (1.0 - insetRatio);
		Vec3 hwVec = childPortal.right().scale(childPortal.width() * halfWFactor);
		Vec3 hhVec = childPortal.up().scale(childPortal.height() * halfHFactor);

		// inner corners (= 子 polygon area より少し inset した 4 corner、 portal
		// 自身の plane で計算): 配列 index は portal-frame 上の TL/TR/BL/BR
		// (= portal 自体の up/right で計算)。 但し portal が camera から斜めに
		// 見えるとき、 portal-frame の TL と camera-frame の TL は **screen 上で
		// 異なる位置に対応する** ため、 後段で camera-frame に sort し直す
		// (= rawInner)。
		Vec3[] rawInner = new Vec3[] {
				c.add(hhVec).subtract(hwVec),  // portal-frame TL (inset)
				c.add(hhVec).add(hwVec),       // portal-frame TR (inset)
				c.subtract(hhVec).subtract(hwVec),  // portal-frame BL (inset)
				c.subtract(hhVec).add(hwVec)        // portal-frame BR (inset)
		};
		// outer corners (= camera 軸 right/up に沿って広げる、 confidently in-front)
		// 配列 index = camera-frame の TL/TR/BL/BR
		Vec3[] outer = new Vec3[] {
				new Vec3(c.x - crx * outerHalf + cux * outerHalf,
						c.y - cry * outerHalf + cuy * outerHalf,
						c.z - crz * outerHalf + cuz * outerHalf),  // TL: -right + up
				new Vec3(c.x + crx * outerHalf + cux * outerHalf,
						c.y + cry * outerHalf + cuy * outerHalf,
						c.z + crz * outerHalf + cuz * outerHalf),  // TR: +right + up
				new Vec3(c.x - crx * outerHalf - cux * outerHalf,
						c.y - cry * outerHalf - cuy * outerHalf,
						c.z - crz * outerHalf - cuz * outerHalf),  // BL: -right - up
				new Vec3(c.x + crx * outerHalf - cux * outerHalf,
						c.y + cry * outerHalf - cuy * outerHalf,
						c.z + crz * outerHalf - cuz * outerHalf)   // BR: +right - up
		};

		// pre10 修正: rawInner (= portal-frame 順) を camera-frame の TL/TR/BL/BR に
		// sort する。 portal が傾いているとき (= portal-frame up と camera-frame up が
		// 不一致) でも、 inner と outer の TL/TR/BL/BR が screen 上で一致するように
		// する。
		//
		// pre10 旧版では rawInner の portal-frame 順を直接 trapezoid topology に使い、
		// portal 傾斜時に inner/outer の TL 対応がズレて trapezoid が child polygon
		// area まで coverage する regression を起こした (= ライさん pre10 報告
		// 「再帰描画自体がなくなった」、 ring=2 なのに leak 解消されず)。
		//
		// camera frame 変換: cam_coord = modelView * (world - camPos, 1)
		// camera frame で y+ が上、 x+ が右、 z+ が camera 後方 (= -z 前方 standard)。
		// 4 corner を (cam_x, cam_y) で判定: 「左 2 corner (= cam_x 小)」 を選んで
		// その中で「上 (= cam_y 大)」 を TL、 もう一つを BL。 「右 2 corner」 で同様
		// に TR/BR を割り当てる。
		double[] icx = new double[4];
		double[] icy = new double[4];
		for (int i = 0; i < 4; i++) {
			Vector4f v = new Vector4f(
					(float) (rawInner[i].x - camPos.x),
					(float) (rawInner[i].y - camPos.y),
					(float) (rawInner[i].z - camPos.z),
					1.0f);
			modelView.transform(v);
			icx[i] = v.x;
			icy[i] = v.y;
		}
		int[] orderByX = { 0, 1, 2, 3 };
		for (int i = 0; i < 3; i++) {
			for (int j = i + 1; j < 4; j++) {
				if (icx[orderByX[i]] > icx[orderByX[j]]) {
					int t = orderByX[i];
					orderByX[i] = orderByX[j];
					orderByX[j] = t;
				}
			}
		}
		int innerTL, innerBL, innerTR, innerBR;
		if (icy[orderByX[0]] > icy[orderByX[1]]) {
			innerTL = orderByX[0];
			innerBL = orderByX[1];
		} else {
			innerTL = orderByX[1];
			innerBL = orderByX[0];
		}
		if (icy[orderByX[2]] > icy[orderByX[3]]) {
			innerTR = orderByX[2];
			innerBR = orderByX[3];
		} else {
			innerTR = orderByX[3];
			innerBR = orderByX[2];
		}

		// camera-relative world coord に変換 (= polygon mask の vsh の Position 入力
		// と同じ convention)
		float[] iX = new float[4];
		float[] iY = new float[4];
		float[] iZ = new float[4];
		float[] oX = new float[4];
		float[] oY = new float[4];
		float[] oZ = new float[4];
		for (int i = 0; i < 4; i++) {
			iX[i] = (float) (rawInner[i].x - camPos.x);
			iY[i] = (float) (rawInner[i].y - camPos.y);
			iZ[i] = (float) (rawInner[i].z - camPos.z);
			oX[i] = (float) (outer[i].x - camPos.x);
			oY[i] = (float) (outer[i].y - camPos.y);
			oZ[i] = (float) (outer[i].z - camPos.z);
		}

		ByteBufferBuilder allocator = null;
		BufferBuilder builder = null;
		MeshData built = null;
		try {
			allocator = ByteBufferBuilder.exactlySized(
					DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 24);
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);

			// 4 trapezoid。 cull off なので winding 不問。
			// outer indices: TL=0, TR=1, BL=2, BR=3 (camera-frame)
			// inner indices: innerTL/TR/BL/BR (= rawInner 内の camera-frame sort 結果)
			// top trapezoid: outer_TL → outer_TR → inner_TR → inner_TL
			emitInvertedTrapezoidWorld(builder,
					oX[0], oY[0], oZ[0], oX[1], oY[1], oZ[1],
					iX[innerTR], iY[innerTR], iZ[innerTR],
					iX[innerTL], iY[innerTL], iZ[innerTL]);
			// right: outer_TR → outer_BR → inner_BR → inner_TR
			emitInvertedTrapezoidWorld(builder,
					oX[1], oY[1], oZ[1], oX[3], oY[3], oZ[3],
					iX[innerBR], iY[innerBR], iZ[innerBR],
					iX[innerTR], iY[innerTR], iZ[innerTR]);
			// bottom: outer_BR → outer_BL → inner_BL → inner_BR
			emitInvertedTrapezoidWorld(builder,
					oX[3], oY[3], oZ[3], oX[2], oY[2], oZ[2],
					iX[innerBL], iY[innerBL], iZ[innerBL],
					iX[innerBR], iY[innerBR], iZ[innerBR]);
			// left: outer_BL → outer_TL → inner_TL → inner_BL
			emitInvertedTrapezoidWorld(builder,
					oX[2], oY[2], oZ[2], oX[0], oY[0], oZ[0],
					iX[innerTL], iY[innerTL], iZ[innerTL],
					iX[innerBL], iY[innerBL], iZ[innerBL]);

			built = builder.build();
			if (built == null) {
				return;
			}
			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				return;
			}

			VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			// polygon mask draw と同じ binding: DynamicTransforms (= ModelViewMat) +
			// Projection (= ProjMat、 RenderSystem global state)。
			DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
			GpuBufferSlice transformsSlice = uniforms.writeTransform(
					modelView,
					new Vector4f(1.0f, 1.0f, 1.0f, 1.0f),
					new Vector3f(0.0f, 0.0f, 0.0f),
					new Matrix4f());

			RenderPipeline pipeline = INVERTED_RING_DEBUG_VISUALIZE
					? PortalInvertedRingDebugPipeline.PIPELINE
					: PortalInvertedRingClearPipeline.PIPELINE;
			CommandEncoder encoder = device.createCommandEncoder();
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalInvertedRingClear",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(pipeline);
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transformsSlice);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}
			frameInvertedRingDraws++;
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.warn(
					"[v0.10.0-pre10] Inverted ring clear failed: err={}", t.toString());
		} finally {
			if (built != null) {
				try {
					built.close();
				} catch (Throwable ignored) {
				}
			}
			if (allocator != null) {
				try {
					allocator.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	/**
	 * v0.10.0-pre9: inverted ring の trapezoid 1 個 (= 4 corner、 2 triangle、
	 * 6 vertex) を world coord で BufferBuilder に追加する。 winding は cull
	 * off 前提で不問。
	 *
	 * <p>
	 * 4 corner: outer1 → outer2 → inner2 → inner1。 triangle 1: outer1, outer2,
	 * inner2。 triangle 2: outer1, inner2, inner1。 各 vertex の {@code Color =
	 * (0, 0, 0, 0)} で、 polygon mask vsh が {@code Color.a=0} → {@code NDC.z=-1}
	 * → depth=0 を書く。
	 */
	private static void emitInvertedTrapezoidWorld(BufferBuilder b,
			float ox1, float oy1, float oz1,
			float ox2, float oy2, float oz2,
			float ix2, float iy2, float iz2,
			float ix1, float iy1, float iz1) {
		b.addVertex(ox1, oy1, oz1).setColor(0, 0, 0, 0);
		b.addVertex(ox2, oy2, oz2).setColor(0, 0, 0, 0);
		b.addVertex(ix2, iy2, iz2).setColor(0, 0, 0, 0);
		b.addVertex(ox1, oy1, oz1).setColor(0, 0, 0, 0);
		b.addVertex(ix2, iy2, iz2).setColor(0, 0, 0, 0);
		b.addVertex(ix1, iy1, iz1).setColor(0, 0, 0, 0);
	}

	/**
	 * v0.9.11-pre23 (Plan G): 描画完了後、 AABB 内の main fb depth を
	 * {@link #MAIN_FB_BACKUP} から元 main world depth に復元する。
	 *
	 * <p>
	 * これにより shader pack の cloud/fog/bloom 等の post-process は AABB 内も AABB 外も
	 * 元 main world depth を参照することになり、 雲などの再描画が AABB 矩形で切れる現象が
	 * 起きなくなる (= pre20 で発生した cloud cutoff 問題の解決)。
	 *
	 * <p>
	 * polygon 内の元 main world depth は通常 portal frame block の near depth (= player
	 * が置いた block の depth) なので、 cloud post-process は「block の手前」 と判定して
	 * polygon 内に雲を描かない (= portal の絵が雲で隠れない)。 portal frame の前に何もない
	 * 上空で portal を見る稀なケースでは polygon 内の元 depth が雲領域と重なり、 雲が
	 * portal の絵に被る可能性はあるが、 通常 portal の表面は block depth で覆われている。
	 *
	 * <p>
	 * {@code rect} は {@link #computePortalScreenUnion} が返した portal の screen-space
	 * AABB (GL pixel 座標、 下原点)。 復元する範囲はこの AABB のみ (= AABB 外は元から触って
	 * いないので復元不要)。
	 */
	private static void restorePortalAabbDepth(Minecraft client, ScreenRect rect) {
		if (!mainFbBackupAvailable || rect == null) {
			mainFbDepthRestoreStatus = mainFbBackupAvailable ? "no-rect" : "disabled";
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			mainFbDepthRestoreStatus = "no-mainfb";
			return;
		}
		int screenW = mainFb.width;
		int screenH = mainFb.height;
		int px = Math.max(0, rect.x);
		int py = Math.max(0, rect.y);
		int pxe = Math.min(screenW, rect.x + rect.w);
		int pye = Math.min(screenH, rect.y + rect.h);
		int rw = pxe - px;
		int rh = pye - py;
		if (rw <= 0 || rh <= 0) {
			mainFbDepthRestoreStatus = "rect-empty";
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			mainFbDepthRestoreStatus = "no-device";
			return;
		}
		GpuTexture srcD = MAIN_FB_BACKUP.depthTexture();
		GpuTexture dstD = mainFb.getDepthTexture();
		if (srcD == null || dstD == null) {
			mainFbDepthRestoreStatus = "tex-null";
			return;
		}
		try {
			CommandEncoder encoder = device.createCommandEncoder();
			encoder.copyTextureToTexture(srcD, dstD, 0, px, py, px, py, rw, rh);
			mainFbDepthRestoreStatus = "ok " + rw + "x" + rh;
		} catch (Throwable t) {
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			mainFbDepthRestoreStatus = "restore-fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-pre23] AABB depth restore failed: rect={},{} {}x{} err={}",
					px, py, rw, rh, t.toString());
		}
	}

	public static String mainFbDepthRestoreStatus() {
		return mainFbDepthRestoreStatus;
	}

	/**
	 * v0.9.11-pre30 (Plan H1): {@link #PORTAL_DEPTH_SNAPSHOT} を sampler に bind して、
	 * AABB rect quad を {@link PortalSkyDepthRecoverPipeline} で描画する。 fragment shader
	 * が「snapshot >= 0.999 (= polygon 内 sky 部分)」 の領域のみ {@code gl_FragDepth=1.0}
	 * を main fb depth に書き戻す。 terrain 部分 (= snapshot < 0.999) は discard で main
	 * world depth が維持される。
	 *
	 * <p>
	 * 呼び順: 必ず {@link #restorePortalAabbDepth} の **直後**。 これにより:
	 * <ul>
	 * <li>polygon 内 sky 部分の main fb depth: 1.0 (= shader pack の sky 判定 → main
	 * world block で塗り替えられない)</li>
	 * <li>polygon 内 terrain 部分の main fb depth: main world depth (= 雲問題回避)</li>
	 * <li>polygon 外 (= AABB 内 polygon 外): main world depth (= restore で復元済み)</li>
	 * <li>AABB 外: main world depth (= 触っていない)</li>
	 * </ul>
	 *
	 * <p>
	 * {@code rect} は {@link #restorePortalAabbDepth} と同じ全 portal 累積 union AABB を
	 * 渡す (= snapshot に depth=1.0 が積まれている可能性がある領域全部をカバーする)。
	 */
	private static void recoverSkyDepth(Minecraft client, ScreenRect rect) {
		if (!portalDepthSnapshotAvailable || rect == null) {
			skyDepthRecoverStatus = portalDepthSnapshotAvailable ? "no-rect" : "disabled";
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			skyDepthRecoverStatus = "no-mainfb";
			return;
		}
		int screenW = mainFb.width;
		int screenH = mainFb.height;
		int px = Math.max(0, rect.x);
		int py = Math.max(0, rect.y);
		int pxe = Math.min(screenW, rect.x + rect.w);
		int pye = Math.min(screenH, rect.y + rect.h);
		int rw = pxe - px;
		int rh = pye - py;
		if (rw <= 0 || rh <= 0) {
			skyDepthRecoverStatus = "rect-empty";
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			skyDepthRecoverStatus = "no-device";
			return;
		}
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			skyDepthRecoverStatus = "no-fb-views";
			return;
		}
		GpuTextureView snapshotView = PORTAL_DEPTH_SNAPSHOT.depthView();
		if (snapshotView == null) {
			skyDepthRecoverStatus = "no-snapshot-view";
			return;
		}
		com.mojang.blaze3d.textures.GpuSampler snapshotSampler;
		try {
			snapshotSampler = RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST);
		} catch (Throwable t) {
			skyDepthRecoverStatus = "no-sampler:" + t.getClass().getSimpleName();
			return;
		}
		if (snapshotSampler == null) {
			skyDepthRecoverStatus = "no-sampler-null";
			return;
		}

		// AABB rect → NDC への変換 (= clearMainFbDepth と同じ)。
		float ndcX0 = ((float) px / (float) screenW) * 2.0f - 1.0f;
		float ndcX1 = ((float) pxe / (float) screenW) * 2.0f - 1.0f;
		float ndcY0 = ((float) py / (float) screenH) * 2.0f - 1.0f;
		float ndcY1 = ((float) pye / (float) screenH) * 2.0f - 1.0f;

		ByteBufferBuilder allocator = null;
		BufferBuilder builder = null;
		MeshData built = null;
		try {
			allocator = ByteBufferBuilder.exactlySized(
					DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 6);
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			builder.addVertex(ndcX0, ndcY0, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX1, ndcY0, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX0, ndcY1, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX0, ndcY1, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX1, ndcY0, 0.0f).setColor(0, 0, 0, 0);
			builder.addVertex(ndcX1, ndcY1, 0.0f).setColor(0, 0, 0, 0);

			built = builder.build();
			if (built == null) {
				skyDepthRecoverStatus = "build-null";
				return;
			}

			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				skyDepthRecoverStatus = "build-null";
				return;
			}

			VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			CommandEncoder encoder = device.createCommandEncoder();
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalSkyDepthRecover",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(PortalSkyDepthRecoverPipeline.PIPELINE);
				RenderSystem.bindDefaultUniforms(pass);
				pass.bindTexture("PortalDepthSnapshot", snapshotView, snapshotSampler);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}

			skyDepthRecoverStatus = "ok " + rw + "x" + rh;
		} catch (Throwable t) {
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			skyDepthRecoverStatus = "recover-fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-pre30] sky depth recover failed: rect={},{} {}x{} err={}",
					px, py, rw, rh, t.toString());
		} finally {
			if (built != null) {
				try {
					built.close();
				} catch (Throwable ignored) {
				}
			}
			if (allocator != null) {
				try {
					allocator.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	/**
	 * v0.10.0-pre16 (Plan Z*): 各 portal 段の polygon mask + portal world rendering
	 * 完了後に呼んで、 polygon mask written area の **外** の main fb depth を 0.0 に
	 * reset する。 これで後続 grandchild の LESS depth test 「world.z &lt; existing」
	 * が「block area + AABB 外」 で fall し (= existing=0)、 grandchild が手前 block
	 * を隠す leak が解消する。
	 *
	 * <p>
	 * <strong>呼び出し前提</strong>:
	 * <ul>
	 * <li>{@link #snapshotPortalDepth}(client, rect) を直前に呼んで PORTAL_DEPTH_SNAPSHOT
	 * を up-to-date にしておくこと。 そうしないと polygon mask area の判定が前 frame
	 * の depth state で行われ、 誤判定で全 fragment が discard or 全 fragment 0 reset
	 * される。</li>
	 * <li>{@code rect} は portal の AABB rect (= polygon が含まれる範囲)。 NDC quad で
	 * 全 raster される。 fsh の discard で polygon mask area の判定が行われるため、
	 * AABB 範囲の正確さは leak prevention に直接影響しない (= polygon mask area
	 * は snap == V_d で判定される)。</li>
	 * </ul>
	 *
	 * <p>
	 * <strong>V_d encoding</strong>: vertex の Color.a に {@link PortalPolygonMaskPipeline}
	 * と同じ encoding (= {@code 255 - layerDepth}) を入れる。 fsh で {@code v_marker}
	 * として受け取り、 {@code abs(snap - v_marker) < 0.0005} で polygon mask area を
	 * 判定する。 epsilon=0.0005 は V_d 間 step 0.0039 (= 1/255) より十分小さく、
	 * floating point 誤差で誤判定されない。
	 *
	 * <p>
	 * <strong>fragment 単位 effect</strong>:
	 * <ul>
	 * <li>polygon mask area (= sky 部分、 snap=V_d): discard → V_d 維持 → 後続 child
	 * polygon mask の LESS test (V_d-1 &lt; V_d) で pass</li>
	 * <li>polygon mask area の中 block area (= portal world block で上書きされた、 snap
	 * &lt; V_d): gl_FragDepth=0 で reset → 後続 grandchild world rendering で LESS
	 * (world.z &lt; 0) が fall して描画されない (= leak 解消)</li>
	 * <li>AABB 内 polygon area の外 (= main world block etc、 snap が V_d と無関係):
	 * gl_FragDepth=0 で reset → 同上</li>
	 * <li>AABB 外: 本 quad は AABB rect なので raster されない (= 触らない)</li>
	 * </ul>
	 *
	 * <h2>pipeline state</h2>
	 * {@link PortalDepthMaskClearPipeline#PIPELINE} で LEQUAL_DEPTH_TEST + depth write
	 * on + color write off。 fragment.z=0 &le; existing で全 fragment が test を通過し、
	 * fsh の discard で gating する。
	 *
	 * @param client     {@link Minecraft} instance.
	 * @param rect       portal の AABB rect (= screen pixel coordinate)。 null or 0
	 *                   サイズなら早期 return。
	 * @param layerDepth recursion 深さ (= 0=root、 1=child、 2=grandchild、 ...)。
	 *                   {@link PortalPolygonMaskPipeline} と同じ encoding で V_d を計算
	 *                   する。 {@code Math.max(0, Math.min(254, layerDepth))} で clamp。
	 * @see PortalDepthMaskClearPipeline
	 * @see #snapshotPortalDepth(Minecraft, ScreenRect)
	 */
	private static void clearPolygonMaskExteriorDepth(Minecraft client, ScreenRect rect, int layerDepth) {
		if (!portalDepthSnapshotAvailable || rect == null) {
			depthMaskClearStatus = portalDepthSnapshotAvailable ? "no-rect" : "disabled";
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			depthMaskClearStatus = "no-mainfb";
			return;
		}
		int screenW = mainFb.width;
		int screenH = mainFb.height;
		int px = Math.max(0, rect.x);
		int py = Math.max(0, rect.y);
		int pxe = Math.min(screenW, rect.x + rect.w);
		int pye = Math.min(screenH, rect.y + rect.h);
		int rw = pxe - px;
		int rh = pye - py;
		if (rw <= 0 || rh <= 0) {
			depthMaskClearStatus = "rect-empty";
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			depthMaskClearStatus = "no-device";
			return;
		}
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			depthMaskClearStatus = "no-fb-views";
			return;
		}
		GpuTextureView snapshotView = PORTAL_DEPTH_SNAPSHOT.depthView();
		if (snapshotView == null) {
			depthMaskClearStatus = "no-snapshot-view";
			return;
		}
		com.mojang.blaze3d.textures.GpuSampler snapshotSampler;
		try {
			snapshotSampler = RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST);
		} catch (Throwable t) {
			depthMaskClearStatus = "no-sampler:" + t.getClass().getSimpleName();
			return;
		}
		if (snapshotSampler == null) {
			depthMaskClearStatus = "no-sampler-null";
			return;
		}

		// V_d encoding: PortalPolygonMaskPipeline と同じ alpha=255-layerDepth、
		// vsh の Color.a でそのまま v_marker として fsh に渡される。
		int alphaLevel = 255 - Math.max(0, Math.min(254, layerDepth));
		int alpha = Math.max(1, alphaLevel);

		float ndcX0 = ((float) px / (float) screenW) * 2.0f - 1.0f;
		float ndcX1 = ((float) pxe / (float) screenW) * 2.0f - 1.0f;
		float ndcY0 = ((float) py / (float) screenH) * 2.0f - 1.0f;
		float ndcY1 = ((float) pye / (float) screenH) * 2.0f - 1.0f;

		ByteBufferBuilder allocator = null;
		BufferBuilder builder = null;
		MeshData built = null;
		try {
			allocator = ByteBufferBuilder.exactlySized(
					DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 6);
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			builder.addVertex(ndcX0, ndcY0, 0.0f).setColor(0, 0, 0, alpha);
			builder.addVertex(ndcX1, ndcY0, 0.0f).setColor(0, 0, 0, alpha);
			builder.addVertex(ndcX0, ndcY1, 0.0f).setColor(0, 0, 0, alpha);
			builder.addVertex(ndcX0, ndcY1, 0.0f).setColor(0, 0, 0, alpha);
			builder.addVertex(ndcX1, ndcY0, 0.0f).setColor(0, 0, 0, alpha);
			builder.addVertex(ndcX1, ndcY1, 0.0f).setColor(0, 0, 0, alpha);

			built = builder.build();
			if (built == null) {
				depthMaskClearStatus = "build-null";
				return;
			}

			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				depthMaskClearStatus = "build-null";
				return;
			}

			VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			boolean debugViz = DEPTH_MASK_DEBUG_VIZ;
			CommandEncoder encoder = device.createCommandEncoder();
			try (RenderPass pass = encoder.createRenderPass(
					() -> debugViz ? "PortalDepthMaskClearDebug" : "PortalDepthMaskClear",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(debugViz
						? PortalDepthMaskClearDebugPipeline.PIPELINE
						: PortalDepthMaskClearPipeline.PIPELINE);
				RenderSystem.bindDefaultUniforms(pass);
				pass.bindTexture("PortalDepthSnapshot", snapshotView, snapshotSampler);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}

			depthMaskClearStatus = (debugViz ? "viz " : "ok ") + rw + "x" + rh + " V=" + alpha;
		} catch (Throwable t) {
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			depthMaskClearStatus = "fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-pre16] depth mask clear failed: rect={},{} {}x{} layer={} err={}",
					px, py, rw, rh, layerDepth, t.toString());
		} finally {
			if (built != null) {
				try {
					built.close();
				} catch (Throwable ignored) {
				}
			}
			if (allocator != null) {
				try {
					allocator.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	public static String depthMaskClearStatus() {
		return depthMaskClearStatus;
	}

	/**
	 * v0.9.11-pre10 (K-δ-step1 (e)): main fb の depth attachment に portal polygon の
	 * 内部のみ {@code depth=1.0} (= 一番遠) を書き込む。
	 *
	 * <p>
	 * 必ず {@link #clearMainFbDepth} の **直後** + portal world rendering の **直前**
	 * に呼ぶこと。 全画面 depth=0.0 の状態から、 portal の 4 corner で形成される quad
	 * を「polygon mask pipeline」 で書き込んで polygon 内のみ depth=1.0 にする。 これで
	 * 後段 portal world rendering の LESS depth test は:
	 * <ul>
	 * <li>polygon 内 (depth=1.0): 仮想カメラ視点 fragment depth &lt; 1.0 → 通過 → 描画</li>
	 * <li>polygon 外 (depth=0.0): fragment depth &gt; 0 → discard</li>
	 * </ul>
	 *
	 * <h2>NDC 投影</h2>
	 * 各 portal の 4 corner を world space で取得し、 player camera の MVP で NDC に
	 * 投影する (= {@link #computePortalScreenUnion} と同じ camera-relative path)。 vertex
	 * shader は MVP transform を bypass して NDC を直接受け取り、 z=1.0 を出力する
	 * (= {@link PortalPolygonMaskPipeline} の portal_polygon_mask.vsh)。
	 *
	 * <h2>部分 visible (= corner が camera 平面を跨ぐ) portal の暫定処理</h2>
	 * 4 corner のうち 1 つでも {@code clip.w &le; 0} の portal は polygon mask を作れない
	 * (= NDC 投影が壊れる)。 暫定で「部分 visible portal が 1 個でも存在する場合は全画面
	 * quad で polygon mask を fallback 描画」 する。 これは {@link #computePortalScreenUnion}
	 * の「visibleCorners &lt; total → 全画面 portal 領域扱い」 と整合する暫定挙動で、
	 * portal がカメラのすぐ前にある状況でも portal world が見える状態を維持する。 step2 で
	 * proper な near-plane polygon clipping に置き換える。
	 */
	/**
	 * v0.9.11-pre26: per-portal 描画 paradigm 用に generalize した版。
	 *
	 * <p>
	 * {@code portals} に渡された portal の polygon のみ depth=1.0 で書く。
	 * 他 portal の polygon depth は触らないため、 各 portal の portal world
	 * rendering が他 portal の polygon 領域に漏れる問題 (= 「片方が画面中央、
	 * もう片方が画面端」 で端の portal にジャギー/2 重描画) を構造的に防ぐ。
	 *
	 * <h2>v0.10.0-pre1: override 引数</h2>
	 * 再帰描画では「親 virtualCamera 視点で polygon を screen 投影」 する必要がある。
	 * {@code camPosOverride} / {@code modelViewOverride} に non-null を渡すと、
	 * {@link WorldRendererArgsCache} の main camera ではなく引数の値を使う。
	 * いずれかが null なら従来通り main camera で投影。 projection は
	 * {@link RenderSystem#bindDefaultUniforms(RenderPass)} 経由で active なものを
	 * pickup するため、 caller が事前に base projection を設定しておく前提
	 * (= recursion 段では親段が既に setProjectionMatrix(base) を完了)。
	 */
	/**
	 * v0.10.0-pre6: portal polygon mask 描画。
	 *
	 * <p>
	 * {@code recursive=false} (= root depth=0) では {@link PortalPolygonMaskPipeline}
	 * (= GREATER test、 depth-write on) を使う。 事前に AABB clear で depth=0 にした
	 * 上で polygon area に depth=1.0 + sky color を書く。 Color.a=255 → marker=1.0。
	 *
	 * <p>
	 * {@code recursive=true} (= child depth>=1 / leaf fallback) では
	 * {@link PortalPolygonMaskRecursePipeline} (= LESS test、 depth-write on) を
	 * 使う。 layer-specific marker depth を Color.a に encode して渡し
	 * (= 255 - layerDepth)、 vsh で gl_FragCoord.z = Color.a (= 1.0 - layerDepth/255)
	 * を書く。 LESS test → fragment.z=V_i < current=V_{i-1} で 親 polygon area marker
	 * のみ通る → AND 制約が階層的に成立。 portal world rendering 側で depth-write
	 * off にすることで marker が保持される。 呼出側は {@code clearMainFbDepth}
	 * を **skip** していること。
	 *
	 * @param layerDepth 0 = root、 1 以上 = child / grandchild / ...。 recursive=true の
	 *                   場合のみ意味を持つ (= 1 以上を渡す)。 recursive=false では
	 *                   無視される。
	 */
	private static void writePortalPolygonMask(Minecraft client, Iterable<PortalData> portals,
			Vec3 camPosOverride, Matrix4f modelViewOverride, boolean recursive, int layerDepth) {
		portalPolygonMaskTrianglesEmitted = 0;
		portalPolygonMaskPortalsCovered = 0;
		portalPolygonMaskFallbackUsed = false;

		if (!mainFbBackupAvailable) {
			portalPolygonMaskStatus = "disabled";
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			portalPolygonMaskStatus = "no-mainfb";
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			portalPolygonMaskStatus = "no-device";
			return;
		}
		// v0.9.11-pre28 (sky 透明 fix): pre27 まで `mainFb.getColorAttachmentView()` で
		// **main fb の color attachment** に直接 sky color を書いていたが、 shader pack ON
		// 環境では portal world rendering (= drawLayerPass / PortalEntityRenderer /
		// PortalCelestialRenderer) は `RenderSystem.outputColorTextureOverride` (=
		// shader
		// pack の gbuffer) に書く paradigm のため、 polygon mask の sky color が gbuffer に
		// 入らず main fb のみに書かれる。 結果、 shader pack の composite が gbuffer を見
		// て「ここは何も描画されていない sky」 と判定 → main world camera 視点の background
		// (= portal A の後ろの block) で塗り替え、 polygon 内の sky 部分が「main world の
		// block と完全に同じ色」 で見える現象が発生 (ライさん pre27 検証)。
		//
		// 修正: portal world rendering と同じ output view (= override 優先) に統一。
		// shader pack OFF (= override null) では従来通り main fb 直接書きで挙動不変。
		// shader pack ON では gbuffer に sky color が入り、 composite を経て main fb に
		// 出力される (= sky 部分に #404460 が正しく表示される)。
		//
		// pre23 (Plan G): outDepth は main fb depth attachment が基本。 pre21〜pre22 では
		// 専用 depth texture を使っていたが、 異なる FBO 由来の attach 組み合わせで
		// portal world LESS test が機能しなかった。 描画完了後に AABB 内の depth は
		// restorePortalAabbDepth で元 main world depth に戻されるので、 shader pack
		// post-process は雲を正しく再描画できる。 ただし shader pack が depth override を
		// 立てる稀なケースに備え、 同じ override 優先 helper を経由する (= portal world
		// rendering と一致)。
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			portalPolygonMaskStatus = "no-fb-views";
			return;
		}

		// pre14: vsh で vanilla uniform (= ProjMat / ModelViewMat) を直接使うため、
		// CPU 側で mvp を取得する必要は無い。 必要なのは camera-relative world
		// 座標を作るための camPos のみ。
		// pre20 重要修正: ただし下流の uniform は **明示 bind** が必要。 pre19
		// まで polygon mask の RenderPass は `setUniform("DynamicTransforms",
		// ...)` / `setUniform("Projection", ...)` を呼んでいなかった。 結果、
		// vsh の `ProjMat` / `ModelViewMat` は GPU 上で「最後に書き込まれた
		// UBO スライス」 を参照し、 これが frame 内のどこで書かれたかに
		// 依存して不安定 (= Iris/translucent/particle 等の直前描画に
		// 引きずられる)。 これが「同じ HUD のまま距離次第で描画が消える」
		// 症状の根本原因と思われる。 pre20 では `WorldRendererArgsCache.modelView()`
		// を {@link DynamicUniforms#write} に書き込んで `DynamicTransforms`
		// に bind し、 `RenderSystem.getProjectionMatrixBuffer()` を `Projection`
		// に bind する (= SimplePortalWorldRenderer.drawLayerPass や
		// PortalCelestialRenderer と同じ pattern)。
		// v0.10.0-pre1: override (= 再帰描画) 経路を最優先で処理。 main camera
		// 経路はそれ以外で WorldRendererArgsCache から取得。
		Vec3 camPos;
		Matrix4f modelView;
		if (camPosOverride != null && modelViewOverride != null) {
			camPos = camPosOverride;
			modelView = modelViewOverride;
		} else {
			if (!WorldRendererArgsCache.isReady()) {
				portalPolygonMaskStatus = "no-cache";
				return;
			}
			Camera camera = WorldRendererArgsCache.camera();
			modelView = WorldRendererArgsCache.modelView();
			if (camera == null || modelView == null) {
				portalPolygonMaskStatus = "no-camera";
				return;
			}
			camPos = camera.position();
		}

		// pre14: 全 portal の 4 corner を camera-relative world coord で vertex
		// buffer に積むだけ。 vsh が `ProjMat * ModelViewMat * Position` で
		// clip-space に投影し、 GPU の clip pipeline が camera 後方の vertex
		// を自動で剥がす (= CPU 側の前方判定や fallback 全画面 quad は不要)。
		// pre16 DIAGNOSTIC: polygon mask の color を **debug grey hardcoded** に
		// する。 pre15 では SimplePortalWorldRenderer.lastSkyColor() を使っていたが、
		// portal world が真夜中の場合 sky color が #FF000000 (= 真っ黒) になり、
		// 「polygon 内に portal world の景色 (= block / entity / 太陽月) が
		// 描画されているか」 を視覚的に切り分け不能だった。 切り分け確認後
		// に再度 dynamic sky color に戻す (or sky を別 RenderPass で描画する
		// paradigm に進化させる)。
		int skyR = 0x40;
		int skyG = 0x44;
		int skyB = 0x60;
		// v0.10.0-pre6: Color.a に layer-specific marker depth を encode する。
		// vsh で gl_FragCoord.z = Color.a に強制マップされる (= NDC.z = Color.a*2-1)。
		// root (layerDepth<=0): Color.a=255 → marker=1.0 (= 既存 GREATER test と整合)
		// child (layerDepth>=1): Color.a=255-layerDepth → marker=(255-layerDepth)/255。
		//   layer 1 → 254/255 ≈ 0.9961、 layer 2 → 253/255 ≈ 0.9922、 ...
		// LESS test で fragment.z=V_i < current=V_{i-1} で通る → 親 polygon area
		// marker (= V_{i-1}) のみ通る。
		int skyA;
		if (recursive) {
			int alphaLevel = 255 - Math.max(0, Math.min(254, layerDepth));
			skyA = Math.max(1, alphaLevel);
		} else {
			skyA = 0xFF;
		}

		int portalsTotal = 0;
		int portalsCovered = 0;
		ByteBufferBuilder allocator = null;
		BufferBuilder builder = null;
		MeshData built = null;
		try {
			allocator = ByteBufferBuilder.exactlySized(
					DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 6 * 16);
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);

			for (PortalData portal : portals) {
				if (portal.linkedPortalId().isEmpty()) {
					continue;
				}
				portalsTotal++;
				Vec3 hwVec = portal.right().scale(portal.width() * 0.5);
				Vec3 hhVec = portal.up().scale(portal.height() * 0.5);
				Vec3 c = portal.center();
				Vec3[] corners = new Vec3[] {
						c.add(hhVec).subtract(hwVec),
						c.add(hhVec).add(hwVec),
						c.subtract(hhVec).subtract(hwVec),
						c.subtract(hhVec).add(hwVec),
				};
				float[] lx = new float[4];
				float[] ly = new float[4];
				float[] lz = new float[4];
				for (int i = 0; i < 4; i++) {
					lx[i] = (float) (corners[i].x - camPos.x);
					ly[i] = (float) (corners[i].y - camPos.y);
					lz[i] = (float) (corners[i].z - camPos.z);
				}
				builder.addVertex(lx[0], ly[0], lz[0]).setColor(skyR, skyG, skyB, skyA);
				builder.addVertex(lx[2], ly[2], lz[2]).setColor(skyR, skyG, skyB, skyA);
				builder.addVertex(lx[1], ly[1], lz[1]).setColor(skyR, skyG, skyB, skyA);
				builder.addVertex(lx[1], ly[1], lz[1]).setColor(skyR, skyG, skyB, skyA);
				builder.addVertex(lx[2], ly[2], lz[2]).setColor(skyR, skyG, skyB, skyA);
				builder.addVertex(lx[3], ly[3], lz[3]).setColor(skyR, skyG, skyB, skyA);
				portalsCovered++;
			}

			built = builder.build();
			if (built == null) {
				portalPolygonMaskStatus = portalsTotal == 0 ? "no-portal" : "no-triangles";
				return;
			}
			if (portalsCovered == 0) {
				portalPolygonMaskStatus = "no-portal";
				return;
			}

			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				portalPolygonMaskStatus = "build-null";
				return;
			}

			VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			// pre20: DynamicTransforms に「player camera rotation =
			// WorldRendererArgsCache.modelView()」
			// を明示的に write して bind。 ColorModulator / ModelOffset / TextureMat は
			// identity (= polygon mask の vsh は使わない、 fsh は vertex color を直接出力)。
			//
			// Projection / Globals / Fog は {@code bindDefaultUniforms} で
			// RenderSystem の global state からまとめて bind する (= vanilla の
			// `getProjectionMatrixBuffer()` 等が既に basicProjectionMatrix を
			// 指しているはず、 これは {@link WorldRendererArgsCache#projection()}
			// と同一 matrix を表すスライス)。 polygon mask の shader は
			// `Projection` のみ実用するが、 snippet が他 UBO を declare している
			// 場合に備えて bind しておく方が安全。
			DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
			GpuBufferSlice transformsSlice = uniforms.writeTransform(
					modelView,
					new Vector4f(1.0f, 1.0f, 1.0f, 1.0f),
					new Vector3f(0.0f, 0.0f, 0.0f),
					new Matrix4f());

			CommandEncoder encoder = device.createCommandEncoder();
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalPolygonMask",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(recursive
						? PortalPolygonMaskRecursePipeline.PIPELINE
						: PortalPolygonMaskPipeline.PIPELINE);
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transformsSlice);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}

			portalPolygonMaskTrianglesEmitted = indexCount / 3;
			portalPolygonMaskPortalsCovered = portalsCovered;
			portalPolygonMaskStatus = "ok-" + portalsCovered + "portal" + (portalsCovered == 1 ? "" : "s");
		} catch (Throwable t) {
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			portalPolygonMaskStatus = "mask-fail:" + t.getClass().getSimpleName()
					+ "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-step1(e)] polygon mask draw failed: {}", t.toString());
		} finally {
			if (built != null) {
				try {
					built.close();
				} catch (Throwable ignored) {
				}
			}
			if (allocator != null) {
				try {
					allocator.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	/**
	 * v0.10.0-pre20 (Plan B Phase 2): portal RT を main fb の polygon area に
	 * composite する (= 戦略 2: depth + color copy back)。
	 *
	 * <p>
	 * Phase 1 で portal world を {@link PortalRenderTarget} に rendering する
	 * mechanism が完成した。 本 method はその完了後に呼ばれ、 portal の 4 corner
	 * を MVP transform で main fb に raster しつつ、 fragment shader で portal RT
	 * (= 同 size full screen color + depth) を {@code gl_FragCoord.xy} 経由で
	 * sample し、 main fb の color attachment と depth attachment 両方を上書き
	 * する。
	 *
	 * <p>
	 * Complementary Unbound r5.7.1 の {@code program/deferred1.glsl} は
	 * {@code z0 < 1.0} で「地表 path」 (= SSAO + deferredMaterials + 地形フォグ
	 * + 反射) に分岐するため、 portal area の main fb depth を portal world
	 * block.z で上書きすると shader pack が portal area を block surface として
	 * 処理する (= K-δ paradigm の effect を RT 経由で再現)。
	 *
	 * <p>
	 * polygon area の判定は GL の primitive raster (= portal の 4 corner で
	 * 構成される quad の inside) で行うため、 K-δ paradigm のような sliver
	 * problem は発生しない (= writePortalPolygonMask と同じ paradigm)。
	 *
	 * @see PortalCompositePipeline
	 */
	private static void compositePortalRT(Minecraft client, PortalData portal,
			Vec3 camPos, Matrix4f modelView, PortalRenderTarget target) {
		if (target == null || !target.isReady()) {
			compositeStatus = "no-target";
			return;
		}
		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			compositeStatus = "no-mainfb";
			return;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			compositeStatus = "no-device";
			return;
		}
		// composite は render() の **外** で呼ばれるため、 ACTIVE_RT は null →
		// mainOutputColorView() / mainOutputDepthView() は main fb (= shader pack
		// override 優先) の view を返す。 portal RT を sample しながら main fb に
		// 出力するのが Phase 2 の core。
		GpuTextureView outColor = SimplePortalWorldRenderer.mainOutputColorView();
		GpuTextureView outDepth = SimplePortalWorldRenderer.mainOutputDepthView();
		if (outColor == null || outDepth == null) {
			compositeStatus = "no-fb-views";
			return;
		}
		GpuTextureView srcColor = target.colorView();
		GpuTextureView srcDepth = target.depthView();
		if (srcColor == null || srcDepth == null) {
			compositeStatus = "no-rt-views";
			return;
		}
		com.mojang.blaze3d.textures.GpuSampler sampler;
		try {
			sampler = RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST);
		} catch (Throwable t) {
			compositeStatus = "no-sampler:" + t.getClass().getSimpleName();
			return;
		}
		if (sampler == null) {
			compositeStatus = "no-sampler-null";
			return;
		}

		ByteBufferBuilder allocator = null;
		BufferBuilder builder = null;
		MeshData built = null;
		try {
			allocator = ByteBufferBuilder.exactlySized(
					DefaultVertexFormat.POSITION_COLOR.getVertexSize() * 6);
			builder = new BufferBuilder(allocator,
					VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);

			Vec3 hwVec = portal.right().scale(portal.width() * 0.5);
			Vec3 hhVec = portal.up().scale(portal.height() * 0.5);
			Vec3 c = portal.center();
			Vec3[] corners = new Vec3[] {
					c.add(hhVec).subtract(hwVec),
					c.add(hhVec).add(hwVec),
					c.subtract(hhVec).subtract(hwVec),
					c.subtract(hhVec).add(hwVec),
			};
			float[] lx = new float[4];
			float[] ly = new float[4];
			float[] lz = new float[4];
			for (int i = 0; i < 4; i++) {
				lx[i] = (float) (corners[i].x - camPos.x);
				ly[i] = (float) (corners[i].y - camPos.y);
				lz[i] = (float) (corners[i].z - camPos.z);
			}
			// Color は dummy (= 全 channel 255)、 fsh では使わない。
			builder.addVertex(lx[0], ly[0], lz[0]).setColor(255, 255, 255, 255);
			builder.addVertex(lx[2], ly[2], lz[2]).setColor(255, 255, 255, 255);
			builder.addVertex(lx[1], ly[1], lz[1]).setColor(255, 255, 255, 255);
			builder.addVertex(lx[1], ly[1], lz[1]).setColor(255, 255, 255, 255);
			builder.addVertex(lx[2], ly[2], lz[2]).setColor(255, 255, 255, 255);
			builder.addVertex(lx[3], ly[3], lz[3]).setColor(255, 255, 255, 255);

			built = builder.build();
			if (built == null) {
				compositeStatus = "build-null";
				return;
			}
			MeshData.DrawState params = built.drawState();
			int indexCount = params.indexCount();
			VertexFormat.Mode drawMode = params.mode();
			if (indexCount <= 0) {
				compositeStatus = "build-null";
				return;
			}

			VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
			GpuBuffer vertexBuffer = format.uploadImmediateVertexBuffer(built.vertexBuffer());
			RenderSystem.AutoStorageIndexBuffer sharedIndices = RenderSystem.getSequentialBuffer(drawMode);
			GpuBuffer indexBuffer = sharedIndices.getBuffer(indexCount);
			VertexFormat.IndexType indexType = sharedIndices.type();

			DynamicUniforms uniforms = RenderSystem.getDynamicUniforms();
			GpuBufferSlice transformsSlice = uniforms.writeTransform(
					modelView,
					new Vector4f(1.0f, 1.0f, 1.0f, 1.0f),
					new Vector3f(0.0f, 0.0f, 0.0f),
					new Matrix4f());

			CommandEncoder encoder = device.createCommandEncoder();
			try (RenderPass pass = encoder.createRenderPass(
					() -> "PortalComposite",
					outColor, OptionalInt.empty(),
					outDepth, OptionalDouble.empty())) {
				pass.setPipeline(PortalCompositePipeline.PIPELINE);
				ScreenRect scissor = currentScissor();
				if (scissor != null) {
					pass.enableScissor(scissor.x(), scissor.y(), scissor.w(), scissor.h());
				}
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", transformsSlice);
				pass.bindTexture("PortalRTColor", srcColor, sampler);
				pass.bindTexture("PortalRTDepth", srcDepth, sampler);
				pass.setVertexBuffer(0, vertexBuffer);
				pass.setIndexBuffer(indexBuffer, indexType);
				pass.drawIndexed(0, 0, indexCount, 1);
			}
			compositeStatus = "ok";
		} catch (Throwable t) {
			String msg = t.getMessage();
			if (msg == null) {
				msg = "";
			} else if (msg.length() > 64) {
				msg = msg.substring(0, 64);
			}
			compositeStatus = "fail:" + t.getClass().getSimpleName() + "(" + msg + ")";
			RenderingPortalMod.LOGGER.warn("[Plan B Phase 2] composite failed: {}", t.toString());
		} finally {
			if (built != null) {
				try {
					built.close();
				} catch (Throwable ignored) {
				}
			}
			if (allocator != null) {
				try {
					allocator.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	public static String compositeStatus() {
		return compositeStatus;
	}

	private static volatile String compositeStatus = "n/a";

	public static int lastPortalRectX() {
		return lastPortalRectX;
	}

	public static int lastPortalRectY() {
		return lastPortalRectY;
	}

	public static int lastPortalRectW() {
		return lastPortalRectW;
	}

	public static int lastPortalRectH() {
		return lastPortalRectH;
	}

	/**
	 * v0.9.11-pre5 (K-δ-step1 (c)): portal 描画後に portal 領域外を main fb に復元する。
	 *
	 * <p>
	 * paradigm:
	 * <ol>
	 * <li>全 linked portal について outline 4 corner を world → screen-space に投影
	 * <li>全 portal の bounding rectangle の union (= overall portal region) を計算
	 * <li>portal region が空 (= portal 全部 camera 後方) なら全画面 backup を blit
	 * <li>portal region が画面全体なら復元 skip
	 * <li>それ以外は portal region の上 / 下 / 左 / 右 の 4 矩形を
	 * {@code copyTextureToTexture} で backup → main fb に 4 回コピー
	 * </ol>
	 *
	 * <p>
	 * scissor / shader 改変は一切不要。 GL state も触らない。 純粋 Java で完結。
	 *
	 * <p>
	 * 注意: portal が L 字型等の非凸形状の場合は bounding rectangle で過剰に
	 * 広く portal world 領域が取られる (= portal 領域外が portal world になる)。
	 * v0.9.11 では受容、 step2 / v0.9.12+ で対応。
	 *
	 * <p>
	 * v0.9.11-pre24 (Plan T): AABB は呼出元から渡される (= 重複計算を避ける)。
	 * また AABB 外の depth は portal mod が一切変更しないため、 4 rect 復元では
	 * color のみ復元する (= depth は元 main world depth のまま、 backup と同じ)。
	 *
	 * @param rect portal の screen-space AABB (GL pixel 座標、 下原点)。 null の場合は
	 *             portal が見えない (= 全画面復元)。
	 */
	private static void restoreMainFramebufferOutsideRegion(Minecraft client, ScreenRect rect) {
		if (!mainFbBackupAvailable) {
			mainFbRestoreStatus = "disabled";
			lastPortalRectX = lastPortalRectY = lastPortalRectW = lastPortalRectH = 0;
			return;
		}

		RenderTarget mainFb = client.getMainRenderTarget();
		if (mainFb == null) {
			mainFbRestoreStatus = "no-mainfb";
			return;
		}
		int screenW = mainFb.width;
		int screenH = mainFb.height;
		if (screenW <= 0 || screenH <= 0) {
			mainFbRestoreStatus = "size=0";
			return;
		}

		if (rect == null) {
			mainFbRestoreStatus = "no-portal-visible";
			lastPortalRectX = lastPortalRectY = lastPortalRectW = lastPortalRectH = 0;
			restoreFullScreen(client, mainFb, screenW, screenH);
			return;
		}

		lastPortalRectX = rect.x;
		lastPortalRectY = rect.y;
		lastPortalRectW = rect.w;
		lastPortalRectH = rect.h;

		if (rect.x <= 0 && rect.y <= 0
				&& rect.x + rect.w >= screenW && rect.y + rect.h >= screenH) {
			mainFbRestoreStatus = "full-region";
			return;
		}

		restoreFourRectsAroundPortal(client, mainFb, rect, screenW, screenH);
	}

	private static void restoreFullScreen(Minecraft client, RenderTarget mainFb,
			int screenW, int screenH) {
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			mainFbRestoreStatus = "no-device";
			return;
		}
		GpuTexture srcC = MAIN_FB_BACKUP.colorTexture();
		GpuTexture dstC = mainFb.getColorTexture();
		if (srcC == null || dstC == null) {
			mainFbRestoreStatus = "tex-null";
			return;
		}
		try {
			CommandEncoder encoder = device.createCommandEncoder();
			// pre24 (Plan T): portal が画面に見えない (= AABB なし) ケースは
			// portal mod 描画で何も上書きされていないが、 安全のため color を全画面復元する。
			// depth は portal mod が触っていないので復元不要。
			encoder.copyTextureToTexture(srcC, dstC, 0, 0, 0, 0, 0, screenW, screenH);
			mainFbRestoreStatus = "fullscreen";
		} catch (Throwable t) {
			mainFbRestoreStatus = "restore-fail:" + t.getClass().getSimpleName();
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-step1(c)] full-screen restore failed: {}", t.toString());
		}
	}

	private static void restoreFourRectsAroundPortal(Minecraft client, RenderTarget mainFb,
			ScreenRect rect, int screenW, int screenH) {
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			mainFbRestoreStatus = "no-device";
			return;
		}
		GpuTexture srcC = MAIN_FB_BACKUP.colorTexture();
		GpuTexture dstC = mainFb.getColorTexture();
		if (srcC == null || dstC == null) {
			mainFbRestoreStatus = "tex-null";
			return;
		}

		// pre24 (Plan T): AABB 外の depth は portal mod が一切変更していない
		// (= clearMainFbDepth は AABB 内のみ depth=0 を書く)。 そのため AABB 外の
		// 4 rect 復元では color のみ復元すれば十分 (= depth は backup と同じ値の
		// まま)。 これにより copyTextureToTexture 呼び出しが半減し、 GPU 負荷も
		// 軽減される。
		int px = Math.max(0, rect.x);
		int py = Math.max(0, rect.y);
		int pxe = Math.min(screenW, rect.x + rect.w);
		int pye = Math.min(screenH, rect.y + rect.h);

		try {
			CommandEncoder encoder = device.createCommandEncoder();
			int restored = 0;

			if (py > 0) {
				encoder.copyTextureToTexture(srcC, dstC, 0, 0, 0, 0, 0, screenW, py);
				restored++;
			}
			if (pye < screenH) {
				encoder.copyTextureToTexture(srcC, dstC, 0, 0, pye, 0, pye, screenW, screenH - pye);
				restored++;
			}
			if (px > 0 && pye > py) {
				encoder.copyTextureToTexture(srcC, dstC, 0, 0, py, 0, py, px, pye - py);
				restored++;
			}
			if (pxe < screenW && pye > py) {
				encoder.copyTextureToTexture(srcC, dstC, 0, pxe, py, pxe, py, screenW - pxe, pye - py);
				restored++;
			}

			mainFbRestoreStatus = "restored:" + restored;
		} catch (Throwable t) {
			mainFbRestoreStatus = "restore-fail:" + t.getClass().getSimpleName();
			RenderingPortalMod.LOGGER.warn(
					"[K-δ-step1(c)] 4-rect restore failed: rect={},{} {}x{} screen={}x{} err={}",
					rect.x, rect.y, rect.w, rect.h, screenW, screenH, t.toString());
		}
	}

	/**
	 * 全 linked portal の outline 4 corner を world → screen-space (GL pixel 座標、
	 * 下原点) に投影し、 全 portal を含む最小の axis-aligned bounding rectangle
	 * を返す。 全 portal が camera 後方なら null を返す。
	 *
	 * <p>
	 * GL pixel 座標 (= {@code copyTextureToTexture} 互換) で返す:
	 * +X = 画面右、 +Y = 画面上 (= bottom-up)。
	 */
	private static ScreenRect computePortalScreenUnion(Minecraft client,
			int screenW, int screenH) {
		return computePortalScreenRect(client, screenW, screenH,
				PortalClientManager.getLinkedPortals(), true, null, null);
	}

	/**
	 * v0.10.0-pre1: 再帰描画用に「指定 camera (= 親 virtualCamera) 視点で polygon
	 * AABB を計算」 する entry point。 {@code camPosOverride} と {@code mvpOverride}
	 * を non-null で渡すと、 {@link WorldRendererArgsCache} の main camera を
	 * 使わずに引数で計算する。
	 */
	private static ScreenRect computePortalScreenRectFor(Minecraft client,
			int screenW, int screenH, Iterable<PortalData> portals,
			Vec3 camPosOverride, Matrix4f mvpOverride) {
		return computePortalScreenRect(client, screenW, screenH, portals, false,
				camPosOverride, mvpOverride);
	}

	/**
	 * v0.9.11-pre26: per-portal 描画 paradigm 用に generalize した版。
	 *
	 * <p>
	 * {@code portals} に渡された portal だけで AABB を計算する。 {@code updateHud}
	 * が {@code true} の場合のみ HUD 用の統計フィールドを上書きする (= per-portal
	 * 呼び出しでは {@code false} にして全 portal union の統計を残す)。
	 *
	 * <h2>v0.10.0-pre1: override 対応</h2>
	 * 再帰描画では「親 virtualCamera 視点で polygon AABB」 を計算する必要がある。
	 * {@code camPosOverride} と {@code mvpOverride} に non-null を渡せば、
	 * {@link WorldRendererArgsCache} の main camera ではなく引数の値で投影する。
	 * いずれかが null の場合は従来通り main camera で投影。
	 */
	private static ScreenRect computePortalScreenRect(Minecraft client,
			int screenW, int screenH, Iterable<PortalData> portals, boolean updateHud,
			Vec3 camPosOverride, Matrix4f mvpOverride) {
		// v0.9.11-pre26: per-portal も generalize した body。 updateHud=false の場合
		// HUD 用の static field は触らない (= per-portal 呼び出しが全 portal union の
		// 統計を上書きしないようにする)。
		Camera camera;
		Matrix4f mvp = null;
		String mvpSource;
		// v0.10.0-pre1: override 経路 (= 再帰描画) を最優先で処理。 main camera
		// 経由の WorldRendererArgsCache は触らずに引数の値で投影。
		if (camPosOverride != null && mvpOverride != null) {
			return projectPortalCornersToScreenRect(
					portals, screenW, screenH, mvpOverride, camPosOverride, updateHud, "override");
		}
		// v0.9.11-pre19 重要修正: WorldRendererArgsCache.mvpMatrix() は名前に
		// 反して **MVP ではなく clean projection (= vanilla `projectionMatrix`
		// = `getProjectionMatrix(g)` = `getBasicProjectionMatrix(g)`)**。
		// vanilla 1.21.11 の WorldRenderer.render(... posMat, basicProj, projMat,
		// ...) のうち、 captures した 3rd matrix arg `projectionMatrix` は
		// **frustum culling 用の clean projection** で modelView 成分を含まない。
		// (= 関数名は `projectionMatrix` だが MVP ではなく単なる projection。)
		//
		// pre18 まで cached path で `mvp = mvpMatrix()` (= clean projection) を
		// 使っていたが、 これは camera rotation を適用しないため:
		// - 視線方向次第で clip.w の符号が反転 → vis=0/N と vis=N/N が
		// player の向きで切り替わる。
		// - 正面・距離あり で [fullscreen] になる (= 全 corner が w<0 と
		// 判定される向きで起きる)。
		// - vis=N/N でも clip.x/y が wrong → AABB が GPU 描画 polygon の
		// 位置と一致せず、 polygon の一部が main world で上書きされる
		// (= 「上半分しか見えない」)。
		//
		// pre19 では cached path を削除し、 常に `projection * modelView` を
		// 計算する (= GPU の `ProjMat × ModelViewMat × Position` と一致)。
		// `projection` = vanilla `basicProjectionMatrix` (= `basicProj × matrixStack`,
		// view-bobbing 込み)、 `modelView` = vanilla `positionMatrix` (= camera
		// rotation only, no translation)。 portal corners は camera-relative
		// (= corner.world - camPos) で渡すと、 `proj × mv × camera_relative`
		// = clip-space (correct)。
		if (WorldRendererArgsCache.isReady()) {
			camera = WorldRendererArgsCache.camera();
			Matrix4f mv = WorldRendererArgsCache.modelView();
			Matrix4f proj = WorldRendererArgsCache.projection();
			if (mv != null && proj != null) {
				mvp = new Matrix4f(proj).mul(mv);
				mvpSource = "proj*mv";
			} else {
				mvpSource = "no-mv-or-proj";
			}
		} else {
			camera = client.gameRenderer != null ? client.gameRenderer.getMainCamera() : null;
			mvpSource = "none";
		}
		if (camera == null) {
			if (updateHud) {
				screenUnionMvpSource = "no-camera";
				screenUnionVisibleCorners = 0;
				screenUnionTotalCorners = 0;
				screenUnionSampleClipW = 0.0f;
			}
			return null;
		}
		if (mvp == null) {
			if (updateHud) {
				screenUnionMvpSource = mvpSource;
				screenUnionVisibleCorners = 0;
				screenUnionTotalCorners = 0;
				screenUnionSampleClipW = 0.0f;
			}
			return null;
		}
		Vec3 camPos = camera.position();
		return projectPortalCornersToScreenRect(portals, screenW, screenH, mvp, camPos,
				updateHud, mvpSource);
	}

	/**
	 * v0.10.0-pre1: corner projection + AABB 計算 + HUD 統計の helper。
	 * {@link #computePortalScreenRect} の main camera 経路と override (= 再帰描画)
	 * 経路で共有する。 mvp と camPos は caller が決定済みの想定 (= main camera
	 * から計算 / parent virtualCamera から計算)。
	 */
	private static ScreenRect projectPortalCornersToScreenRect(Iterable<PortalData> portals,
			int screenW, int screenH, Matrix4f mvp, Vec3 camPos,
			boolean updateHud, String mvpSource) {
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		boolean any = false;
		int totalCorners = 0;
		int visibleCorners = 0;
		int visibleWorld = 0;
		int visibleLocal = 0;
		int offLeft = 0;
		int offRight = 0;
		int offTop = 0;
		int offBottom = 0;
		float sampleClipW = 0.0f;
		float sampleClipWWorld = 0.0f;
		String portalGeom = "no-portal";
		boolean firstPortal = true;

		for (PortalData portal : portals) {
			if (portal.linkedPortalId().isEmpty()) {
				continue;
			}
			Vec3 hwVec = portal.right().scale(portal.width() * 0.5);
			Vec3 hhVec = portal.up().scale(portal.height() * 0.5);
			Vec3 c = portal.center();
			if (firstPortal) {
				portalGeom = String.format("c=%.1f,%.1f,%.1f w=%.1f h=%.1f",
						c.x, c.y, c.z, portal.width(), portal.height());
				firstPortal = false;
			}
			Vec3[] corners = new Vec3[] {
					c.add(hhVec).subtract(hwVec),
					c.add(hhVec).add(hwVec),
					c.subtract(hhVec).subtract(hwVec),
					c.subtract(hhVec).add(hwVec),
			};

			for (Vec3 corner : corners) {
				totalCorners++;

				// path A: world position 直接
				Vector4f clipWorld = new Vector4f(
						(float) corner.x, (float) corner.y, (float) corner.z, 1.0f);
				mvp.transform(clipWorld);
				sampleClipWWorld = clipWorld.w;
				if (clipWorld.w > 1.0e-4f) {
					visibleWorld++;
				}

				// path B: camera-relative
				double lx = corner.x - camPos.x;
				double ly = corner.y - camPos.y;
				double lz = corner.z - camPos.z;
				Vector4f clipLocal = new Vector4f((float) lx, (float) ly, (float) lz, 1.0f);
				mvp.transform(clipLocal);
				sampleClipW = clipLocal.w;
				if (clipLocal.w > 1.0e-4f) {
					visibleLocal++;
				}

				// pre7 では path B (= camera-relative) を rect 計算に使い続け、
				// HUD に両 path の visible 数を出して切り分ける。
				Vector4f clip = clipLocal;
				if (clip.w <= 1.0e-4f) {
					continue;
				}
				visibleCorners++;
				float ndcX = clip.x / clip.w;
				float ndcY = clip.y / clip.w;
				if (ndcX < -1.0f)
					offLeft++;
				if (ndcX > 1.0f)
					offRight++;
				if (ndcY > 1.0f)
					offTop++;
				if (ndcY < -1.0f)
					offBottom++;
				int px = Math.round((ndcX + 1.0f) * 0.5f * screenW);
				int py = Math.round((ndcY + 1.0f) * 0.5f * screenH);
				if (px < minX)
					minX = px;
				if (py < minY)
					minY = py;
				if (px > maxX)
					maxX = px;
				if (py > maxY)
					maxY = py;
				any = true;
			}
		}

		if (updateHud) {
			screenUnionMvpSource = mvpSource;
			screenUnionVisibleCorners = visibleCorners;
			screenUnionTotalCorners = totalCorners;
			screenUnionSampleClipW = sampleClipW;
			screenUnionVisibleWorld = visibleWorld;
			screenUnionVisibleLocal = visibleLocal;
			screenUnionSampleClipWWorld = sampleClipWWorld;
			screenUnionPortalGeom = portalGeom;
			screenUnionOffLeft = offLeft;
			screenUnionOffRight = offRight;
			screenUnionOffTop = offTop;
			screenUnionOffBottom = offBottom;
		}

		// v0.9.11-pre8 (K-δ-step1 (c) refined): portal corner が camera 平面を
		// 跨ぐ場合の暫定処置。 pre5/pre6/pre7 では「全 corner 前方」 を仮定して
		// AABB を作っていたが、 portal が画面いっぱいに映る状況 (= player が
		// portal のすぐ前にいる) では半分以上の corner が camera 後方になり、
		// AABB が縮退して `restoreFullScreen` で portal world が消えていた。
		//
		// 暫定方針:
		// - visibleLocal == 0 → portal 完全に camera 後方 → null 返却
		// (caller 側で全画面 main world 復元)
		// - 0 < visibleLocal < total → portal 部分的に映る → 画面全域を
		// portal 領域扱い (= 復元 skip)
		// - visibleLocal == total → 全 corner 前方 → 通常の AABB 復元
		//
		// step2 で proper な near-plane clipping を実装し、 部分 visible でも
		// 正しい AABB を出す予定。 pre8 はまず Iris OFF で「portal 内に portal
		// world、 portal 外に main world」 の **基本形** を成立させるための暫定。
		if (totalCorners == 0) {
			return null;
		}
		if (visibleCorners == 0) {
			return null;
		}
		if (visibleCorners < totalCorners) {
			return new ScreenRect(0, 0, screenW, screenH);
		}

		if (!any) {
			return null;
		}
		minX = Math.max(0, minX);
		minY = Math.max(0, minY);
		maxX = Math.min(screenW, maxX);
		maxY = Math.min(screenH, maxY);
		if (maxX <= minX || maxY <= minY) {
			return null;
		}
		return new ScreenRect(minX, minY, maxX - minX, maxY - minY);
	}

	/**
	 * v0.9.11-pre24 (Plan T): portal の screen-space AABB を表す record。
	 *
	 * <p>
	 * GL pixel 座標 (= bottom-up、 +Y 上)。
	 * {@link RenderPass#enableScissor(int, int, int, int)}
	 * の引数フォーマットと一致。
	 */
	public record ScreenRect(int x, int y, int w, int h) {
	}

	/**
	 * v0.9.11-pre24 (Plan T): portal world rendering の scissor rect。
	 *
	 * <p>
	 * {@link #renderPortalSnapshots} で AABB を計算するときに set し、
	 * portal world rendering の各 RenderPass で {@link #currentScissor()} を
	 * 参照して {@link RenderPass#enableScissor(int, int, int, int)} を呼ぶ。
	 *
	 * <p>
	 * これがない場合、 portal world block の vertex は virtual camera で投影されて
	 * 画面の任意の位置に来うる。 AABB 外では main fb depth が portal mod 触らない元の
	 * 値 (= main world block depth) なので、 portal world fragment.z &lt; 元 depth で
	 * LESS test を通過してしまい、 portal world が main world の手前に「漏れて」
	 * 描画される (= 2 重描画 + ジャギー)。 scissor で AABB 外への fragment 発行を
	 * GPU レベルで止める。
	 *
	 * <h2>v0.10.0-pre1: 再帰描画用 stack 化</h2>
	 * 再帰描画では recursion 段ごとに scissor が異なる (= 親 polygon AABB →
	 * 子 polygon AABB)。 {@link #pushScissor} / {@link #popScissor} で stack
	 * を維持し、 {@link #currentScissor()} は最深部の AABB を返す。 mixin が
	 * read する API は不変。
	 */
	private static volatile ScreenRect currentScissor = null;
	private static final java.util.Deque<ScreenRect> SCISSOR_STACK = new java.util.ArrayDeque<>();

	/**
	 * v0.10.0-pre1: 再帰描画の HUD 統計。 frame 中に { @link #renderPortalRecursive}
	 * が touch した最大深さ / 描画呼出数 / leaf fallback 回数を track する。
	 * frame 開始時に 0 reset、 frame 終了時に lastFrame* に commit。 HUD は
	 * lastFrame* を read する。
	 */
	private static volatile int lastFrameMaxRecursionDepth = 0;
	private static volatile int lastFrameRecursiveDraws = 0;
	private static volatile int lastFrameLeafFallbacks = 0;
	private static volatile int lastFrameNormalRenders = 0;
	private static volatile int lastFrameBudgetExceeded = 0;
	private static volatile int lastFrameInvertedRingDraws = 0;
	private static volatile int lastFrameInvertedRingSkips = 0;
	private static int frameMaxRecursionDepth = 0;
	private static int frameRecursiveDraws = 0;
	private static int frameLeafFallbacks = 0;
	private static int frameNormalRenders = 0;
	private static int frameBudgetExceeded = 0;
	private static int frameInvertedRingDraws = 0;
	private static int frameInvertedRingSkips = 0;

	public static int lastFrameMaxRecursionDepth() {
		return lastFrameMaxRecursionDepth;
	}

	public static int lastFrameRecursiveDraws() {
		return lastFrameRecursiveDraws;
	}

	public static int lastFrameLeafFallbacks() {
		return lastFrameLeafFallbacks;
	}

	public static int lastFrameNormalRenders() {
		return lastFrameNormalRenders;
	}

	public static int lastFrameBudgetExceeded() {
		return lastFrameBudgetExceeded;
	}

	public static int lastFrameInvertedRingDraws() {
		return lastFrameInvertedRingDraws;
	}

	public static int lastFrameInvertedRingSkips() {
		return lastFrameInvertedRingSkips;
	}

	public static ScreenRect currentScissor() {
		return currentScissor;
	}

	/**
	 * v0.10.0-pre1: scissor stack に push、 最深部を {@link #currentScissor} に反映。
	 * 各 recursion 段の冒頭で呼び、 段末の {@link #popScissor} と pair で使う。
	 *
	 * <p>
	 * v0.10.0-pre4 修正: {@code rect} を **stack 現在 top との intersection** に
	 * 置き換えてから push する。 これで child portal の rect が parent portal の
	 * rect 外にはみ出ても、 scissor は parent rect の内側に強制される。 pre3 で
	 * 「再帰 portal 描画が portal 外に leak する」 「手前 block が portal 描画で
	 * 上書きされる」 regression が出たため。 intersection が空なら {@link ScreenRect}
	 * の w/h=0 を push する (= GlCommandEncoderScissorMixin が 0x0 scissor で
	 * 全 fragment を discard する想定)。
	 */
	public static void pushScissor(ScreenRect rect) {
		ScreenRect parent = SCISSOR_STACK.isEmpty() ? null : SCISSOR_STACK.peek();
		ScreenRect intersect = parent == null ? rect : intersectRect(parent, rect);
		SCISSOR_STACK.push(intersect);
		currentScissor = intersect;
	}

	/**
	 * v0.10.0-pre1: scissor stack から pop、 残った最上位を {@link #currentScissor}
	 * に反映 (= 親 recursion 段の AABB に戻る)。 stack が空になったら null。
	 */
	public static void popScissor() {
		if (!SCISSOR_STACK.isEmpty()) {
			SCISSOR_STACK.pop();
		}
		currentScissor = SCISSOR_STACK.isEmpty() ? null : SCISSOR_STACK.peek();
	}

	/**
	 * v0.10.0-pre4: 2 つの {@link ScreenRect} の intersection (= 共通領域)。
	 * 共通部分が無ければ w=0, h=0 の rect を返す (= scissor mixin で全 fragment
	 * discard される想定)。
	 */
	private static ScreenRect intersectRect(ScreenRect a, ScreenRect b) {
		int x0 = Math.max(a.x, b.x);
		int y0 = Math.max(a.y, b.y);
		int x1 = Math.min(a.x + a.w, b.x + b.w);
		int y1 = Math.min(a.y + a.h, b.y + b.h);
		if (x1 <= x0 || y1 <= y0) {
			return new ScreenRect(x0, y0, 0, 0);
		}
		return new ScreenRect(x0, y0, x1 - x0, y1 - y0);
	}

	/**
	 * 全 linked portal について仮想カメラから世界をキャプチャ。
	 *
	 * <p>
	 * v0.9.11+ (K-δ paradigm): main fb に直接描画する。 描画前に main fb の
	 * color/depth を {@link #MAIN_FB_BACKUP} に snapshot する (= step1 (b))。
	 * 描画後の portal 領域外復元は step1 (c) で実装。
	 *
	 * <p>
	 * キャプチャしたテクスチャは次フレーム以降に portal quad へ貼り付けられる。
	 * これにより 1 フレームの遅延が発生するが、設計ドキュメント通りの再帰描画では
	 * この遅延が再帰深さに比例して累積するため、最初は 1 層 (= 1 フレーム遅延) のみ。
	 */
	private static void renderPortalSnapshots() {
		Minecraft client = Minecraft.getInstance();
		if (client.level == null || client.gameRenderer == null) {
			return;
		}
		if (!PortalRenderContext.canRenderMore()) {
			return;
		}
		if (RECURSIVE_VANILLA_RENDER_ENABLED && !WorldRendererArgsCache.isReady()) {
			return;
		}

		var linkedPortals = PortalClientManager.getLinkedPortals();
		if (linkedPortals.isEmpty()) {
			mainFbBackupStatus = "no-portal";
			mainFbBackupAvailable = false;
			return;
		}

		ensureTargetSize(client.getWindow());

		frameMaxRecursionDepth = 0;
		frameRecursiveDraws = 0;
		frameLeafFallbacks = 0;
		frameNormalRenders = 0;
		frameBudgetExceeded = 0;
		frameInvertedRingDraws = 0;
		frameInvertedRingSkips = 0;

		// pre24 (Plan T):
		// 1. main fb の color と depth を MAIN_FB_BACKUP に backup
		// 2. AABB を 1 回だけ計算する (= 以降全部に使い回し、 重複計算を避ける)
		// 3. AABB 内の main fb depth を 0.0 で clear (= 全画面 clear ではない、 これが
		// shader pack の cloud post-process との相性問題を回避する pre24 の核心)
		// 4. polygon mask で polygon 内に depth=1.0 を main fb depth に書く
		// 5. portal world rendering loop (= main fb depth で LESS test、 polygon 内のみ通過)
		// 6. AABB 内の main fb depth を backup から復元 (= shader pack post-process が
		// 元 main world depth を見て雲・霧・bloom を正しく再描画できるようにする)
		// 7. AABB 外の color を backup から復元 (= AABB 外は portal mod が触っていないので
		// depth は復元不要、 color のみで OK)
		backupMainFramebuffer(client);
		// pre32 (Plan H1 撤回): pre30/pre31 で導入した recoverSkyDepth が **shader OFF
		// 環境で雲問題を再発させる regression** を発生させたため (ライさん pre31 報告:
		// 「シェーダーなしだと雲の部分にだけ背後のブロックが見える」)、 Plan H1 関連の
		// snapshot/recover 処理は disable する。 関連 method/pipeline/shader 自体は
		// 別 plan (= Plan L: portal world sky dome) で再利用する可能性があるため残す。
		//
		// shader OFF で雲問題が再発した仕組み (推測):
		// pre26〜pre29: polygon 内 sky 部分の main fb depth = main world depth
		// (= portal A 後ろの block depth = 雲より近い depth) → vanilla
		// cloud renderer は「block の手前」 と判定して **portal 内に
		// 雲を描かない** → 雲問題なし
		// pre30/pre31: recoverSkyDepth で polygon 内 sky 部分の main fb depth = 1.0
		// → vanilla cloud renderer が「ここは sky as far」 と判定して
		// **portal 内に雲を描こうとする** → cloud rendering が
		// portal world color を破壊 (depth-write / framebuffer state
		// mutation の何らかの形)
		//
		// shader pack ON での sky 透明問題 (= ライさん pre27 初期報告) は recoverSkyDepth
		// では解決しなかった (= pre30/pre31 報告:「やっぱり背後にあるブロックが見えちゃってる」、
		// pre27 と同症状)。 root cause は shader pack の deferred composite で main fb
		// color の polygon 内 sky 部分が main world camera 視点の絵で塗り替えられている、
		// という構造的問題。 pre32 以降の Plan L (= portal world rendering 内で vanilla
		// sky pipeline で sky dome を描画 → shader pack が hook して shader pack の sky
		// shader で塗る) で対応予定。
		//
		// v0.10.0-pre16 (Plan Z*): PORTAL_DEPTH_SNAPSHOT を **再活性化** する。
		// 但し用途は Plan H1 (= sky 部分の depth=1.0 書き戻し) ではなく、
		// **polygon mask written area の判定** (= snap == V_d marker comparison
		// in fragment shader)。 frame 中の middle 段階で各 portal 段の depth state を
		// snapshot し、 polygon mask area の外を depth=0 reset することで、 後段
		// grandchild の LESS test が block area で fall するように仕向ける (= leak fix)。
		//
		// Plan H1 で発生した shader OFF 雲問題は Plan Z* では再発しない。 理由:
		// vanilla render order は END_MAIN で cloud rendering が **既に完了済み**
		// (= solid → cutout → entities → translucent → clouds → particles → END_MAIN)。
		// Plan Z* の snapshot/depth mask clear は END_MAIN 内で行われるため、 cloud
		// renderer は Plan Z* の depth state を見ない。 frame 末で
		// restorePortalAabbDepth が backup から depth を restore するため、 次 frame
		// 開始時の depth state も clean。 詳細: {@link PortalDepthMaskClearPipeline}.
		clearPortalDepthSnapshot(client);

		RenderTarget mainFbForAabb = client.getMainRenderTarget();
		int screenW = mainFbForAabb != null ? mainFbForAabb.width : 0;
		int screenH = mainFbForAabb != null ? mainFbForAabb.height : 0;
		// 全 portal の union AABB は HUD 表示用 (= updateHud=true で計算)。
		ScreenRect unionAabb = null;
		if (mainFbForAabb != null) {
			unionAabb = computePortalScreenUnion(client, screenW, screenH);
		}

		// v0.10.0-pre1: 再帰描画 paradigm。 per-portal cycle (= pre26〜pre41) を
		// {@link #renderPortalRecursive} に置き換え、 各 visible portal の linked
		// world に visible な child portal も DFS で描画する。 各 recursion 段で
		// 「polygon AABB 0.0 clear → polygon mask depth=1.0 → linked world LESS draw」
		// の K-δ paradigm を反復するため、 backup buffer は MAIN_FB_BACKUP 1 つで
		// 足りる (= 詳細は docs/portal-recursive-rendering.md)。
		//
		// 実装メモ:
		// - base projection slice + type を session 開始時に save し、 recursion
		//   の oblique projection 解除時に直接 restore する (= vanilla の単一 slot
		//   backup/restore は nested 不可なので使えない)。
		// - 各 recursion 段で polygon AABB を pushScissor → entity 漏れも各段の AABB
		//   に閉じ込められる (= GlCommandEncoderScissorMixin が peek する)。
		// - root level の visible portal は realCamera から **距離昇順** で sort
		//   (= 近い先、 遠い後)、 各 recursion 段でも child を **距離昇順** で sort。
		//
		// v0.10.0-pre15 (= ライさん「描画順序 / priority」 直感): pre10〜pre14 までは
		// 古典的な painter's algorithm (= 「奥から先、 手前を後から塗る」) の解釈で
		// **距離降順** (= 遠い先) で sort していた。 だが私の K-δ paradigm は
		// `polygon mask LESS test V_i<existing` で gating するため、 同 layer の 2 portal
		// が screen 上で重なる場合、 先描画した portal が main fb に block.z を
		// 残す → 後描画 portal の polygon mask LESS test V_1=0.9961<block.z=0.5 で fall
		// → 後描画 portal は **書かれない**。 つまり実効挙動は **「first-written wins」**
		// (= 古典的 painter's の **逆**)。 したがって正しい sort は「**前面に出したい
		// portal を先に描画**」 = **近い先**。 これでライさんが報告した「奥のポータル
		// (= 同 layer 内で遠い子) が手前 block を隠す」 leak が解消する仮説。
		GpuBufferSlice baseProjectionSlice = RenderSystem.getProjectionMatrixBuffer();
		ProjectionType baseProjectionType = RenderSystem.getProjectionType();

		PortalCamera realCamera = PortalCamera.fromCamera(client.gameRenderer.getMainCamera());

		java.util.List<PortalData> rootPortals = new java.util.ArrayList<>();
		for (PortalData p : linkedPortals) {
			rootPortals.add(p);
		}
		final Vec3 realCamPos = realCamera.position;
		// pre15: 距離昇順 (= 近い先)。 LESS test gating で「先描画が前面」 paradigm。
		rootPortals.sort((a, b) -> Double.compare(
				a.center().distanceToSqr(realCamPos),
				b.center().distanceToSqr(realCamPos)));

		// 累積 restored union を boxed array で各 recursion 段に渡す。
		ScreenRect[] restoredUnionRef = new ScreenRect[] { null };
		try {
			for (PortalData portal : rootPortals) {
				renderPortalRecursive(realCamera, portal, 0,
						baseProjectionSlice, baseProjectionType,
						restoredUnionRef, screenW, screenH, client);
			}
		} finally {
			// 全段終了後、 base projection を確実に active に戻す (= 後続 vanilla
			// post-process が pickup する projection を変えないため)。
			RenderSystem.setProjectionMatrix(baseProjectionSlice, baseProjectionType);
			while (!SCISSOR_STACK.isEmpty()) {
				popScissor();
			}
		}
		ScreenRect restoredUnion = restoredUnionRef[0];

		// depth 復元は最後に union AABB で 1 回だけ。 restoredUnion (= 実際描画した
		// portal の和) と unionAabb (= 全 portal の corner ベース) は通常一致するが、
		// camera 後方等で skip された portal がある場合は restoredUnion が小さい。
		// HUD 用には unionAabb を使い、 実際の depth 復元は restoredUnion (= touch 範囲)
		// を使う。
		ScreenRect depthRestoreRect = restoredUnion != null ? restoredUnion : unionAabb;
		restorePortalAabbDepth(client, depthRestoreRect);
		// v0.10.0-pre2: recursion 各段の outside restore を削除した代わりに、 frame
		// 末尾で全 portal の和 (= depthRestoreRect) の外側を main fb backup から
		// 復元する。 entity 漏れは scissor mixin が各段の AABB に閉じ込めるため、
		// この frame 末尾 1 回で十分なはず。
		restoreMainFramebufferOutsideRegion(client, depthRestoreRect);
		// pre32 (Plan H1 撤回): recoverSkyDepth は shader OFF 環境で雲問題を再発させる
		// regression を生む + shader pack ON の sky 透明問題は解決しないため disable。
		// 詳細は backupMainFramebuffer 周辺の comment を参照。
		// recoverSkyDepth(client, depthRestoreRect);

		lastFrameMaxRecursionDepth = frameMaxRecursionDepth;
		lastFrameRecursiveDraws = frameRecursiveDraws;
		lastFrameLeafFallbacks = frameLeafFallbacks;
		lastFrameNormalRenders = frameNormalRenders;
		lastFrameBudgetExceeded = frameBudgetExceeded;
		lastFrameInvertedRingDraws = frameInvertedRingDraws;
		lastFrameInvertedRingSkips = frameInvertedRingSkips;
	}

	/**
	 * v0.9.11-pre26: 2 つの {@link ScreenRect} の和 (= 包含する最小 AABB) を計算。
	 * {@code a} が null なら {@code b} をそのまま返す。 結果は画面サイズに clamp。
	 */
	private static ScreenRect unionRect(ScreenRect a, ScreenRect b, int screenW, int screenH) {
		if (a == null) {
			return b;
		}
		if (b == null) {
			return a;
		}
		int x0 = Math.max(0, Math.min(a.x, b.x));
		int y0 = Math.max(0, Math.min(a.y, b.y));
		int x1 = Math.min(screenW, Math.max(a.x + a.w, b.x + b.w));
		int y1 = Math.min(screenH, Math.max(a.y + a.h, b.y + b.h));
		if (x1 <= x0 || y1 <= y0) {
			return a;
		}
		return new ScreenRect(x0, y0, x1 - x0, y1 - y0);
	}

	/**
	 * v0.10.0-pre1: 再帰描画の本体。 {@code camera} 視点で {@code portal} を窓として
	 * linked world を描画し、 linked world に visible な child portal があれば
	 * {@code depth + 1} で再帰呼び出しする。
	 *
	 * <h2>flow (= K-δ paradigm の再帰拡張)</h2>
	 * <ol>
	 * <li>polygon AABB を camera 視点で計算 (= 親段の AABB に閉じ込めるための scissor)</li>
	 * <li>{@code depth >= MAX_DEPTH} なら {@link #drawLeafFallback} で sky color
	 * 単色 fill (= portal-in-portal の最深部)</li>
	 * <li>そうでなければ virtualCamera を derive、 polygon 内に main fb depth=1.0
	 * を書き、 virtualCamera 視点で linked world を draw</li>
	 * <li>linked world で visible な child portal を {@link #findVisibleChildPortalsForCamera}
	 * で enumerate、 距離降順 (painter) で sort、 各 child を再帰呼び出し</li>
	 * </ol>
	 *
	 * <h2>state 管理</h2>
	 * <ul>
	 * <li>{@link #pushScissor} / {@link #popScissor}: entity 漏れを各段の AABB に
	 *     閉じ込める (= GlCommandEncoderScissorMixin が peek を read)</li>
	 * <li>{@link PortalRenderContext#push}: recursion stack を track</li>
	 * <li>oblique projection: SimplePortalWorldRenderer 内で baseProjectionSlice
	 *     に対する直接 setProjectionMatrix で chain (= vanilla の単一 slot
	 *     backup/restore は使わない、 nested 不可なので)</li>
	 * </ul>
	 */
	private static void renderPortalRecursive(PortalCamera camera, PortalData portal, int depth,
			GpuBufferSlice baseProjectionSlice, ProjectionType baseProjectionType,
			ScreenRect[] restoredUnionRef, int screenW, int screenH, Minecraft client) {
		if (portal.linkedPortalId().isEmpty()) {
			return;
		}

		frameRecursiveDraws++;
		if (depth > frameMaxRecursionDepth) {
			frameMaxRecursionDepth = depth;
		}

		// 1. polygon AABB を camera 視点で計算
		Matrix4f mvp = computeMvpForPortalCamera(camera);
		if (mvp == null) {
			return;
		}
		ScreenRect polygonAabb = computePortalScreenRectFor(client, screenW, screenH,
				java.util.Collections.singletonList(portal), camera.position, mvp);
		if (polygonAabb == null) {
			return;
		}

		// v0.10.0-pre4: parent scissor との intersection が空なら、 child portal は
		// parent portal の polygon の外側 → 親から見えない位置 → describe しない。
		// pre3 で child の描画が parent rect の外に leak する regression を抑える
		// 第 2 の防衛線 (= pushScissor 側の intersection と二重で安全)。
		ScreenRect parentScissor = SCISSOR_STACK.isEmpty() ? null : SCISSOR_STACK.peek();
		if (parentScissor != null) {
			ScreenRect inter = intersectRect(parentScissor, polygonAabb);
			if (inter.w <= 0 || inter.h <= 0) {
				return;
			}
		}

		// 累積 union 更新 (= frame 末尾の depth restore + outside restore に使う)
		restoredUnionRef[0] = unionRect(restoredUnionRef[0], polygonAabb, screenW, screenH);

		// 2. depth >= MAX_DEPTH もしくは frame budget 超過なら leaf fallback。
		//    frame budget は 1 frame の chunk batcher 呼出回数を抑える保険。
		boolean depthExceeded = depth >= PortalRenderContext.maxLayer();
		boolean budgetExceeded = frameNormalRenders >= FRAME_NORMAL_RENDER_BUDGET;
		if (depthExceeded || budgetExceeded) {
			if (budgetExceeded && !depthExceeded) {
				frameBudgetExceeded++;
			}
			drawLeafFallback(client, camera, portal, polygonAabb, depth);
			return;
		}

		// 3. linked portal を取得
		Optional<PortalData> linkedOpt = PortalClientManager.get(portal.linkedPortalId().get());
		if (linkedOpt.isEmpty()) {
			return;
		}
		PortalData linked = linkedOpt.get();

		// 4. virtualCamera = transform(camera, portal -> linked)
		PortalCamera virtualCamera = PortalCamera.derive(camera, portal, linked);
		frameNormalRenders++;

		// 5. polygon mask + portal world draw
		Matrix4f modelView = computeRotationOnlyModelView(camera);
		pushScissor(polygonAabb);
		PortalRenderContext.push(portal);
		try {
			// v0.10.0-pre6: depth>=1 では clearMainFbDepth を **skip** し、
			// 親段の polygon area marker (= depth=V_{i-1}) を保つ。 polygon mask は
			// LESS test の {@link PortalPolygonMaskRecursePipeline} で書き、
			// fragment.z=V_i (= layer-specific marker、 Color.a=255-depth で encode)
			// が current=V_{i-1} (= 親 marker) area のみ通る → AND 制約成立。
			//
			// depth=0 (root) では既存の AABB clear → GREATER polygon mask
			// paradigm (= V_0=1.0 marker) を維持 (= pre41 と同じ flow)。
			//
			// v0.10.0-pre7 重要修正: 親 polygon area 内 子 polygon area **外** area の
			// depth が親 mask の V_{i-1}=1.0 のままで、 後段の孫 polygon mask LESS test
			// で 0.992<1.0 通って leak (= ライさん pre6 報告「奥のポータルが手前」)。
			// 修正: 子 segment 開始時に inverted ring clear で「子 polygon area 外」 の
			// depth を 0 にリセット (= scissor で実効 area = 親段 ∩ 子 AABB area)。
			// 後段 LESS test で current=0 area で V_i<0 fall → 子 polygon area 外
			// に孫の絵が描画されない (= AND 制約完成)。
			boolean recursiveLayer = depth >= 1;
			// v0.10.0-pre20 (Plan B Phase 2): RT_COMPOSITE_ENABLED の時は K-δ
			// paradigm の polygon mask + depth manipulation を完全 skip し、
			// portal world rendering を target RT に行ってから composite で
			// main fb の polygon area に depth + color を copy back する。
			// docs/portal-rt-composite.md 参照。
			if (!RT_COMPOSITE_ENABLED) {
				if (!recursiveLayer) {
					clearMainFbDepth(client, polygonAabb);
				} else if (INVERTED_RING_CLEAR_ENABLED) {
					// pre9: polygon mask shader 流用版 (= MVP transform を bound
					// ProjMat と共有、 shader pack ON でも screen 投影が一致)。
					// modelView は polygon mask draw と同じ rotation-only matrix を渡す。
					clearMainFbInvertedRing(client, portal, camera.position, modelView);
				}
				writePortalPolygonMask(client,
						java.util.Collections.singletonList(portal),
						camera.position, modelView, recursiveLayer, depth);
			}

			// portal world draw。 K-δ では main fb 直接書込 (= ACTIVE_RT は null)、
			// RT composite では ACTIVE_RT が target を指すため target に rendering。
			PortalRenderTarget target = TARGETS.computeIfAbsent(portal.portalId(),
					id -> new PortalRenderTarget("portal-" + id));
			if (target.ensureSize(targetWidth, targetHeight) && target.isReady()) {
				try {
					boolean ok = SimplePortalWorldRenderer.render(client.level, virtualCamera,
							target, linked, baseProjectionSlice, baseProjectionType);
					if (ok) {
						READY_TEXTURES.put(portal.portalId(), target.colorTexture());
						PortalTextureManager.update(portal.portalId(),
								target.colorTexture(), target.colorView());

						// v0.10.0-pre20 (Plan B Phase 2): portal RT を main fb の
						// polygon area に composite (= depth + color copy back、
						// 戦略 2)。 K-δ paradigm の polygon mask + portal world
						// 直接書込を replace し、 leak fix と block 越し child portal
						// 可視化を両立させる。
						if (RT_COMPOSITE_ENABLED) {
							compositePortalRT(client, portal, camera.position, modelView, target);
						}
					}
				} catch (Throwable t) {
					RenderingPortalMod.LOGGER.error(
							"Recursive portal render failed for {} depth={}",
							portal.portalId(), depth, t);
				}
			}

			// v0.10.0-pre16 (Plan Z*): K-δ paradigm 用 depth mask clear。 RT
			// composite では polygon mask 自体が無いので skip。
			if (DEPTH_MASK_CLEAR_ENABLED && !RT_COMPOSITE_ENABLED) {
				snapshotPortalDepth(client, polygonAabb);
				int currentLayer = Math.max(0, depth);
				clearPolygonMaskExteriorDepth(client, polygonAabb, currentLayer);
			}

			// depth=0 のみ NDC delta debug (= ライさん pre36 検証で導入、 root のみ)
			if (depth == 0) {
				computePortalCornerNdcDelta(portal, linked, virtualCamera);
			}

			// v0.10.0-pre2: pre1 で各段ごとに restoreMainFramebufferOutsideRegion を
			// 呼んでいたが、 これが多重呼び出しで親段の絵を破壊する regression を
			// 起こしていたため削除。 frame 末尾の {@link #renderPortalSnapshots}
			// で 1 回だけ呼ぶ paradigm に変更。 entity 漏れは
			// {@link com.renderingportal.mixin.client.GlCommandEncoderScissorMixin}
			// が SCISSOR_STACK の peek を全 RenderPass に適用するので、 各段の
			// AABB に閉じ込められる。

			// 6. recursion: linked world で visible な child portals。 「自分が出てきた
			//    portal」 (= linked) は child から除外して self-mirror 暴走を抑える。
			java.util.UUID excludePortalId = linked.portalId();
			java.util.List<PortalData> childPortals = findVisibleChildPortalsForCamera(
					virtualCamera, screenW, screenH, client, excludePortalId);
			final Vec3 virtualCamPos = virtualCamera.position;
			// v0.10.0-pre15: **距離昇順** (= 近い先) で sort。 K-δ paradigm の LESS test
			// gating は「first-written wins」 (= 先描画が前面) なので、 古典 painter's
			// (= 距離降順) の逆向きが正解。 詳細は session loop 冒頭の comment 参照。
			childPortals.sort((a, b) -> Double.compare(
					a.center().distanceToSqr(virtualCamPos),
					b.center().distanceToSqr(virtualCamPos)));
			for (PortalData child : childPortals) {
				renderPortalRecursive(virtualCamera, child, depth + 1,
						baseProjectionSlice, baseProjectionType,
						restoredUnionRef, screenW, screenH, client);
			}
		} finally {
			PortalRenderContext.pop();
			popScissor();
		}
	}

	/**
	 * v0.10.0-pre1: leaf fallback (= depth が MAX_DEPTH に達した portal)。 polygon 内に
	 * sky color を fill する。 portal world の block / entity / 太陽月 は draw しない。
	 *
	 * <p>
	 * 実装は「polygon AABB depth 0.0 clear → polygon mask draw」 のみ。 polygon mask
	 * の vsh+fsh は polygon 内に hardcoded sky color (#404460) を vertex color として
	 * 出力するため、 polygon 内が sky-like dark blue で fill される。 後段 portal world
	 * draw を skip するので polygon mask の color がそのまま残る (= 「窓の向こうに空が
	 * 見える」 視覚)。 shader pack ON では polygon mask の color が gbuffer に書かれる
	 * ため、 deferred composite を経て shader pack 風の sky color に塗り直される。
	 */
	private static void drawLeafFallback(Minecraft client, PortalCamera camera,
			PortalData portal, ScreenRect polygonAabb, int depth) {
		frameLeafFallbacks++;
		Matrix4f modelView = computeRotationOnlyModelView(camera);
		pushScissor(polygonAabb);
		try {
			// v0.10.0-pre6: leaf fallback は recursion 末端 (depth >= maxLayer or
			// budget 超過)。 layerDepth = depth (= leaf 自身の階層深さ) で polygon
			// mask を書く。 LESS test で fragment.z=V_depth が current=V_{depth-1}
			// (= 親 marker) area のみ通る → 親 polygon area 内 自 polygon area area
			// のみ sky color が書かれる、 leak しない。
			//
			// v0.10.0-pre7: 親 polygon area 内 leaf polygon area 外 area の depth
			// が親 mask の V_{i-1} のままで leak の温床 (depth>=2 で発生)。 子と
			// 同様に leaf segment 開始時に inverted ring clear で leak area の
			// depth を 0 にリセット → LESS test fall で leak 解消。
			//
			// v0.10.0-pre8: pre7 の inverted ring が shader pack ON で再帰描画
			// regression を引き起こすため、 INVERTED_RING_CLEAR_ENABLED flag で
			// 制御 (= default off)。
			//
			// v0.10.0-pre9: inverted ring を polygon mask shader 流用に変更 (=
			// bound ProjMat 共有で shader pack ON でも screen 投影一致)。 modelView
			// は polygon mask draw と同じ rotation-only matrix を渡す。
			if (depth >= 1 && INVERTED_RING_CLEAR_ENABLED) {
				clearMainFbInvertedRing(client, portal, camera.position, modelView);
			}
			int leafLayer = Math.max(1, depth);
			writePortalPolygonMask(client,
					java.util.Collections.singletonList(portal),
					camera.position, modelView, true, leafLayer);

			// v0.10.0-pre16 (Plan Z*): leaf でも portal world rendering を skip した
			// だけで polygon mask area には V_d marker が書かれている。 兄弟 portal
			// 描画前に depth state を清浄化することで、 兄弟 portal の polygon mask
			// LESS test が前 leaf の block area で誤通過する (= 兄弟が前 leaf 領域に
			// 描画される) regression を防ぐ。 leaf 自身は portal world rendering を
			// skip するため polygon mask area = V_d、 block area = 前 frame の残留
			// だが、 depth mask clear で block area を 0 reset すれば兄弟段で問題なし。
			if (DEPTH_MASK_CLEAR_ENABLED) {
				snapshotPortalDepth(client, polygonAabb);
				int currentLayer = Math.max(0, depth);
				clearPolygonMaskExteriorDepth(client, polygonAabb, currentLayer);
			}
		} finally {
			popScissor();
		}
	}

	/**
	 * v0.10.0-pre1: 再帰描画の child enumeration。 {@code camera} 視点で screen に
	 * 投影される全 linked portal を return する。 frustum cull は
	 * {@link #computePortalScreenRectFor} の null check で行う (= AABB が空なら除外)。
	 *
	 * <p>
	 * 「親 portal の linked partner」 (= mirror) も candidate に含まれる。 これにより
	 * 「向き合う 2 portal」 paradigm で portal A → portal B → portal A → portal B → ...
	 * の chain が成立。 maxDepth で打ち切られるため無限ループにはならない。
	 *
	 * <p>
	 * v0.10.0-pre2 修正:
	 * <ul>
	 * <li>{@link #RECURSIVE_DRAW_ENABLED} が false なら空 list を返す (= pre41 互換)。</li>
	 * <li>{@code excludePortalId} (= 「自分が出てきた portal」) を child から除外。
	 *     仮想カメラは linked partner の前にいるため、 partner 自身を child に含めると
	 *     self-mirror chain が大量発生して FPS が崩壊する。</li>
	 * <li>back-face cull: candidate の {@link PortalData#normal()} と (candidate.center
	 *     - camera.position) の内積で「camera が portal の正面側にいるか」 を判定し、
	 *     裏側または側面なら除外。</li>
	 * </ul>
	 */
	private static java.util.List<PortalData> findVisibleChildPortalsForCamera(PortalCamera camera,
			int screenW, int screenH, Minecraft client, UUID excludePortalId) {
		java.util.List<PortalData> result = new java.util.ArrayList<>();
		if (!RECURSIVE_DRAW_ENABLED) {
			return result;
		}
		Matrix4f mvp = computeMvpForPortalCamera(camera);
		if (mvp == null) {
			return result;
		}
		for (PortalData candidate : PortalClientManager.getLinkedPortals()) {
			if (candidate.linkedPortalId().isEmpty()) {
				continue;
			}
			if (excludePortalId != null && candidate.portalId().equals(excludePortalId)) {
				continue;
			}
			Vec3 toPortal = candidate.center().subtract(camera.position);
			double facingDot = candidate.normal().dot(toPortal);
			// normal が camera 方向 (= -toPortal 方向) を向いていれば camera は portal の
			// 正面側 (= dot < 0)。 dot >= 0 は裏面 or 側面なので除外。
			if (facingDot >= 0.0) {
				continue;
			}
			ScreenRect rect = computePortalScreenRectFor(client, screenW, screenH,
					java.util.Collections.singletonList(candidate),
					camera.position, mvp);
			if (rect != null) {
				result.add(candidate);
			}
		}
		return result;
	}

	/**
	 * v0.10.0-pre1: PortalCamera から rotation-only modelView matrix を作る
	 * (= vanilla の {@code positionMatrix} と同じ意味、 translation を含まない)。
	 * polygon mask draw / AABB 計算で MVP を作るときの modelView 部分。
	 */
	private static Matrix4f computeRotationOnlyModelView(PortalCamera camera) {
		Matrix4f mat = new Matrix4f();
		mat.rotateX((float) Math.toRadians(camera.pitch));
		mat.rotateY((float) Math.toRadians(camera.yaw + 180.0f));
		return mat;
	}

	/**
	 * v0.10.0-pre1: PortalCamera から MVP matrix を作る (= polygon screen-space 投影用)。
	 * projection は {@link WorldRendererArgsCache#projection()} (= main camera の base、
	 * 全 recursion 段で共通の frustum)、 modelView は rotation only。 polygon corner は
	 * camera-relative (= corner.world - camera.position) で渡すと、 {@code mvp ×
	 * corner_relative} で clip-space になる。
	 */
	private static Matrix4f computeMvpForPortalCamera(PortalCamera camera) {
		Matrix4f base = WorldRendererArgsCache.projection();
		if (base == null) {
			return null;
		}
		Matrix4f mv = computeRotationOnlyModelView(camera);
		return new Matrix4f(base).mul(mv);
	}

	private static void renderSinglePortal(PortalData near, PortalData linked) {
		PortalRenderTarget target = TARGETS.computeIfAbsent(
				near.portalId(),
				id -> new PortalRenderTarget("portal-" + id));
		if (!target.ensureSize(targetWidth, targetHeight) || !target.isReady()) {
			return;
		}

		Minecraft client = Minecraft.getInstance();
		Camera baseCamera = client.gameRenderer.getMainCamera();
		PortalCamera virtual = PortalCamera.derive(baseCamera, near, linked);

		if (RECURSIVE_VANILLA_RENDER_ENABLED) {
			renderViaVanillaWorldRenderer(near, baseCamera, virtual, target);
		} else {
			renderViaSimplePortalRenderer(near, linked, baseCamera, virtual, target);
		}
	}

	/**
	 * v0.9.4 既定: vanilla の global state には触らず、
	 * {@link SimplePortalWorldRenderer} で portal target に直接描画する。
	 * この path は完全に独立しているので、Mojang/Sodium/Iris の 1 frame
	 * 仮定を破壊せず crash しない。
	 *
	 * <p>
	 * v0.9.4 では target を単色 clear するだけ。block/entity 描画は v0.9.5+。
	 */
	private static void renderViaSimplePortalRenderer(PortalData near, PortalData linked,
			Camera baseCamera, PortalCamera virtual, PortalRenderTarget target) {
		Minecraft client = Minecraft.getInstance();
		PortalRenderContext.push(near);

		// v0.9.11-pre36: pre35 で導入した oblique projection (= PortalObliqueProjection)
		// は paradigm を間違えていた (= 「portal B 4 corner を画面いっぱいに貼り付ける」
		// 計算で、 ライさんが言う「窓モデル」 = 「portal A 4 corner と portal B 4 corner
		// の NDC が一致する」 とは別の枠組み)。 結果として正面以外でも絵が悪化したため
		// pre36 で revert。 旧 paradigm (= symmetric projection 借用 + window モデル
		// transformPoint/transformVector) に戻し、 4 corner NDC を debug HUD で実測
		// して bug を特定する方針 (= computePortalCornerNdcDelta)。
		try {
			boolean ok = SimplePortalWorldRenderer.render(client.level, virtual, target, linked);
			if (ok) {
				READY_TEXTURES.put(near.portalId(), target.colorTexture());
				PortalTextureManager.update(near.portalId(), target.colorTexture(), target.colorView());
			}
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error(
					"Simple portal render failed for {}", near.portalId(), t);
		} finally {
			PortalRenderContext.pop();
		}

		if (linked != null) {
			computePortalCornerNdcDelta(near, linked, virtual);
		}
	}

	/**
	 * v0.9.11-pre36 (window モデル debug): portal A 4 corner と portal B 4 corner
	 * を、 それぞれ main camera と virtual camera の MVP で NDC に投影し、 各 corner
	 * の差分を計算して static field に保存する。 HUD で表示することで window モデル
	 * の整合 (= {@code NDC_A == NDC_B}) を実機で確認するための diagnostic。
	 *
	 * <p>
	 * 投影規約は {@link #computePortalScreenUnion} と一致させる (= camera-relative
	 * world coord で MVP transform、 perspective divide で NDC)。
	 *
	 * <h2>計算の検証ポイント</h2>
	 * window モデルが数学的に正しく動いているなら、 以下が成立すべき:
	 * <ul>
	 * <li>{@code C_V = T(C_M)} (= window 変換)</li>
	 * <li>{@code R_V = R_M · T_dir⁻¹} (= rotation の逆対応)</li>
	 * <li>main projection と virtual projection が同一</li>
	 * </ul>
	 * これらが揃えば、 portal A の TL corner は portal B の TL corner と同じ NDC
	 * 位置に投影される (= {@code |NDC_A_TL - NDC_B_TL| ≈ 0})。 もし {@code |Δ|}
	 * が有意に大きい corner があれば、 上記 3 条件のいずれかが成立していない。
	 */
	private static void computePortalCornerNdcDelta(
			PortalData near, PortalData linked, PortalCamera virtual) {
		float[] na = new float[8];
		float[] nb = new float[8];
		float[] nd = new float[8];

		if (!WorldRendererArgsCache.isReady()) {
			cornerNdcValid = false;
			cornerNdcReason = "no-cache";
			return;
		}
		Camera camera = WorldRendererArgsCache.camera();
		Matrix4f mvpMain = WorldRendererArgsCache.mvpMatrix();
		Matrix4f projection = WorldRendererArgsCache.projection();
		if (camera == null || mvpMain == null || projection == null) {
			cornerNdcValid = false;
			cornerNdcReason = "no-mvp";
			return;
		}
		Vec3 camPos = camera.position();

		Vec3 hwA = near.right().scale(near.width() * 0.5);
		Vec3 hhA = near.up().scale(near.height() * 0.5);
		Vec3 cA = near.center();
		Vec3[] cornersA = new Vec3[] {
				cA.add(hhA).subtract(hwA),
				cA.add(hhA).add(hwA),
				cA.subtract(hhA).subtract(hwA),
				cA.subtract(hhA).add(hwA),
		};

		Vec3[] cornersB = new Vec3[4];
		for (int i = 0; i < 4; i++) {
			cornersB[i] = PortalTransform.transformPoint(near, linked, cornersA[i]);
		}

		Matrix4f virtualView = new Matrix4f();
		virtualView.rotateX((float) Math.toRadians(virtual.pitch));
		virtualView.rotateY((float) Math.toRadians(virtual.yaw + 180.0f));
		Matrix4f mvpVirtual = new Matrix4f(projection).mul(virtualView);

		boolean anyInvalid = false;
		for (int i = 0; i < 4; i++) {
			Vector4f clipA = new Vector4f(
					(float) (cornersA[i].x - camPos.x),
					(float) (cornersA[i].y - camPos.y),
					(float) (cornersA[i].z - camPos.z),
					1.0f);
			mvpMain.transform(clipA);

			Vector4f clipB = new Vector4f(
					(float) (cornersB[i].x - virtual.position.x),
					(float) (cornersB[i].y - virtual.position.y),
					(float) (cornersB[i].z - virtual.position.z),
					1.0f);
			mvpVirtual.transform(clipB);

			float ax, ay, bx, by;
			if (clipA.w > 1.0e-4f) {
				ax = clipA.x / clipA.w;
				ay = clipA.y / clipA.w;
			} else {
				ax = Float.NaN;
				ay = Float.NaN;
				anyInvalid = true;
			}
			if (clipB.w > 1.0e-4f) {
				bx = clipB.x / clipB.w;
				by = clipB.y / clipB.w;
			} else {
				bx = Float.NaN;
				by = Float.NaN;
				anyInvalid = true;
			}

			na[i * 2] = ax;
			na[i * 2 + 1] = ay;
			nb[i * 2] = bx;
			nb[i * 2 + 1] = by;
			nd[i * 2] = ax - bx;
			nd[i * 2 + 1] = ay - by;
		}

		cornerNdcA = na;
		cornerNdcB = nb;
		cornerNdcDelta = nd;
		cornerNdcValid = !anyInvalid;
		cornerNdcReason = anyInvalid ? "near-cross" : "ok";
	}

	/**
	 * 旧 v0.9.0–v0.9.2 path: vanilla {@link LevelRenderer#renderLevel} を再呼出する
	 * 「Daniel Ilett 方式 / outputColorTextureOverride 方式」。
	 * Sodium / Iris / shader pack 環境では確実に crash するので既定無効。
	 * vanilla のみの軽量環境で実験的に有効化できる。
	 */
	private static void renderViaVanillaWorldRenderer(PortalData near, Camera baseCamera,
			PortalCamera virtual, PortalRenderTarget target) {
		Vec3 originalPos = ((CameraInvoker) (Object) baseCamera).renderingportalmod$getPos();
		float originalYaw = baseCamera.yRot();
		float originalPitch = baseCamera.xRot();

		GpuTextureView prevColor = RenderSystem.outputColorTextureOverride;
		GpuTextureView prevDepth = RenderSystem.outputDepthTextureOverride;

		PortalRenderContext.push(near);
		try {
			((CameraInvoker) (Object) baseCamera).renderingportalmod$setPos(
					virtual.position.x, virtual.position.y, virtual.position.z);
			((CameraInvoker) (Object) baseCamera).renderingportalmod$setRotation(virtual.yaw, virtual.pitch);

			RenderSystem.outputColorTextureOverride = target.colorView();
			RenderSystem.outputDepthTextureOverride = target.depthView();

			LevelRenderer worldRenderer = Minecraft.getInstance().levelRenderer;
			worldRenderer.renderLevel(
					WorldRendererArgsCache.allocator(),
					WorldRendererArgsCache.tickCounter(),
					false,
					baseCamera,
					WorldRendererArgsCache.modelView(),
					WorldRendererArgsCache.projection(),
					WorldRendererArgsCache.mvpMatrix(),
					WorldRendererArgsCache.fogParam(),
					WorldRendererArgsCache.fogColor(),
					WorldRendererArgsCache.shouldRenderSky());

			READY_TEXTURES.put(near.portalId(), target.colorTexture());
			PortalTextureManager.update(near.portalId(), target.colorTexture(), target.colorView());
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error(
					"Portal recursive render failed for {}", near.portalId(), t);
		} finally {
			RenderSystem.outputColorTextureOverride = prevColor;
			RenderSystem.outputDepthTextureOverride = prevDepth;

			((CameraInvoker) (Object) baseCamera).renderingportalmod$setPos(
					originalPos.x, originalPos.y, originalPos.z);
			((CameraInvoker) (Object) baseCamera).renderingportalmod$setRotation(originalYaw, originalPitch);

			PortalRenderContext.pop();
		}
	}

	private static void ensureTargetSize(Window window) {
		int w = window.getWidth();
		int h = window.getHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		if (w == targetWidth && h == targetHeight) {
			return;
		}
		targetWidth = w;
		targetHeight = h;
		for (PortalRenderTarget target : TARGETS.values()) {
			target.ensureSize(w, h);
		}
	}

	public static int activePortalCount() {
		return TARGETS.size();
	}

	public static int readyPortalCount() {
		return READY_TEXTURES.size();
	}

	/**
	 * 1 portal 分の {@link PortalRenderTarget} と ready texture entry を片付ける。
	 * ワールド退出 / chunk unload 時に {@link PortalWorldRenderer#cleanUpUnloaded()}
	 * から呼ばれて、リーク（`targets/captured/textures` が `linked` の倍に膨らむ
	 * 事象）を防ぐ。
	 */
	public static void removeTarget(UUID portalId) {
		PortalRenderTarget target = TARGETS.remove(portalId);
		if (target != null) {
			try {
				target.close();
			} catch (Throwable ignored) {
			}
		}
		READY_TEXTURES.remove(portalId);
	}

	/**
	 * 全 portal target を破棄。{@link Minecraft#level} が null のとき
	 * （ワールド退出 / disconnect）に呼ぶ。{@link PortalTextureManager#clear}
	 * は別途呼ぶ前提。
	 *
	 * <p>
	 * v0.9.11-pre3: K-δ-step1 (b) で追加した main fb backup も
	 * 一緒に解放する。
	 */
	public static void clearAllTargets() {
		for (PortalRenderTarget target : TARGETS.values()) {
			try {
				target.close();
			} catch (Throwable ignored) {
			}
		}
		TARGETS.clear();
		READY_TEXTURES.clear();
		try {
			MAIN_FB_BACKUP.close();
		} catch (Throwable ignored) {
		}
		mainFbBackupAvailable = false;
		mainFbBackupStatus = "cleared";
		mainFbBackupWidth = 0;
		mainFbBackupHeight = 0;
		try {
			PORTAL_DEPTH_SNAPSHOT.close();
		} catch (Throwable ignored) {
		}
		portalDepthSnapshotAvailable = false;
		portalDepthSnapshotStatus = "cleared";
	}
}
