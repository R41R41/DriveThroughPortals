package com.renderingportal.client.render.simple;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.renderingportal.RenderingPortalMod;
import com.renderingportal.client.render.PortalCamera;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Simplified portal renderer 用の chunk batcher。
 *
 * <h2>責務</h2>
 * 仮想カメラ {@link PortalCamera} 周辺の半径 {@link #RADIUS} ブロック範囲を走査し、
 * vanilla {@link BlockRenderDispatcher} で BakedQuad を {@link BufferBuilder} に展開する。
 * 結果は {@link Result} としてラップし、呼び出し側が描画後に {@link Result#close()}
 * すれば allocator + built buffer が解放される。
 *
 * <h2>戦略 Y v0.9.5-pre8: multi-pass 化</h2>
 * pre7 までは SOLID + CUTOUT 全部を 1 つの BufferBuilder にまとめ、
 * {@code RenderPipelines.SOLID_BLOCK} 1 本で描画していたが、SOLID_BLOCK
 * pipeline の alpha discard 設定が CUTOUT layer の葉/花/草と合わず、
 * 透明 pixel が「白っぽい四角」として残る描画バグがあった。
 *
 * <p>pre8 からは layer ごとに 2 つの {@link BufferBuilder}
 * （SOLID 用 / CUTOUT 用）に振り分けて出力する。呼び出し側
 * （{@link SimplePortalWorldRenderer}）はそれぞれを別 pipeline /
 * 別 RenderPass で描画する。
 *
 * <p>出力 vertex format はどちらも vanilla
 * {@link DefaultVertexFormat#BLOCK}。
 *
 * <h2>制約 / 将来課題</h2>
 * <ul>
 *   <li>毎フレーム batch する。chunk 単位の cache は {@code v0.9.6+} で導入予定。</li>
 *   <li>TRANSLUCENT / TRIPWIRE は未対応（blend 設定が違うので別 pass が必要）。</li>
 *   <li>entity / block entity / fluid は描画しない。</li>
 *   <li>frustum culling 未実装。半径 {@link #RADIUS} 内を全 block 走査するので最初は小さく抑える。</li>
 * </ul>
 */
public final class SimplePortalChunkBatcher {

	/**
	 * 仮想カメラ位置を中心にした、走査する立方体の半径（block 単位）。
	 * 大きくすると見える範囲が広がるが batch 時間が立方比例で増える。
	 *
	 * <p>pre2.1 で 6 → 32 に増加。R=6 だと portal 内に「水平線」が形成されず、
	 * 仮想カメラ近傍 数 block の地面しか描画されない問題があった。
	 * 走査量の爆増は球体カット + frustum cone culling で抑制する。
	 */
	public static final int RADIUS = 32;

	/**
	 * Frustum cone culling の閾値。仮想カメラ {@code forward} と
	 * (block - cameraPos) を正規化した dot product がこの値より小さい block は
	 * 「後方」として skip する。
	 *
	 * <ul>
	 *   <li>{@code 1.0}  = forward 方向のみ（cone 角度 0°）</li>
	 *   <li>{@code 0.0}  = 前方半球のみ（cone 角度 180°）</li>
	 *   <li>{@code -0.3} = 前方半球 + 後方少し（cone 角度 ≈ 252°）</li>
	 * </ul>
	 *
	 * <p>Minecraft の FOV は 70° なのでもっとタイトな cone でも理論上は OK だが、
	 * 仮想カメラの forward と「実際にレンダリングされる視野」の対応が完全には
	 * 一致しないため少し広めにとる。</p>
	 */
	private static final double FRUSTUM_DOT_THRESHOLD = -0.3;

	/**
	 * 1 batch で確保する初期 vertex バッファ容量。VertexFormat の
	 * 1 vertex あたりサイズ × 推定 vertex 数。実際にはこの倍以上に動的拡張される。
	 */
	private static final int INITIAL_VERTEX_CAPACITY_BYTES =
			DefaultVertexFormat.BLOCK.getVertexSize() * 4 * 6 * 256;

	/**
	 * 直近 bake() の統計情報（HUD / log 用）。bake が早期に null を返した場合でも
	 * これらだけは更新される。読み手が race を気にしないよう volatile にしておく。
	 */
	private static volatile int lastSolidCount = 0;
	private static volatile int lastCutoutCount = 0;
	private static volatile int lastSkippedTranslucent = 0;
	private static volatile int lastScannedBlocks = 0;
	private static volatile int lastCulledFrustum = 0;
	private static volatile int lastCulledSphere = 0;

	public static int lastSolidCount() {
		return lastSolidCount;
	}

	public static int lastCutoutCount() {
		return lastCutoutCount;
	}

	public static int lastSkippedTranslucent() {
		return lastSkippedTranslucent;
	}

	public static int lastScannedBlocks() {
		return lastScannedBlocks;
	}

	public static int lastCulledFrustum() {
		return lastCulledFrustum;
	}

	public static int lastCulledSphere() {
		return lastCulledSphere;
	}

	private SimplePortalChunkBatcher() {
	}

	/**
	 * 仮想カメラ周辺を走査して BakedQuad を集める。
	 *
	 * @return SOLID または CUTOUT のいずれかに 1 つでも block が出力されれば
	 *         {@link Result}、両方とも空なら {@code null}。{@code null} 以外を
	 *         返した場合、呼び出し側は使い終わったら必ず {@link Result#close()} を呼ぶこと。
	 */
	@Nullable
	public static Result bake(ClientLevel world, PortalCamera virtualCamera) {
		if (world == null || virtualCamera == null) {
			return null;
		}
		Minecraft client = Minecraft.getInstance();
		if (client == null) {
			return null;
		}
		BlockRenderDispatcher blockRenderManager = client.getBlockRenderer();
		if (blockRenderManager == null) {
			return null;
		}

		// SOLID と CUTOUT で別 BufferAllocator + BufferBuilder を持つ。
		// BufferAllocator は 1 つの BufferBuilder に対応する単一バッファなので、
		// 2 layer 分を独立して build したいなら allocator も 2 つ必要。
		ByteBufferBuilder solidAllocator = new ByteBufferBuilder(INITIAL_VERTEX_CAPACITY_BYTES);
		BufferBuilder solidBuilder = new BufferBuilder(
				solidAllocator, VertexFormat.Mode.QUADS,
				DefaultVertexFormat.BLOCK);

		ByteBufferBuilder cutoutAllocator = new ByteBufferBuilder(INITIAL_VERTEX_CAPACITY_BYTES);
		BufferBuilder cutoutBuilder = new BufferBuilder(
				cutoutAllocator, VertexFormat.Mode.QUADS,
				DefaultVertexFormat.BLOCK);

		PoseStack matrices = new PoseStack();
		RandomSource random = RandomSource.create();
		List<BlockModelPart> parts = new ArrayList<>();

		BlockPos center = BlockPos.containing(
				virtualCamera.position.x, virtualCamera.position.y, virtualCamera.position.z);
		int minX = center.getX() - RADIUS;
		int minY = center.getY() - RADIUS;
		int minZ = center.getZ() - RADIUS;
		int maxX = center.getX() + RADIUS;
		int maxY = center.getY() + RADIUS;
		int maxZ = center.getZ() + RADIUS;
		final int radiusSquared = RADIUS * RADIUS;

		// 仮想カメラの forward を frustum culling に使う。Vec3d で扱う方が
		// 計算精度が出る（block 距離 32 以上での float 誤差を避ける）。
		final double camX = virtualCamera.position.x;
		final double camY = virtualCamera.position.y;
		final double camZ = virtualCamera.position.z;
		final double fwdX = virtualCamera.forward.x();
		final double fwdY = virtualCamera.forward.y();
		final double fwdZ = virtualCamera.forward.z();
		// forward が正規化されてない可能性に備えて長さを 1 に揃える。
		final double fwdLen = Math.sqrt(fwdX * fwdX + fwdY * fwdY + fwdZ * fwdZ);
		final double nfX = fwdLen > 1e-6 ? fwdX / fwdLen : 0.0;
		final double nfY = fwdLen > 1e-6 ? fwdY / fwdLen : 0.0;
		final double nfZ = fwdLen > 1e-6 ? fwdZ / fwdLen : -1.0;

		int solidBlocksRendered = 0;
		int cutoutBlocksRendered = 0;
		int solidBlocks = 0;
		int cutoutBlocks = 0;
		int skippedTranslucent = 0;
		int scannedBlocks = 0;
		int culledFrustum = 0;
		int culledSphere = 0;
		BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
		try {
			for (int y = minY; y <= maxY; y++) {
				double dy = (y + 0.5) - camY;
				for (int z = minZ; z <= maxZ; z++) {
					double dz = (z + 0.5) - camZ;
					for (int x = minX; x <= maxX; x++) {
						double dx = (x + 0.5) - camX;

						// (a) 球体カット: 立方体の角を捨てて π/6 ≈ 52% に削減。
						double distSq = dx * dx + dy * dy + dz * dz;
						if (distSq > radiusSquared) {
							culledSphere++;
							continue;
						}

						// (b) frustum cone culling: 仮想カメラ後方を捨てる。
						//   nf · d / |d| が threshold より小さい = forward から大きく外れている。
						//   |d| = sqrt(distSq); 0 除算は中心 block (distSq≈0) で起きるので skip しない。
						if (distSq > 0.25) {
							double dotN = (nfX * dx + nfY * dy + nfZ * dz) / Math.sqrt(distSq);
							if (dotN < FRUSTUM_DOT_THRESHOLD) {
								culledFrustum++;
								continue;
							}
						}

						mutable.set(x, y, z);
						if (!world.hasChunk(x >> 4, z >> 4)) {
							continue;
						}
						BlockState state = world.getBlockState(mutable);
						if (state.isAir()) {
							continue;
						}
						scannedBlocks++;
						if (state.getRenderShape() != RenderShape.MODEL) {
							continue;
						}

						ChunkSectionLayer blockLayer;
						try {
							blockLayer = ItemBlockRenderTypes.getChunkRenderType(state);
						} catch (Throwable t) {
							skippedTranslucent++;
							continue;
						}
						// TRANSLUCENT / TRIPWIRE は blend 設定が違うので別 pass が必要。
						// 戦略 Y の現状ではこの 2 layer はサポート外（v0.9.6+ で予定）。
						BufferBuilder targetBuilder;
						if (blockLayer == ChunkSectionLayer.SOLID) {
							targetBuilder = solidBuilder;
							solidBlocks++;
						} else if (blockLayer == ChunkSectionLayer.CUTOUT) {
							targetBuilder = cutoutBuilder;
							cutoutBlocks++;
						} else {
							skippedTranslucent++;
							continue;
						}

						BlockStateModel model;
						try {
							model = blockRenderManager.getBlockModel(state);
						} catch (Throwable t) {
							continue;
						}
						random.setSeed(state.getSeed(mutable));
						parts.clear();
						try {
							model.collectParts(random, parts);
						} catch (Throwable t) {
							continue;
						}
						if (parts.isEmpty()) {
							continue;
						}

						matrices.pushPose();
						matrices.translate(x, y, z);
						try {
							blockRenderManager.renderBatched(
									state, mutable.immutable(), world,
									matrices, targetBuilder, true, parts);
							if (targetBuilder == solidBuilder) {
								solidBlocksRendered++;
							} else {
								cutoutBlocksRendered++;
							}
						} catch (Throwable t) {
							// 個別ブロックの描画失敗は無視。原因例: mod block の
							// renderer 側で portal target 環境を想定していない等。
						} finally {
							matrices.popPose();
						}
					}
				}
			}
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.warn("Chunk batch loop aborted", t);
		}

		// bake が空で early return する場合でも HUD で統計を見られるよう、
		// 統計は最後に必ず static field に commit する。
		lastSolidCount = solidBlocks;
		lastCutoutCount = cutoutBlocks;
		lastSkippedTranslucent = skippedTranslucent;
		lastScannedBlocks = scannedBlocks;
		lastCulledFrustum = culledFrustum;
		lastCulledSphere = culledSphere;

		MeshData solidBuilt = endBuilderOrNull(solidBuilder);
		MeshData cutoutBuilt = endBuilderOrNull(cutoutBuilder);

		if ((solidBuilt == null || solidBlocksRendered == 0)
				&& (cutoutBuilt == null || cutoutBlocksRendered == 0)) {
			if (solidBuilt != null) solidBuilt.close();
			if (cutoutBuilt != null) cutoutBuilt.close();
			solidAllocator.close();
			cutoutAllocator.close();
			return null;
		}

		// 片側だけ空の場合も Result に持たせる（呼び出し側で null チェック）
		if (solidBlocksRendered == 0 && solidBuilt != null) {
			solidBuilt.close();
			solidBuilt = null;
		}
		if (cutoutBlocksRendered == 0 && cutoutBuilt != null) {
			cutoutBuilt.close();
			cutoutBuilt = null;
		}

		return new Result(
				solidBuilt, solidAllocator, solidBlocksRendered,
				cutoutBuilt, cutoutAllocator, cutoutBlocksRendered);
	}

	@Nullable
	private static MeshData endBuilderOrNull(BufferBuilder builder) {
		try {
			return builder.build();
		} catch (Throwable t) {
			RenderingPortalMod.LOGGER.error("BufferBuilder.endNullable failed", t);
			return null;
		}
	}

	/**
	 * batch 結果。{@link #close()} で allocator + built buffer を解放する。
	 *
	 * <p>{@link MeshData} は {@link ByteBufferBuilder} に紐付いているので、
	 * 描画完了前に allocator を close すると vertex データが無効化される。
	 * 描画 → close の順序を守ること。
	 *
	 * <p>SOLID / CUTOUT のどちらか一方だけ空（null）になることもある。
	 * 呼び出し側は {@link #solidBuilt()} / {@link #cutoutBuilt()} の null
	 * チェックを行うこと。
	 */
	public static final class Result implements AutoCloseable {
		private final @Nullable MeshData solidBuilt;
		private final ByteBufferBuilder solidAllocator;
		private final int solidBlocksRendered;

		private final @Nullable MeshData cutoutBuilt;
		private final ByteBufferBuilder cutoutAllocator;
		private final int cutoutBlocksRendered;

		Result(@Nullable MeshData solidBuilt, ByteBufferBuilder solidAllocator, int solidBlocksRendered,
				@Nullable MeshData cutoutBuilt, ByteBufferBuilder cutoutAllocator, int cutoutBlocksRendered) {
			this.solidBuilt = solidBuilt;
			this.solidAllocator = solidAllocator;
			this.solidBlocksRendered = solidBlocksRendered;
			this.cutoutBuilt = cutoutBuilt;
			this.cutoutAllocator = cutoutAllocator;
			this.cutoutBlocksRendered = cutoutBlocksRendered;
		}

		public @Nullable MeshData solidBuilt() {
			return solidBuilt;
		}

		public @Nullable MeshData cutoutBuilt() {
			return cutoutBuilt;
		}

		public int solidBlocksRendered() {
			return solidBlocksRendered;
		}

		public int cutoutBlocksRendered() {
			return cutoutBlocksRendered;
		}

		/** SOLID + CUTOUT を合わせた描画ブロック数。 */
		public int totalBlocksRendered() {
			return solidBlocksRendered + cutoutBlocksRendered;
		}

		@Override
		public void close() {
			if (solidBuilt != null) {
				try { solidBuilt.close(); } catch (Throwable ignored) {}
			}
			try { solidAllocator.close(); } catch (Throwable ignored) {}
			if (cutoutBuilt != null) {
				try { cutoutBuilt.close(); } catch (Throwable ignored) {}
			}
			try { cutoutAllocator.close(); } catch (Throwable ignored) {}
		}
	}
}
