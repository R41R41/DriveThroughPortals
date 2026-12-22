package com.renderingportal.block;

import com.renderingportal.api.PortalLink;
import com.renderingportal.portal.PortalData;
import com.renderingportal.portal.PortalMath;
import com.renderingportal.portal.PortalRegistry;
import com.renderingportal.registry.ModBlockEntities;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jetbrains.annotations.Nullable;

/**
 * Data of one portal. The block entity sits on the "anchor" block; the plate covers
 * {@link #getWidth()} x {@link #getHeight()} blocks around it (see {@link PortalRegion}).
 *
 * <p>Saved data: {@code PortalId}, {@code Width}, {@code Height}, {@code UpDir} (floor / ceiling only),
 * and for a link {@code LinkedPortalId}, {@code LinkedPortalX/Y/Z}, {@code LinkedDim},
 * {@code LinkedFacing}, {@code LinkedUp}, {@code LinkedWidth}, {@code LinkedHeight}. The facing is kept in
 * the block state. Worlds saved before the rewrite (3x3 vertical portals, link without dimension) load
 * unchanged: missing values default to 3x3, a link in the same dimension.
 */
public final class PortalBlockEntity extends BlockEntity {
	/**
	 * クライアント側で BE が NBT を受信した直後に発火する listener。
	 *
	 * <p>BER の {@code updateRenderState} に sync を相乗りさせていたが、BER の
	 * {@code render()} が空っぽだと Mojang 側で {@code updateRenderState} 呼出
	 * を最適化スキップする場合があり、リンク後も {@code linked: 0} のまま固まる
	 * 事象が発生する。{@link #loadAdditional} 直後にこの listener を叩くことで、
	 * 描画パスに依存しない確実な sync 経路を持たせる。
	 *
	 * <p>サーバ側でも {@code readData} は呼ばれるので、main src 側に
	 * client クラスを直接 import せず Consumer として静的に注入する。
	 * クライアントは {@code RenderingPortalModClient} 起動時に
	 * {@link com.renderingportal.client.PortalClientManager#update(PortalBlockEntity)}
	 * を登録する。
	 */
	public static volatile Consumer<PortalBlockEntity> CLIENT_SYNC_LISTENER = null;

	/**
	 * Where a portal leads. Stores a copy of the exit's shape so the destination does not have to be loaded
	 * (it can be far away or in another dimension, and the client may not have it at all).
	 *
	 * @param dimension dimension of the exit portal
	 * @param upDir     in-plate up direction of the exit (only meaningful for floor / ceiling exits)
	 */
	public record LinkTarget(UUID id, ResourceKey<Level> dimension, BlockPos pos, Direction facing, Direction upDir, int width, int height) {
		public PortalMath.Frame frame() {
			return PortalMath.frame(pos, facing, upDir, width, height);
		}

		public PortalLink toLink() {
			PortalMath.Frame f = frame();
			return new PortalLink(id, dimension, f.center(), f.normal(), f.up(), width, height);
		}
	}

	private UUID portalId = UUID.randomUUID();
	private LinkTarget link;
	private int width = 3;
	private int height = 3;
	/** Horizontal "up" of a floor / ceiling plate. Ignored for wall portals. */
	private Direction upDir = Direction.NORTH;

	/**
	 * クライアント側でサーバから NBT を受信して {@link #loadAdditional} が走り、
	 * フィールドが「本物の値」になったかを示すフラグ。
	 *
	 * <p>BE が new されると {@link #portalId} は一時的に
	 * {@link UUID#randomUUID()} で初期化される。chunk load 直後の sweep などで
	 * この一時 UUID のまま {@link com.renderingportal.client.PortalClientManager}
	 * に登録されると、サーバから本物の UUID が届いた瞬間に「2 個目の portalId」
	 * として再登録され、一時 UUID 側の {@code TARGETS} / {@code READY_TEXTURES} /
	 * {@code IDENTIFIERS} エントリが永久に残るリークになる
	 * （HUD で `targets/captured/textures` が `linked` の倍に膨らむ事象）。
	 *
	 * <p>このフラグが {@code true} になるまでクライアント側の sync 系経路
	 * （{@code CLIENT_SYNC_LISTENER}, sweep, BER の updateRenderState）
	 * は登録をスキップする。
	 */
	private volatile boolean dataReceived = false;

	public PortalBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.PORTAL_BLOCK_ENTITY, pos, state);
	}

	public UUID getPortalId() {
		return portalId;
	}

	/**
	 * クライアント側でサーバから NBT を受信済みかどうか。
	 * {@code false} の間は {@link #portalId} 等が一時値のままなので、
	 * client 側の同期処理は本 BE をスキップすべき。
	 */
	public boolean isDataReceived() {
		return dataReceived;
	}

	public Optional<UUID> getLinkedPortalId() {
		return link == null ? Optional.empty() : Optional.of(link.id());
	}

	public Optional<BlockPos> getLinkedPortalPos() {
		return link == null ? Optional.empty() : Optional.of(link.pos());
	}

	public Optional<LinkTarget> getLink() {
		return Optional.ofNullable(link);
	}

	/** Dimension this block entity is in. */
	public ResourceKey<Level> getDimension() {
		return level == null ? Level.OVERWORLD : level.dimension();
	}

	public void setLink(LinkTarget target) {
		this.link = target;
		setChanged();
	}

	public void clearLinkedPortal() {
		this.link = null;
		setChanged();
	}

	/** Describes this portal as the exit of a link. */
	public LinkTarget asLinkTarget() {
		return new LinkTarget(portalId, getDimension(), worldPosition.immutable(), getFacing(), getUpDir(), width, height);
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	/** In-plate up direction: world up for wall portals, the stored horizontal direction otherwise. */
	public Direction getUpDir() {
		return PortalMath.upDirection(getFacing(), upDir);
	}

	/** Sets the in-plate up (floor / ceiling portals). */
	public void setUpDir(Direction upDir) {
		this.upDir = upDir;
		setChanged();
	}

	public void setSize(int width, int height) {
		this.width = Math.max(1, Math.min(PortalMath.MAX_SIZE, width));
		this.height = Math.max(1, Math.min(PortalMath.MAX_SIZE, height));
		setChanged();
	}

	@Override
	public void setLevel(Level level) {
		super.setLevel(level);
		PortalRegistry.add(level, this);
	}

	@Override
	public void setRemoved() {
		if (level != null) {
			PortalRegistry.remove(level, this);
			if (!level.isClientSide()) {
				com.renderingportal.portal.PortalRemovals.note(this);
			}
		}
		super.setRemoved();
	}

	@Override
	public void clearRemoved() {
		super.clearRemoved();
		if (level != null) {
			PortalRegistry.add(level, this);
		}
	}

	public Direction getFacing() {
		BlockState state = getBlockState();
		return state.hasProperty(PortalBlock.FACING) ? state.getValue(PortalBlock.FACING) : Direction.NORTH;
	}

	public Component describe() {
		String linked = link == null
				? "unlinked"
				: link.id() + " at " + link.dimension().identifier() + " " + link.pos().toShortString();
		return Component.literal("Portal " + portalId + " " + width + "x" + height + " " + getFacing().getName() + " -> " + linked);
	}

	public void sync(ServerLevel world) {
		world.getChunkSource().blockChanged(worldPosition);
	}

	public PortalData toPortalData() {
		PortalMath.Frame frame = PortalMath.frame(worldPosition, getFacing(), getUpDir(), width, height);
		Optional<PortalLink> exit = link == null ? Optional.empty() : Optional.of(link.toLink());
		return new PortalData(
				portalId,
				getLinkedPortalId(),
				worldPosition,
				frame.center(),
				frame.normal(),
				frame.up(),
				frame.right(),
				width,
				height,
				getFacing(),
				getDimension(),
				exit);
	}

	@Override
	protected void saveAdditional(ValueOutput view) {
		super.saveAdditional(view);
		view.putString("PortalId", portalId.toString());
		if (link != null) {
			view.putString("LinkedPortalId", link.id().toString());
			view.putInt("LinkedPortalX", link.pos().getX());
			view.putInt("LinkedPortalY", link.pos().getY());
			view.putInt("LinkedPortalZ", link.pos().getZ());
			view.putString("LinkedDim", link.dimension().identifier().toString());
			view.putString("LinkedFacing", link.facing().getName());
			view.putString("LinkedUp", link.upDir().getName());
			view.putInt("LinkedWidth", link.width());
			view.putInt("LinkedHeight", link.height());
		}
		view.putString("UpDir", upDir.getName());
		view.putInt("Width", width);
		view.putInt("Height", height);
	}

	@Override
	protected void loadAdditional(ValueInput view) {
		super.loadAdditional(view);
		portalId = view.getString("PortalId").map(UUID::fromString).orElse(portalId);
		// Old saves (3x3 vertical portals) have no UpDir, link dimension or link shape. The defaults keep
		// them working: link in the same dimension, 3x3 exit facing like this portal.
		upDir = view.getString("UpDir").map(Direction::byName).orElse(Direction.NORTH);
		width = Math.max(1, Math.min(PortalMath.MAX_SIZE, view.getIntOr("Width", 3)));
		height = Math.max(1, Math.min(PortalMath.MAX_SIZE, view.getIntOr("Height", 3)));
		UUID linkedId = view.getString("LinkedPortalId").map(UUID::fromString).orElse(null);
		if (linkedId != null
				&& view.getInt("LinkedPortalX").isPresent()
				&& view.getInt("LinkedPortalY").isPresent()
				&& view.getInt("LinkedPortalZ").isPresent()) {
			BlockPos linkedPos = new BlockPos(
					view.getIntOr("LinkedPortalX", 0),
					view.getIntOr("LinkedPortalY", 0),
					view.getIntOr("LinkedPortalZ", 0));
			ResourceKey<Level> linkedDim = view.getString("LinkedDim")
					.map(Identifier::tryParse)
					.map(id -> ResourceKey.create(Registries.DIMENSION, id))
					.orElseGet(this::getDimension);
			Direction linkedFacing = view.getString("LinkedFacing").map(Direction::byName).orElseGet(this::getFacing);
			Direction linkedUp = view.getString("LinkedUp").map(Direction::byName).orElse(Direction.NORTH);
			int linkedWidth = Math.max(1, Math.min(PortalMath.MAX_SIZE, view.getIntOr("LinkedWidth", 3)));
			int linkedHeight = Math.max(1, Math.min(PortalMath.MAX_SIZE, view.getIntOr("LinkedHeight", 3)));
			link = new LinkTarget(linkedId, linkedDim, linkedPos, linkedFacing, linkedUp, linkedWidth, linkedHeight);
		} else {
			link = null;
		}
		dataReceived = true;

		Consumer<PortalBlockEntity> listener = CLIENT_SYNC_LISTENER;
		if (listener != null && hasLevel() && getLevel() != null && getLevel().isClientSide()) {
			try {
				listener.accept(this);
			} catch (Throwable ignored) {
			}
		}
	}

	@Nullable
	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}

	/**
	 * デフォルト実装は <b>空の NBT</b> を返してしまうため、これを override しないと
	 * {@link ClientboundBlockEntityDataPacket#create(BlockEntity)} が空のパケットを送り、
	 * クライアントの {@link #loadAdditional} は何のデータも受け取れない。
	 *
	 * <p>{@link #saveWithoutMetadata(HolderLookup.Provider)} を返すことで {@link #saveAdditional}
	 * 経由で書かれた全 NBT を含めて client に同期する。
	 */
	@Override
	public CompoundTag getUpdateTag(HolderLookup.Provider registryLookup) {
		return saveWithoutMetadata(registryLookup);
	}
}
