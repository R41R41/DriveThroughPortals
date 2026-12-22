package com.renderingportal.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.renderingportal.block.PortalBlockEntity;
import com.renderingportal.client.PortalClientManager;
import com.renderingportal.client.render.simple.PortalTextureManager;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.UUID;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Portal anchor block の {@link BlockEntityRenderer}。
 *
 * <p>v0.9.4 から、リンク済かつ {@link PortalTextureManager} に target texture が
 * 登録されている portal について、portal の 3x3 表面に target color texture を
 * 貼り付ける quad を描画する。
 *
 * <p>vanilla の {@code portal_*_linked} block model（半透明紫）はリンク済の場合
 * 後段で本クラスが描き直すが、まだ {@link PortalTextureManager#isReady} が
 * {@code false} の間（最初の数フレーム）はモデル側の半透明紫が見える。これは
 * 「まだ portal target が描画されてない」サインとして許容する。
 *
 * <p>quad は {@link RenderTypes#entityTranslucent(Identifier, boolean)}
 * （cull=false; 両面描画）で描く。これにより portal の裏側からも target が
 * 見える。
 *
 * <h3>UV mapping と window モデル (pre4-a.8 以降)</h3>
 * portal target framebuffer は {@code PortalRenderer.ensureTargetSize} により
 * player の画面と同じ解像度で確保され、その中に {@code PortalCamera} (=
 * window モデルで portal-transformed された player camera) から見た world が
 * 描画される。すなわち portal target の (sx, sy) ピクセルは
 * {@code 「player の画面の (sx, sy) に対応する ray が portal を通り抜けた向こう
 * の world」} の色を持っている。
 *
 * <p>portal A の表面は **窓** であり、player から見て portal A の枠内に見える
 * 部分は portal target の **同じ screen 位置の pixel** をサンプリングしなければ
 * ならない。これを実現するため、portal A の各 vertex の world 位置を player の
 * {@code projection × modelView} で投影 → NDC ((-1..+1)) → screen UV ((0..1)) に
 * 変換し、その UV を vertex consumer に渡す。GPU 側の perspective-correct
 * interpolation により、portal 表面の各 fragment は「fragment の screen 上の
 * 位置 / 画面サイズ」の UV で portal target をサンプリングし、正しい window
 * 距離感が得られる (Immersive Portals 等と同じ手法)。
 *
 * <p>{@code WorldRendererArgsCache} がまだ matrix を capture していない最初の
 * 数 frame では従来の 0..1 UV にフォールバック (texture 全体を貼るので歪むが、
 * portal が ready になる前なのでほぼ目立たない)。
 *
 * <p>pre4-a.6/a.7 までの flipUV 処理は teleport モデル / window モデル両方で
 * 「全画面 UV を正/逆方向に貼る」前提だったが、screen-space UV mapping では
 * vertex の world 位置から自動的に正しい UV が出るので不要。
 *
 * <h3>tessellation で perspective-correct 補間誤差を抑制 (pre4-a.10)</h3>
 * pre4-a.8 では portal 表面を 1 quad (4 vertex) で描いていたが、4 vertex に
 * 渡した {@code u = NDC.x} は world space で affine ではない (perspective divide
 * 済み)。GPU の perspective-correct interpolation は「world space で affine な
 * attribute」を前提としているため、4 vertex 間の中間 fragment の UV が
 * 「世界座標で線形」に補間され、本来の screen 位置とズレる (山型シェブロン /
 * 水平線が portal 中央に追従する歪み)。
 *
 * <p>対策として portal 表面を {@code SUBDIVISIONS_PER_BLOCK × block 数} の grid
 * に細分化し、各 sub-quad の 4 vertex で screen UV を CPU 計算する。sub-quad が
 * 小さいので「world ↔ screen の非線形性」が無視できる程度になる。3×3 portal で
 * 12×12 = 144 sub-quad / 169 vertex 計算 / portal、1 frame に portal 2 つでも
 * 数百 vertex 程度で軽量。custom shader を書かずに vanilla shader のまま window
 * 距離感を正しく描画できる。
 *
 * <p>{@link SubmitNodeCollector#submitParticleGroup} は MatrixStack.Entry と
 * VertexConsumer を渡してくる callback。callback の中で 4 vertex 書けば 1 quad。
 * vanilla の {@code AbstractEndPortalBlockEntityRenderer} と同じパターン。
 */
public final class PortalBlockEntityRenderer
		implements BlockEntityRenderer<PortalBlockEntity, PortalBlockEntityRenderState> {

	private static final int FULL_BRIGHT_LIGHT = 0x00F000F0;
	private static final int OPAQUE_WHITE = 0xFFFFFFFF;
	/**
	 * portal 1 block あたりの tessellation 分割数。screen-space UV mapping の
	 * perspective-correct interpolation 誤差を抑えるための sub-quad 細分化。
	 * 値が大きいほど歪みが少なくなるが vertex 数が n² で増える。
	 * 3×3 portal で 4 → 12×12 = 144 sub-quad、近接視点でも視認できる歪みは
	 * ほぼ消える程度。重ければ 3 や 2 まで下げてよい。
	 */
	private static final int SUBDIVISIONS_PER_BLOCK = 4;

	public PortalBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
	}

	@Override
	public PortalBlockEntityRenderState createRenderState() {
		return new PortalBlockEntityRenderState();
	}

	@Override
	public void extractRenderState(
			PortalBlockEntity blockEntity,
			PortalBlockEntityRenderState state,
			float tickProgress,
			Vec3 cameraPos,
			ModelFeatureRenderer.CrumblingOverlay crumblingOverlay
	) {
		BlockEntityRenderState.extractBase(blockEntity, state, crumblingOverlay);
		state.facing = blockEntity.getFacing();
		state.linked = blockEntity.getLinkedPortalId().isPresent();
		state.width = blockEntity.getWidth();
		state.height = blockEntity.getHeight();
		state.portalId = blockEntity.isDataReceived() ? blockEntity.getPortalId() : null;
		if (blockEntity.isDataReceived()) {
			PortalClientManager.update(blockEntity);
		}
	}

	@Override
	public void submit(
			PortalBlockEntityRenderState state,
			PoseStack matrices,
			SubmitNodeCollector queue,
			CameraRenderState cameraRenderState
	) {
		UUID portalId = state.portalId;
		if (portalId == null || !state.linked || state.facing.getAxis() == Direction.Axis.Y) {
			// Floor / ceiling portals are drawn as a plain plate by the block model (no see-through yet).
			return;
		}
		if (!PortalTextureManager.isReady(portalId)) {
			return;
		}
		// v0.10.0-pre21 (Plan B Phase 3.2): RT composite paradigm では portal mesh
		// 描画を skip する (= phase 2 の compositePortalRT が portal の唯一経路に
		// なり、 二重描画 + leak path 解消)。 詳細は
		// PortalRenderer.shouldRenderPortalBlockMesh() の Javadoc 参照。
		if (!PortalRenderer.shouldRenderPortalBlockMesh()) {
			return;
		}

		Identifier identifier = PortalTextureManager.identifierFor(portalId);
		RenderType layer = RenderTypes.entityTranslucent(identifier, false);

		Direction facing = state.facing;
		int width = Math.max(1, state.width);
		int height = Math.max(1, state.height);

		// pre4-a.9: 表側 quad と裏側 quad は screen-space UV 下では同じ UV を持ち、
		// 両方描画すると z-fight 相当の二重描画ジャギーが出る。camera が portal の
		// 表側 (= facing 方向) にあるかを判定し、その側の quad だけを描画する。
		// マルチプレイでは各クライアントが自分視点で描画するので、他プレイヤーが
		// 反対側にいる場合でも自分の描画には影響しない。
		Vec3 cameraPos = cameraRenderState.pos;
		BlockPos portalPos = state.blockPos;
		Vec3 portalCenter = new Vec3(
				portalPos.getX() + 0.5,
				portalPos.getY() + 0.5,
				portalPos.getZ() + 0.5);
		Vec3 delta = cameraPos.subtract(portalCenter);
		Vec3i normal = facing.getUnitVec3i();
		boolean cameraInFront = (delta.x * normal.getX() + delta.z * normal.getZ()) > 0;

		queue.submitCustomGeometry(matrices, layer, (entry, consumer) -> {
			renderPortalQuad(entry, consumer, facing, width, height, cameraInFront);
		});
	}

	@Override
	public boolean shouldRenderOffScreen() {
		return true;
	}

	@Override
	public int getViewDistance() {
		return 96;
	}

	private static void renderPortalQuad(
			PoseStack.Pose entry,
			VertexConsumer consumer,
			Direction facing,
			int width,
			int height,
			boolean cameraInFront
	) {
		Plane plane = Plane.fromFacing(facing);
		// placeSurfaceBlocks は anchor を 3x3 の bottom-center に置くので
		// 水平方向は anchor block center を 0 として ±halfWidth で対称展開、
		// 垂直方向は anchor block の底 (y=0) から上に height ブロック分展開する。
		float halfWidth = width * 0.5f;
		// The anchor is not the center of the plate when the width is even (see PortalMath.minIndex).
		float shift = (com.renderingportal.portal.PortalMath.minIndex(width) + com.renderingportal.portal.PortalMath.maxIndex(width)) * 0.5f;
		float minU = -halfWidth + shift;
		float maxU = halfWidth + shift;
		float minY = 0.0f;
		float maxY = height;
		float depthFront = 0.501f;
		float depthBack = 0.499f;

		// pre4-a.8: window モデルの正しい距離感を出すため screen-space UV mapping
		// を使う。WorldRendererArgsCache が capture 済みなら screen-space UV、
		// まだなら fallback で従来の 0..1 UV を使う。
		// pre4-a.9: 表/裏で同一 UV による二重描画ジャギーを避けるため、camera 側
		// にある面のみ描画する (両面描画は fallback path のみ)。
		Matrix4f playerModelView = WorldRendererArgsCache.modelView();
		Matrix4f playerProjection = WorldRendererArgsCache.projection();
		boolean useScreenSpaceUV = playerModelView != null && playerProjection != null;

		if (useScreenSpaceUV) {
			if (cameraInFront) {
				quadScreenSpace(entry, consumer, plane, minU, minY, maxU, maxY, depthFront,
						playerModelView, playerProjection);
			} else {
				quadScreenSpace(entry, consumer, plane.flipped(), maxU, minY, minU, maxY, depthBack,
						playerModelView, playerProjection);
			}
		} else {
			quadFallback(entry, consumer, plane, minU, minY, maxU, maxY, depthFront, true);
			quadFallback(entry, consumer, plane.flipped(), maxU, minY, minU, maxY, depthBack, false);
		}
	}

	/**
	 * Screen-space UV mapping (window モデル) で portal 表面を tessellate しながら
	 * 多数の sub-quad に分割して書く。
	 *
	 * <p>各 grid 点の local 位置を {@code entry.getPositionMatrix()} で
	 * camera-relative world space に持っていき、さらに player の
	 * {@code modelView × projection} で clip space に投影する。Perspective divide
	 * で NDC を取得し、{@code (NDC.xy * 0.5 + 0.5)} を UV として grid 点配列に
	 * 保存する。
	 *
	 * <p>その後、grid を {@code subdivisionsU × subdivisionsV} の sub-quad に
	 * 分割し、各 sub-quad の 4 vertex (= grid 点 4 つ) を vanilla quad 順
	 * (BL, BR, TR, TL) で emit する。sub-quad が十分小さければ、GPU の
	 * perspective-correct interpolation がやる「world space で affine な attribute
	 * の補間」と「実際の screen 位置」のズレが視認できないレベルに収まる。
	 *
	 * <p>vertex の clip space {@code w} が異なる (portal が斜めに見える)
	 * 場合、texCoord に NDC を直接渡すと GPU の補間が「world space affine」前提と
	 * ずれる。pre4-a.8 では 4 vertex のみだったため近接視点で山型歪みが発生。
	 * pre4-a.10 で tessellation 化。
	 *
	 * @param playerModelView player camera の modelView (world → view)。
	 * @param playerProjection player camera の projection (view → clip)。
	 */
	private static void quadScreenSpace(
			PoseStack.Pose entry,
			VertexConsumer consumer,
			Plane plane,
			float leftU,
			float bottomY,
			float rightU,
			float topY,
			float depth,
			Matrix4f playerModelView,
			Matrix4f playerProjection
	) {
		Matrix4f localToCameraRelative = entry.pose();
		float nx = plane.normalX();
		float nz = plane.normalZ();

		// portal の幅・高さに応じて subdivision 数を決定。
		float widthBlocks = Math.abs(rightU - leftU);
		float heightBlocks = Math.abs(topY - bottomY);
		int subdivisionsU = Math.max(1, (int) Math.ceil(widthBlocks * SUBDIVISIONS_PER_BLOCK));
		int subdivisionsV = Math.max(1, (int) Math.ceil(heightBlocks * SUBDIVISIONS_PER_BLOCK));
		int countU = subdivisionsU + 1;
		int countV = subdivisionsV + 1;

		// grid 点ごとに position と screen UV を pre-compute (重複 vertex の matrix
		// mult を避けるため)。
		int total = countU * countV;
		float[] posX = new float[total];
		float[] posY = new float[total];
		float[] posZ = new float[total];
		float[] uvU = new float[total];
		float[] uvV = new float[total];

		Vector4f scratch = new Vector4f();
		for (int j = 0; j < countV; j++) {
			float ty = (countV == 1) ? 0.0f : (float) j / (float) (countV - 1);
			float py = Mth.lerp(ty, bottomY, topY);
			for (int i = 0; i < countU; i++) {
				float tx = (countU == 1) ? 0.0f : (float) i / (float) (countU - 1);
				float pu = Mth.lerp(tx, leftU, rightU);
				float px = plane.x(pu, depth);
				float pz = plane.z(pu, depth);

				int idx = j * countU + i;
				posX[idx] = px;
				posY[idx] = py;
				posZ[idx] = pz;

				scratch.set(px, py, pz, 1.0f);
				localToCameraRelative.transform(scratch);
				playerModelView.transform(scratch);
				playerProjection.transform(scratch);

				if (scratch.w > 1e-4f) {
					float invW = 1.0f / scratch.w;
					uvU[idx] = scratch.x * invW * 0.5f + 0.5f;
					uvV[idx] = scratch.y * invW * 0.5f + 0.5f;
				} else {
					// camera 後方の vertex は near plane で切られるが念のため
					// 中央に倒しておく (ほぼ見えない領域)。
					uvU[idx] = 0.5f;
					uvV[idx] = 0.5f;
				}
			}
		}

		// 各 sub-quad の 4 vertex を BL, BR, TR, TL の順で emit。
		for (int j = 0; j < subdivisionsV; j++) {
			for (int i = 0; i < subdivisionsU; i++) {
				int blIdx = j * countU + i;
				int brIdx = j * countU + (i + 1);
				int trIdx = (j + 1) * countU + (i + 1);
				int tlIdx = (j + 1) * countU + i;

				writeVertex(consumer, localToCameraRelative,
						posX[blIdx], posY[blIdx], posZ[blIdx],
						uvU[blIdx], uvV[blIdx], nx, nz);
				writeVertex(consumer, localToCameraRelative,
						posX[brIdx], posY[brIdx], posZ[brIdx],
						uvU[brIdx], uvV[brIdx], nx, nz);
				writeVertex(consumer, localToCameraRelative,
						posX[trIdx], posY[trIdx], posZ[trIdx],
						uvU[trIdx], uvV[trIdx], nx, nz);
				writeVertex(consumer, localToCameraRelative,
						posX[tlIdx], posY[tlIdx], posZ[tlIdx],
						uvU[tlIdx], uvV[tlIdx], nx, nz);
			}
		}
	}

	/**
	 * Fallback: WorldRendererArgsCache がまだ capture 前のフレームで使う旧
	 * 0..1 UV mapping。screen-space UV mode に比べて距離感が歪むが、portal
	 * target が ready になる前の数 frame だけなので目立たない。
	 *
	 * @param flipUV  裏面側で UV を水平反転するか。teleport→window モデル化
	 *                (pre4-a.6) と表裏 flip の入れ替え (pre4-a.7) との互換用。
	 */
	private static void quadFallback(
			PoseStack.Pose entry,
			VertexConsumer consumer,
			Plane plane,
			float leftU,
			float bottomY,
			float rightU,
			float topY,
			float depth,
			boolean flipUV
	) {
		float u0 = flipUV ? 1.0f : 0.0f;
		float u1 = flipUV ? 0.0f : 1.0f;
		float v0 = 0.0f;
		float v1 = 1.0f;

		Matrix4f matrix = entry.pose();
		float nx = plane.normalX();
		float nz = plane.normalZ();

		writeVertex(consumer, matrix,
				plane.x(leftU, depth), bottomY, plane.z(leftU, depth),
				u0, v0, nx, nz);
		writeVertex(consumer, matrix,
				plane.x(rightU, depth), bottomY, plane.z(rightU, depth),
				u1, v0, nx, nz);
		writeVertex(consumer, matrix,
				plane.x(rightU, depth), topY, plane.z(rightU, depth),
				u1, v1, nx, nz);
		writeVertex(consumer, matrix,
				plane.x(leftU, depth), topY, plane.z(leftU, depth),
				u0, v1, nx, nz);
	}

	private static void writeVertex(
			VertexConsumer consumer,
			Matrix4f matrix,
			float x, float y, float z,
			float u, float v,
			float nx, float nz
	) {
		consumer.addVertex(matrix, x, y, z)
				.setColor(OPAQUE_WHITE)
				.setUv(u, v)
				.setOverlay(OverlayTexture.NO_OVERLAY)
				.setLight(FULL_BRIGHT_LIGHT)
				.setNormal(nx, 0.0f, nz);
	}

	private record Plane(float rightX, float rightZ, float normalX, float normalZ) {
		static Plane fromFacing(Direction facing) {
			return switch (facing) {
				case NORTH -> new Plane(1.0f, 0.0f, 0.0f, -1.0f);
				case SOUTH -> new Plane(-1.0f, 0.0f, 0.0f, 1.0f);
				case EAST -> new Plane(0.0f, 1.0f, 1.0f, 0.0f);
				case WEST -> new Plane(0.0f, -1.0f, -1.0f, 0.0f);
				default -> new Plane(1.0f, 0.0f, 0.0f, -1.0f);
			};
		}

		Plane flipped() {
			return new Plane(rightX, rightZ, -normalX, -normalZ);
		}

		float x(float horizontal, float depth) {
			return 0.5f + rightX * horizontal + normalX * (depth - 0.5f);
		}

		float z(float horizontal, float depth) {
			return 0.5f + rightZ * horizontal + normalZ * (depth - 0.5f);
		}
	}
}
