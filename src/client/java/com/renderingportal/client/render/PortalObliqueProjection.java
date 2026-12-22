package com.renderingportal.client.render;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.portal.PortalData;
import net.minecraft.client.renderer.PerspectiveProjectionMatrixBuffer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * v0.9.11-pre39 (Eric Lengyel oblique near plane clipping):
 * 仮想 camera の near clipping plane を portal B 平面と一致するように tilt する
 * projection matrix modification。
 *
 * <h2>解決する問題</h2>
 * pre38 paradigm (= teleport モデル window) で portal A 越しの「左右」 は正しく
 * なったが、 ライさんの観察では「portal A から離れるほど portal B の裏側方向の
 * ブロックが表示される」 (= 仮想 camera が portal B 裏側 c 距離にいて、 view
 * frustum の周辺視野に portal B 裏側方向のブロックが入ってきて描画される)
 * 現象が残った。
 *
 * <h2>paradigm</h2>
 * portal world rendering 時の projection matrix の <strong>3 行目</strong>
 * (= z-clipping 行) だけを書き換えて near plane を portal B 平面と一致させる。
 * これにより:
 * <ul>
 * <li>portal B 平面より「奥」 (= portal B 表側方向 = portal world で見せたい景色)
 * のみ depth test を通過、 描画される</li>
 * <li>portal B 平面より「手前」 (= portal B 裏側方向 = 仮想 camera と同じ side
 * のブロック) は near clip で discard される</li>
 * </ul>
 *
 * <p>
 * far plane は不変、 frustum の底面 / 上面 / 側面も不変。 つまり field-of-view
 * と aspect ratio は元の symmetric perspective と同一なので、 portal A polygon
 * 内に投影される portal world geometry の位置は pre38 と同じ。 違いは「portal B
 * 平面より手前のブロックが clipping される」 だけ。 → 視覚的に「裏側ブロック」
 * だけが消える挙動になる。
 *
 * <h2>Eric Lengyel formula</h2>
 * 参考: <a href="https://terathon.com/code/oblique.html">Modifying the Projection
 * Matrix to Perform Oblique Near-Plane Clipping</a> (Eric Lengyel, 2003)。
 *
 * <p>
 * view space で clip plane {@code C = (a, b, c, d)} が与えられたとき
 * (= {@code a*x + b*y + c*z + d = 0}、 kept side は {@code C·p ≥ 0})、
 * projection matrix {@code M} を以下に書き換える:
 *
 * <pre>
 *   Q = ((sgn(C.x) + M[2][0]) / M[0][0],
 *        (sgn(C.y) + M[2][1]) / M[1][1],
 *        -1,
 *        (1 + M[2][2]) / M[3][2])
 *   C' = C * (2 / dot(C, Q))
 *   M' = M with row 2 (= z-clip row) replaced by C' - (0, 0, 1, 0)
 * </pre>
 *
 * (column-major matrix indexing { @code M[col][row] }、 OpenGL NDC z ∈ [-1, +1] 規約)
 *
 * <h2>shader pack (Iris) への影響</h2>
 * shader pack の sky / cloud / sun composite は <strong>main camera projection</strong>
 * (= portal mod が触る前の projection) を使うので影響なし。 oblique 修正は
 * portal world block rendering (= per-portal, scoped) のみに適用、 portal world
 * rendering 完了後は main projection に戻る (= state は per-frame で復元される)。
 *
 * <h2>{@link PerspectiveProjectionMatrixBuffer} の lifecycle</h2>
 * vanilla helper {@link PerspectiveProjectionMatrixBuffer} で Matrix4f → GpuBufferSlice の
 * upload を行う。 instance は {@link #ensureUploader} で lazy 作成し、
 * {@link #close} で開放 (= mod 終了時に呼ぶ予定、 frame 内では使い回す)。
 */
public final class PortalObliqueProjection {

	/**
	 * デフォルトの clip plane margin (meters)。 portal B 平面の <em>仮想 camera 側</em>
	 * にこれだけ push して、 portal B 表面に張り付く block の fragment が float
	 * precision 揺れに耐えて keep 側に入るようにする。
	 *
	 * <h2>調整履歴</h2>
	 * <ul>
	 * <li><b>pre39:</b> 0.0m (= portal B 平面と完全一致) で導入。 portal B 表面の
	 * fragment が flicker、 動きながら見るとポータルの接地線で「空の sky color」
	 * が露出 (ライさん 2026-04-29 報告)。</li>
	 * <li><b>pre40:</b> 0.05m (= 5cm) で緩和を試みたが flicker は直らず (ライさん
	 * 同日報告)。 5cm では portal B 平面付近の fragment が複数 frame で揺れる
	 * range をカバーできない。</li>
	 * <li><b>pre41:</b> 0.30m (= 30cm) に増やす。 1/3 ブロックの裏側方向 block が
	 * 描画範囲に含まれるが、 portal の通常設置 (= 壁または地面に portal が
	 * 接していて、 portal B の真裏 = main world block) では portal B の真裏に
	 * 30cm 厚の block layer が見える可能性。 ただし carry-over 効果として、
	 * portal A polygon area 内の portal B 平面付近 fragment は確実に keep 側、
	 * flicker が消える期待値。</li>
	 * </ul>
	 *
	 * <p>flicker がまだ残るなら 0.5f (= 半 block) まで増やせる。 「裏側ブロックが
	 * 見える」 観察が再発したら逆方向に減らす (= 例 0.15f, 0.10f)。
	 */
	public static final float DEFAULT_MARGIN_METERS = 0.30f;

	/** UBO upload 用 helper。 lazy 初期化 + frame 間で再利用。 */
	private static volatile PerspectiveProjectionMatrixBuffer uploader;

	/** HUD 用の last status。 */
	private static volatile boolean lastOk = false;
	private static volatile String lastReason = "init";

	private PortalObliqueProjection() {
	}

	public static boolean lastOk() {
		return lastOk;
	}

	public static String lastReason() {
		return lastReason;
	}

	/**
	 * pre38 paradigm の symmetric projection matrix を base として、 Eric Lengyel
	 * formula で portal B 平面を near plane に置き換えた modified projection を返す。
	 *
	 * @param baseProjection main world と同じ symmetric perspective projection
	 *                       (= {@code WorldRendererArgsCache.projection()})
	 * @param viewMatrix     virtual camera の view matrix
	 *                       (= {@code SimplePortalWorldRenderer.computeModelViewMatrix()})
	 * @param toPortal       portal B (= 仮想 camera が見ている、 出口側 portal)
	 * @param marginMeters   clip plane を仮想 camera 側に push する量 (meters、 ≥ 0)。
	 *                       0 のとき portal B 平面と完全一致 (= 厳密だが portal B 表面の
	 *                       fragment が flicker しやすい)。 0.02〜0.10 程度を推奨:
	 *                       portal B 平面に張り付く block の fragment が確実に keep 側に
	 *                       入って flicker しなくなる。 副作用として、 portal B 裏側方向
	 *                       {@code marginMeters} 分のブロックが描画される (= 0.1m なら
	 *                       1/10 ブロック未満なので視覚的に無視できる)。
	 * @return 成功時は modified projection、 失敗時は {@code null} (= caller は base
	 *         projection を fallback で使う)
	 */
	public static Matrix4f compute(Matrix4f baseProjection, Matrix4f viewMatrix,
			PortalData toPortal, float marginMeters) {
		if (baseProjection == null || viewMatrix == null || toPortal == null) {
			lastOk = false;
			lastReason = "null-arg";
			return null;
		}

		Vec3 centerWorldVec = toPortal.center();
		Vec3 normalWorldVec = toPortal.normal();
		Vector4f centerView = new Vector4f(
				(float) centerWorldVec.x,
				(float) centerWorldVec.y,
				(float) centerWorldVec.z,
				1.0f);
		viewMatrix.transform(centerView);
		Vector4f normalView4 = new Vector4f(
				(float) normalWorldVec.x,
				(float) normalWorldVec.y,
				(float) normalWorldVec.z,
				0.0f);
		viewMatrix.transform(normalView4);
		Vector3f normalView = new Vector3f(normalView4.x, normalView4.y, normalView4.z);
		float lenSq = normalView.lengthSquared();
		if (lenSq < 1.0e-8f) {
			lastOk = false;
			lastReason = "degenerate-normal";
			return null;
		}
		normalView.normalize();

		// d は plane equation {@code n · p + d = 0} の bias term。 plane が portal B
		// center を通るとき {@code d = -(n · center_view)}。 marginMeters > 0 で
		// {@code d} を増やす (= 正方向にずらす) と plane は仮想 camera 側に push され、
		// kept region が marginMeters 分広がる (= portal B 表面の fragment が flicker
		// しなくなる)。
		float d = -(normalView.x * centerView.x
				+ normalView.y * centerView.y
				+ normalView.z * centerView.z) + marginMeters;

		Vector4f clipPlane = new Vector4f(normalView.x, normalView.y, normalView.z, d);

		Matrix4f modified = new Matrix4f(baseProjection);

		float m00 = modified.m00();
		float m11 = modified.m11();
		float m20 = modified.m20();
		float m21 = modified.m21();
		float m22 = modified.m22();
		float m32 = modified.m32();

		if (Math.abs(m00) < 1.0e-8f || Math.abs(m11) < 1.0e-8f || Math.abs(m32) < 1.0e-8f) {
			lastOk = false;
			lastReason = String.format("singular-base m00=%.4f m11=%.4f m32=%.4f",
					m00, m11, m32);
			return null;
		}

		Vector4f q = new Vector4f();
		q.x = (signum(clipPlane.x) + m20) / m00;
		q.y = (signum(clipPlane.y) + m21) / m11;
		q.z = -1.0f;
		q.w = (1.0f + m22) / m32;

		float dot = clipPlane.dot(q);
		if (Math.abs(dot) < 1.0e-6f) {
			lastOk = false;
			lastReason = "dot-zero";
			return null;
		}

		Vector4f cScaled = new Vector4f(clipPlane).mul(2.0f / dot);

		modified.m02(cScaled.x);
		modified.m12(cScaled.y);
		modified.m22(cScaled.z + 1.0f);
		modified.m32(cScaled.w);

		lastOk = true;
		lastReason = String.format(
				"ok n=(%.2f,%.2f,%.2f) d=%.2f cz=%.4f",
				normalView.x, normalView.y, normalView.z, d, cScaled.z + 1.0f);
		return modified;
	}

	/**
	 * Eric Lengyel formula で使う {@code sgn} 関数。
	 * {@code 0} には {@code 0} を返すと q corner が縮退するので、
	 * 厳密に {@code +1 / -1 / 0} を返す。
	 */
	private static float signum(float v) {
		if (v > 0.0f)
			return 1.0f;
		if (v < 0.0f)
			return -1.0f;
		return 0.0f;
	}

	/**
	 * {@link Matrix4f} を UBO に upload して {@link GpuBufferSlice} を返す。
	 * 戻り値の slice は {@code RenderPass.setUniform("Projection", slice)} に渡す。
	 */
	public static GpuBufferSlice upload(Matrix4f matrix) {
		if (matrix == null) {
			return null;
		}
		try {
			PerspectiveProjectionMatrixBuffer u = ensureUploader();
			return u.getBuffer(matrix);
		} catch (Throwable th) {
			RenderingPortalMod.LOGGER.error("PortalObliqueProjection.upload failed", th);
			return null;
		}
	}

	private static PerspectiveProjectionMatrixBuffer ensureUploader() {
		PerspectiveProjectionMatrixBuffer u = uploader;
		if (u != null) {
			return u;
		}
		synchronized (PortalObliqueProjection.class) {
			if (uploader == null) {
				uploader = new PerspectiveProjectionMatrixBuffer("portal-oblique-near");
			}
			return uploader;
		}
	}

	/**
	 * mod 終了時 (= {@code CLIENT_STOPPING}) に GpuBuffer を開放する。
	 */
	public static void close() {
		PerspectiveProjectionMatrixBuffer u = uploader;
		if (u != null) {
			try {
				u.close();
			} catch (Throwable ignored) {
			}
			uploader = null;
		}
	}
}
