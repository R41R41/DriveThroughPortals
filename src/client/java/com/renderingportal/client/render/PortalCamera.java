package com.renderingportal.client.render;

import com.renderingportal.mixin.client.CameraInvoker;
import com.renderingportal.portal.PortalData;
import com.renderingportal.portal.PortalTransform;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Portal A → Portal B の仮想カメラ計算。
 *
 * <p>{@link Camera} 自体は Mojang により immutable に近い形で扱われるため、
 * 仮想カメラの位置・向きは別途保持し、描画時に Accessor 経由で書き戻す。
 *
 * <h2>v0.10.0+ 再帰描画対応</h2>
 * 再帰描画 (= portal の中に別 portal が見える) では「parent virtualCamera を
 * baseCamera にして child virtualCamera を derive」 する必要がある。 そのため
 * {@link #fromCamera(Camera)} で realCamera を {@code PortalCamera} に変換する
 * helper と、 {@link #derive(PortalCamera, PortalData, PortalData)} の
 * overload を v0.10.0-pre1 で追加。 内部は既存 {@link #derive(Vec3d, Vector3fc, float,
 * PortalData, PortalData)} に委譲。
 */
public final class PortalCamera {
	public final Vec3 position;
	public final float yaw;
	public final float pitch;
	public final Vector3f forward;

	private PortalCamera(Vec3 position, float yaw, float pitch, Vector3f forward) {
		this.position = position;
		this.yaw = yaw;
		this.pitch = pitch;
		this.forward = forward;
	}

	/**
	 * v0.10.0-pre1: vanilla {@link Camera} を {@code PortalCamera} に変換する
	 * (= 再帰描画 root 段で realCamera を統一型に揃える用)。
	 */
	public static PortalCamera fromCamera(Camera baseCamera) {
		Vec3 pos = ((CameraInvoker) (Object) baseCamera).renderingportalmod$getPos();
		Vector3fc fwd = baseCamera.forwardVector();
		return new PortalCamera(
				pos, baseCamera.yRot(), baseCamera.xRot(),
				new Vector3f(fwd.x(), fwd.y(), fwd.z()));
	}

	public static PortalCamera derive(Camera baseCamera, PortalData from, PortalData to) {
		Vec3 basePos = ((CameraInvoker) (Object) baseCamera).renderingportalmod$getPos();
		Vector3fc baseForward = baseCamera.forwardVector();
		return derive(basePos, baseForward, baseCamera.xRot(), from, to);
	}

	/**
	 * v0.10.0-pre1: parent {@code PortalCamera} (= 再帰前段の virtualCamera)
	 * から child virtualCamera を derive する overload。
	 */
	public static PortalCamera derive(PortalCamera baseCamera, PortalData from, PortalData to) {
		return derive(baseCamera.position, baseCamera.forward, baseCamera.pitch, from, to);
	}

	/**
	 * v0.10.0-pre1: 共通 backbone。 realCamera / parent virtualCamera どちらの
	 * source からも derive できるよう、 「basePos + baseForward + basePitch」
	 * の primitive な camera state を引数で受ける。
	 */
	public static PortalCamera derive(Vec3 basePos, Vector3fc baseForward, float basePitch,
			PortalData from, PortalData to) {
		Vec3 virtualPos = PortalTransform.transformPoint(from, to, basePos);

		// v0.9.11-pre37: forward は portal frame の幾何学的変換 (= transformVector)
		// で portal A → portal B にマップする。 これは数学的に最も信頼できる
		// direction transformation。
		Vec3 forward3d = new Vec3(baseForward.x(), baseForward.y(), baseForward.z());
		Vec3 virtualForward = PortalTransform.transformVector(from, to, forward3d);

		// v0.9.11-pre37: yaw を transformYaw から forward 逆算に変更。 旧実装
		// {@code yaw = transformYaw(yaw_M)} の formula
		// {@code delta = facing_to.degree - facing_from.degree + 180} は
		// 「main camera が portal A 中心方向を見ている」 という暗黙の仮定で導出
		// されており、 main yaw が portal A facing と整合しない direction
		// (= 斜め / 離れた位置から portal を見る、 main forward が portal A
		// 中心方向 と異なる方向) では transformYaw 結果と transformVector で
		// 計算した forward direction の yaw が一致しない bug があった
		// (= pre36 の NDC delta HUD で portal B 4 corner が view space で
		// 左右非対称に投影されることを確認)。
		//
		// 修正: virtualForward (= transformVector で計算、 = 幾何学的に正確)
		// から yaw を逆算する。 Minecraft の forward formula は
		// {@code forward.x = -sin(yaw_rad) * cos(pitch_rad)},
		// {@code forward.z = cos(yaw_rad) * cos(pitch_rad)} なので、
		// 水平成分 (forward.x, forward.z) から
		// {@code yaw = atan2(-forward.x, forward.z)} で逆算可能。
		// これにより forward と yaw が構造的に整合し、
		// 任意の main yaw / portal facing 組み合わせで正しい view direction
		// が得られる。
		//
		// pitch は引き続き base pitch そのまま (= 「水平壁同士の portal なら
		// pitch transform 不要」 の前提を維持)。 床/天井 portal や傾いた
		// portal を将来扱う場合は forward.y からの逆算 + actual 3D forward
		// (現在の getHorizontalPlane は水平成分のみ返す可能性あり) への
		// 切替が必要になる。
		float yaw = (float) Math.toDegrees(
				Math.atan2(-virtualForward.x, virtualForward.z));

		return new PortalCamera(
				virtualPos,
				yaw,
				basePitch,
				new Vector3f((float) virtualForward.x, (float) virtualForward.y, (float) virtualForward.z));
	}
}
