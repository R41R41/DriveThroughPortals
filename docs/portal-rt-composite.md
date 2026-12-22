# Plan B: Portal World RT Composite Paradigm

> v0.10.0-pre18 で採用決定。 K-δ paradigm (= main fb 直接書き込み) を放棄し、
> portal world を separate framebuffer (= "RT") に rendering して main fb に
> composite する **paradigm shift** を行う。
>
> 目的: pre6〜pre15 の grandchild leak と pre16 の block 越し child portal 消失
> を **同時に解消**、 さらに recursive portal rendering を depth-value 制約から
> 解放する。
>
> 関連 docs:
> - [`portal-recursive-rendering.md`](portal-recursive-rendering.md): K-δ
>   paradigm history と Plan Z* 試行・失敗の経緯
> - [`portal-window-projection.md`](portal-window-projection.md): window モデル
>   投影と oblique near plane (= K-δ から継承する数学要素)

---

## 1. 背景: K-δ paradigm の structural limitation

### 1.1 K-δ paradigm のおさらい

v0.9.11-pre1〜pre41 で構築した paradigm:

- portal world rendering を **main fb に直接書き込む**
- polygon mask shader が main fb depth に `V_d` (= depth marker) を書く
- portal world の terrain / sky / entity が **同じ main fb attachment** に
  描画され、 そのまま shader pack の deferred composite 経路 (= Iris)
  に乗る → **shader pack のlighting / fog / atmospheric が portal 内に
  自然に効く**

K-δ の最大の利点: shader pack 互換が **追加コストなく** 得られる。 pre41 で
ライさんから「Complementary level mostly fine」 と承認された。

### 1.2 K-δ で破綻した recursion

pre6〜pre15 の recursive portal rendering 試行で grandchild leak (= 「奥の
ポータルが手前 block を隠す」) が解消できなかった。 root cause は
[`portal-recursive-rendering.md`](portal-recursive-rendering.md) で詳述
した「**portal world rendering が polygon mask area で gating されない**」
構造的欠陥:

```
polygon mask area → V_d で write
block area     → portal world block.z で上書き
AABB 外        → 触らない (= main world depth)

grandchild rendering の LESS test world.z<existing は:
  - polygon mask area (existing=V_2): world.z<V_2 で write ✓
  - block area (existing=block.z=0.5): world.z=0.3<0.5 で write ✗ leak
```

### 1.3 Plan Z* が破綻した理由

pre16 で「block area の depth を 0 reset」 する fix を試みたが、 child
segment で「親 block area の中の child polygon area」 で polygon mask LESS
test V_1<0=false が fall して **child portal 自体が消失** する別の symptom が
発生した。

つまり K-δ paradigm + LESS test では:

| 戦略 | grandchild leak | block 越し child portal |
|---|---|---|
| block area depth 維持 | **leak** | 可視 |
| block area depth 0 reset | leak fix | **不可視** |

両立は depth-only paradigm では impossible。 stencil buffer は 1.21.11 で
blaze3d から削除されているため使用不可。

---

## 2. Plan B の core idea

### 2.1 paradigm shift

K-δ (= main fb 直接書き込み) を放棄し、 **各 portal を独立した RT に
rendering**、 main fb には **polygon area のみ** を composite する。

```
main fb (= main world rendering 完了状態)
   ↓
portal-loop:
   ├─ portal A: SimplePortalWorldRenderer.render(world, virtualCamA, RT_A)
   │     → RT_A に portal A の linked world が rendered (color + depth)
   ├─ portal B: SimplePortalWorldRenderer.render(world, virtualCamB, RT_B)
   ├─ ...
   └─ recursion: 親 RT 内に visible な child portal を見つけたら、
                 child を別 RT に rendering して 親 RT に composite。
                 grandchild も同様、 階層構造で表現。
   ↓
composite to main fb:
   各 root portal の RT を main fb の polygon area に blit
   (= polygon mask shader の color attachment 出力で gating、
   depth は main fb の polygon mask depth=V_0=1.0 を維持)
```

### 2.2 leak / visibility 同時解消の仕組み

各 portal RT は **独立した depth attachment** を持つので:

- portal A の RT 内では「portal A の linked world の depth state」 だけが
  存在。 main fb の block.z は影響しない → **grandchild leak が構造的に発生不可**
- block 越し child portal: portal A の linked world で child portal が
  block の手前に立つ場合、 RT_A の color に portal A's polygon area が
  child の polygon mask color (= 既存の sky color paradigm) で塗られ、
  さらに child の RT を RT_A の child polygon area に composite する。
  block area と重なっても child polygon area の中は child の絵で覆われる
  → **block 越し child portal も可視**

両方が成立する。

### 2.3 shader pack 互換 (= 最大の challenge)

K-δ の利点 (= shader pack の deferred composite が portal 内に自然に
効く) を **どう RT composite paradigm で再現するか** が Plan B の最大の
技術 challenge。

#### 戦略 1 (basic): main fb composite 時に深度を 0 (= near plane) で書く

main fb composite 時、 polygon area に portal RT の color を書きつつ、
depth は 0 (= 一番手前) で write する。 shader pack の deferred composite
は depth=0 を「unlit / sky / portal effect」 として扱うか別 effect が
動くかは shader pack 依存。 Iris/Complementary では `gbuffers_basic` 等の
hook が走る可能性。

→ pre22 までの「polygon mask depth=1.0 を sky 扱い」 paradigm の RT 版。

#### 戦略 2 (advanced): RT depth を main fb depth に書き戻し + RT color を main fb color に blit

portal A の RT_A の depth state を main fb depth attachment に **AABB 内のみ**
copy back し、 同時に RT_A の color を main fb color に blit する。 shader
pack の deferred composite は main fb depth + color を見て、 portal area
の depth = portal world block.z (= valid depth)、 color = portal world block
の albedo として処理する。

→ K-δ の「main fb 直接書き込み」 effect を per-pixel copy で再現。

#### 戦略 3 (Iris hook): Iris の portal hook (もしあれば) を使う

Iris に「portal area only render」 のような hook が存在するか調査。
存在すれば最少コストで shader pack 互換が得られる。

#### 戦略の優先順序

phase 3 で順に試して、 ライさん「Complementary level mostly fine」 を
再達成できる戦略を確定する。

---

## 3. Phase 計画

各 phase で **commit** + **ライさん test 依頼** を行い、 段階的に paradigm
shift を進める。 phase 1〜2 は K-δ と並行で動作可能 (= flag で切替) で、
phase 4 で K-δ を完全 disable する。

### Phase 0: design doc 整備 (= 本 doc) ← **現在**

- pre18 で default を pre15 互換に戻す (= 既に完了)
- 本 doc 作成 (= Plan B design + phase 計画)
- pre16〜pre18 work を commit (= history 保存)
- ライさんに phase 計画提示 + phase 1 着手承諾

### Phase 1: portal world を separate RT に rendering する mechanism 追加

**目標**: K-δ と並行で動作する RT rendering path を実装。 既存の
`SimplePortalWorldRenderer.render` は K-δ paradigm で `mainOutputColorView /
mainOutputDepthView` に直接書く。 これを `target.colorView() / target.depthView()`
(= `PortalRenderTarget` の RT) に書く path を追加する。

**実装 detail**:

- `SimplePortalWorldRenderer.render` の `target` parameter を **実際に活用**
  する path を追加 (= `if (RT_COMPOSITE_ENABLED) { use target views; } else {
  use mainOutput views (K-δ); }`)
- `PortalRenderTarget` は既に存在 (= color: RGBA8, depth: DEPTH32)、
  extend 不要
- 全 sub-renderer (= sky, celestial, entities, terrain) を target views で
  動作させる:
  - `PortalSkyRenderer.render(target)`
  - `PortalCelestialRenderer.render(target)`
  - `PortalEntityRenderer.render(target)`
  - `SimplePortalChunkBatcher.draw(target)`
- 各 RenderPass の `outColor / outDepth` を target views に切替
- portal world rendering 完了時、 `READY_TEXTURES.put(portal.portalId(),
  target.colorTexture())` で texture を保存 (= 既存 PortalTextureManager は
  これを利用)

**flag**: `PortalRenderer.RT_COMPOSITE_ENABLED = false` (default、 K-δ 維持)、
chat command `/portalmod rtcomposite on` で切替。

**test**: phase 1 完了時点では composite step が無いので、 RT に書いた絵は
画面に出ない。 `PortalTextureManager.getTexture(portal.portalId())` で
texture が valid か (= 中に portal world の絵が入っているか) を debug で
確認。

### Phase 2: composite step 追加 (= main fb への blit)

**目標**: phase 1 で作った RT を main fb の polygon area に composite。
shader pack 互換は phase 3 で取り組むので、 まずは shader pack OFF で
動作確認。

**実装 detail**:

- 新 pipeline `PortalCompositePipeline`:
  - vertex format: `POSITION_TEX_COLOR` (= portal の 4 corner を screen に
    投影、 各 vertex の uv で RT を sample)
  - shader: vsh = polygon corner を MVP 投影、 uv pass-through。
    fsh = `texture(PortalRT, uv)` を fragment color に出力
  - depth test: LEQUAL (= main fb depth と test、 polygon area で main fb
    block より手前なら write)、 もしくは ALWAYS (= 全 fragment 通過、 polygon
    mask depth で gating)
  - depth write: on (= polygon area の depth を 0 or V_0 で write、 shader
    pack の戦略 1 / 2 で決まる)
  - color write: on
  - blend: off (= opaque)
- 各 portal の polygon を `RenderPass` で draw し、 RT を sampler bind して
  composite

**recursion 対応**: 子 portal は親 RT に composite (= 親 RT が target、
子 RT が source)。 これは render order を「奥から手前」 に並べることで
naive に動く (= 既存 painter's algorithm)。

**test**: shader pack OFF で portal が main fb に visible になることを確認。
shader pack ON では portal area が破壊される可能性 (= phase 3 で対応)。

### Phase 3: Iris/shader pack 互換ストラテジー

**目標**: Iris/Complementary ON で portal area が「**Complementary level
mostly fine**」 (= pre41 milestone と同等) で塗られる状態を実現。

**戦略の段階的 試行**:

#### 3.1: 戦略 1 (depth=0 で composite)

composite shader で `gl_FragDepth=0.0` を write。 shader pack の deferred
composite が depth=0 を sky / portal として扱うか確認。 ライさん実機 test。

#### 3.2: 戦略 2 (RT depth を main fb depth に write back)

3.1 で不十分な場合、 composite 時に RT の depth attachment を main fb depth
attachment に copy back (= AABB 内のみ)。 shader pack は portal area の
depth state を valid block depth として処理する。 K-δ の effect を per-pixel
で再現。

実装 detail:

- composite shader で fragment color と depth を **両方** 書く (= RT
  color + RT depth を同時に sample、 fragment color に RT.color、
  gl_FragDepth に RT.depth を出力)
- これで Iris の `gbuffers_terrain` 系の hook が portal area を **block
  surface** として扱い、 lighting / fog / shadow を適用する

#### 3.3: 戦略 3 (Iris API hook)

Iris に portal mod 用の hook (= 例: `IrisCompatHelper.markPortalArea(rect)`)
が存在するか調査。 存在すれば use。

**test**: Complementary ON で sky / cloud / fog / lighting が pre41 milestone
と同等の品質か、 ライさん視覚確認。

### Phase 4: K-δ paradigm を完全 disable + RT composite を default 化

**目標**: K-δ 関連 code を整理し、 RT composite を default paradigm に
する。

**実装 detail**:

- `RT_COMPOSITE_ENABLED = true` を default に
- K-δ 関連 method を `@Deprecated` mark + comment「pre41 〜 pre18 で使用、
  pre19+ で legacy」
- `clearMainFbDepth` / `writePortalPolygonMask` / `clearMainFbInvertedRing` /
  `clearPolygonMaskExteriorDepth` 等を不要化、 削除 or comment out
- `PortalRenderer` を slim 化 (= recursion + composite logic だけに絞る)
- chat command の整理 (= `ringclear / ringdebug / depthmask /
  depthmaskdebug` 系を deprecated に、 `rtcomposite` を default に)

**test**: 全 use case を retest:

- root portal (= pre41 milestone)
- recursive portal (= pre6〜pre15 で grandchild leak が出ていた scene)
- block 越し child portal (= pre16 で消えた scene)
- shader pack ON / OFF
- maxlayer 0〜4

### Phase 5: leak fix + visual quality 検証

**目標**: Plan B 完成。

**checklist**:

- [ ] grandchild leak 完全 解消 (= pre6〜pre15 で見えていた「奥のポータル
      が手前 block を隠す」 が出ない)
- [ ] block 越し child portal 完全 可視 (= pre16 で消えた child portal が
      block area の中でも visible)
- [ ] Complementary ON で portal 内 lighting / fog / sky が pre41 milestone
      と同等
- [ ] frame rate 大幅 regression なし (= RT 1 つあたり 1 GPU pass の
      追加、 portal 数で線形)
- [ ] entity / particle / cloud が portal area と main fb area で正しく描画
      (= 重複 描画 / 漏れ なし)

---

## 4. 既存 infrastructure の再利用

Plan B は **既存 infrastructure を最大限再利用** する形で実装する:

| 既存 component | Plan B での役割 |
|---|---|
| `PortalRenderTarget` (color: RGBA8, depth: DEPTH32) | Phase 1 で portal world rendering 先 |
| `PortalCamera` (= virtual camera transform) | 変更なし |
| `PortalObliqueProjection` (= near plane clipping) | 変更なし、 RT rendering でも適用 |
| `SimplePortalWorldRenderer.render` | Phase 1 で target 引数を活用 |
| `SimplePortalChunkBatcher` (= chunk rendering) | target views で動作する path 追加 |
| `PortalSkyRenderer / PortalCelestialRenderer / PortalEntityRenderer` | target views で動作する path 追加 |
| `PortalTextureManager` | 変更なし、 RT の color を既存 sampling path で main fb に出力 |
| `PortalScissor / SCISSOR_STACK` | 変更なし、 各 RT の rendering 内で使う |
| recursion logic (= `renderPortalRecursive`) | flow は同じ、 RT の管理だけ追加 |

捨てる component:

- `clearMainFbDepth / writePortalPolygonMask / clearMainFbInvertedRing /
  clearPolygonMaskExteriorDepth` (= K-δ depth gating の core)
- `PortalPolygonMaskPipeline / PortalPolygonMaskRecursePipeline /
  PortalAabbDepthClearPipeline / PortalInvertedRingClearPipeline /
  PortalDepthMaskClearPipeline` (= K-δ depth gating pipelines)
- `MAIN_FB_BACKUP / restorePortalAabbDepth / restoreMainFramebufferOutsideRegion`
  (= K-δ で必要だった backup mechanism、 RT composite では不要)

---

## 5. risk と対策

### 5.1 risk: shader pack 互換の再構築 (最大 risk)

K-δ の shader pack 互換は「main fb 直接書き込み + Iris の deferred composite
が自然に効く」 だった。 RT composite では composite 時に main fb に書く絵
だけが Iris の処理を受ける。 portal 内 lighting が main world camera 視点
で計算される (= K-δ と同じ問題)。

**対策**: 戦略 1 → 2 → 3 の段階的試行。 各 phase 3 段階で ライさん視覚確認。

### 5.2 risk: GPU memory + frame rate

RT 1 つあたり color 720p + depth 720p = ~3.7 MB。 portal 数 × 再帰深さで
線形増加。 maxlayer=4 で portal 1 個でも 5 RT、 portal 4 個で 20 RT、
~74 MB GPU memory。 modern GPU では問題ない範囲。

**対策**: RT を `Map<UUID, PortalRenderTarget>` で管理し、 frame ごとに
再利用。 一定時間使われない RT は close。

### 5.3 risk: depth precision (DEPTH32 floating point)

RT depth は DEPTH32 floating point。 oblique near plane clipping の
projection matrix が depth value range を変えるため、 LESS test の精度に
影響しないか確認が必要 (= K-δ では同じ問題を pre10 で解決済み)。

**対策**: pre10 までで確立した oblique projection の depth range を
RT rendering でも維持。 既存 implementation を再利用。

### 5.4 risk: entity / particle / cloud の area boundary

main fb の entity / particle / cloud は main world camera 視点。 portal
area の中で「main fb entity」 が portal を貫通して visible になる懸念。

**対策**: composite shader で polygon area の中は portal RT を **完全に
opaque で上書き** する。 main fb entity が portal 内に visible にならない
(= pre41 milestone の挙動と同じ)。

### 5.5 risk: pre41 milestone visual quality regression

pre41 milestone (= K-δ で「Complementary mostly fine」) を re-baseline
する作業。 portal 内 lighting が「pre41 と同等」 にならない可能性。

**対策**: Phase 4 完了前に、 pre41 と同じ scene でライさん視覚比較を
依頼。 regression があれば Phase 3 戦略を追加調整。

---

## 6. 進め方

各 Phase で:

1. branch `feature/plan-z-rt-composite` 上で実装 (= 現 branch)
2. internal commit で各 step ごとに progress 保存
3. Phase 完了時に test build (= pre19+) を ライさんに渡し実機 test
4. 結果に応じて次 phase へ進むか refine

時間規模 (= 私見):

| Phase | 規模 | 予測時間 |
|---|---|---|
| Phase 0 | docs + commit | ~1 hour |
| Phase 1 | sub-renderer 改修 | ~1 day |
| Phase 2 | composite pipeline | ~half day |
| Phase 3 | shader pack 互換 (= iterative test) | ~2〜3 days |
| Phase 4 | K-δ disable + cleanup | ~half day |
| Phase 5 | 検証 + bug fix | ~1〜2 days |

合計 5〜7 days (= ライさんとの iteration 含む)。

---

## 7. Iris source 調査 findings (= pre20 build 後追加)

Phase 2 (= pre20) build 後、 Iris 26.1 (= 1.21.11 対応 main branch) の source を `IrisShaders/Iris` から clone + 深部調査した結果、 **戦略 2 の color 部分に重大な limitation** が判明した。

### 7.1 Iris の framebuffer wrap 構造

- Iris は Mojang `Framebuffer` をサブクラス化せず、 `RenderTargets` クラスが **shader pack 定義に従った複数の `colortexN` 用 `RenderTarget` 群** + `GlFramebuffer` で MRT (Multiple Render Target) を構築
- depth attachment は **Mojang `getMainRenderTarget().getDepthTexture()` を `currentDepthTexture` として共有** (= main fb depth と Iris depthtex0 は 同一 GL texture)
- color attachment は **shader pack の `colortex0/colortex1/...` で別の internal texture** (= main fb color と独立)

### 7.2 `outputColorTextureOverride` を Iris は manage していない

- Iris source 内に `outputColorTextureOverride` / `outputDepthTextureOverride` への参照が **存在しない**
- mod が `outputColorTextureOverride` を override しても、 Iris は別 path (= `_glBindFramebuffer` で直接 colortex に bind) で書く
- → mod の出力先 と Iris の deferred chain の入力先が **ずれる**

### 7.3 戦略 2 への重大な implication

| 部分 | 評価 | 理由 |
|---|---|---|
| **depth 部分** (= `gl_FragDepth` で main fb depth 上書き) | **機能する可能性高い** | `depthtex0` = main fb depth と同一 GL texture、 mod の write が Iris の `texelFetch(depthtex0)` で読める |
| **color 部分** (= main fb color に portal RT color 上書き) | **機能しない可能性高い** | Iris の deferred chain は `texelFetch(colortex0)` を読み、 これは Iris internal RT (= main fb color とは別)。 mod が main fb color に書いても deferred には届かない。 frame 末尾の `copyTexSubImage2D(colortex0 → main fb color)` で Iris が **mod の出力を上書き** する |

### 7.4 想定される pre20 実機挙動

- **shader pack OFF**: 戦略 2 は完全機能する (= Iris 経路無し、 main fb 直接書き込み)
- **shader pack ON (= Complementary)**:
  - portal area の depth は portal world block.z で上書きされる (= deferred lighting が portal area を block surface 扱い → SSAO / fog 等が portal area で動く)
  - でも color は Iris の `copyTexSubImage2D` で上書きされる → portal area で「**portal world の絵が visible にならない**」 もしくは「post-process effect が applied されない flat な色になる」 可能性高い

実機 test (= ライさん) で symptom を confirm し、 phase 3 で design refine する必要。

### 7.5 portal mod 専用 hook の有無

- Iris source 内に `IrisCompatHelper` のような portal mod 用 helper class は **存在しない**
- ImmersivePortals は Iris 公式に「underwater portal が visible でない」 等の **fundamental limitation** が明記されている (= portal mod と shader pack の構造的非互換)
- `setIsMainBound` 系 hook は MC 1.21.5 で `// TODO 1.21.5` でコメントアウト → portal mod が「main fb 出力中か」 を Iris に伝える既存 mechanism は **無効化されている可能性**

### 7.6 戦略 2 の評価更新

> **GO / NO-GO: 条件付き GO (= pre41 milestone level mostly fine は保証しにくい)**

- 戦略 2 単独では shader pack ON で「portal area 真っ黒 / Iris 上書き」 等の symptom が出る可能性
- **ライさんの実機 test 結果次第で**:
  - 期待通り visible なら → 戦略 2 GO、 pitfalls をリスト化して phase 3 完了
  - 真っ黒 / 上書き されるなら → **戦略 A (= Iris internal `RenderTargets` の colortex に直接 blit、 実装コスト高 + Iris 更新で壊れる risk)** or **hybrid mode (= shader pack ON で K-δ paradigm + leak 受容)** に refine

---

## 8. ImmersivePortals 調査 (= pre20 build 後追加)

ImmersivePortals (= 別 portal mod、 Iris 互換の老舗) の `1.21` branch source を調査した結果、 **stencil buffer を使って portal masking している** 事実が判明した (= `IPPortingLibCompat.setIsStencilEnabled` 経由)。 これは「我々が pre18 で stencil 不可と判断した前提」 への挑戦になる。

### 8.1 ImmersivePortals 1.21 branch の対応 MC version

- `gradle.properties`: `minecraft_version=1.21.1` (= **1.21.11 ではない**)
- `iris_path=...mc1.21.1...` (= Iris 1.8.0 / 1.21.1 fabric 用)
- README で「メンテ休止、 fork 可」 と明記。 **1.21.11 への port は未着手**

### 8.2 setIsStencilEnabled 機構

- **Porting Lib mod 経由**: `RenderTarget.class.getDeclaredField("port_lib$stencilEnabled")` を reflection で操作 → `RenderTarget.resize()` で stencil 付き depth attachment (= `GL_DEPTH32F_STENCIL8`) を再生成
- **fallback**: `IEFrameBuffer.ip_setIsStencilBufferEnabledAndReload()` (= ImmersivePortals 内 mixin で vanilla `RenderTarget` を拡張)

両方とも **1.21.1 の旧 `RenderTarget` class API に依存**。

### 8.3 1.21.11 で同じ手法が使えない理由

Mojang 1.21.11 で blaze3d は全面 refactor:

- `RenderTarget` class **廃止** → `Framebuffer` (= `net.minecraft.client.gl`) に置換
- `GpuTexture` + `TextureFormat` enum + `RenderPipeline` + `CommandEncoder` の新 API
- **`TextureFormat` enum constants**: `RGBA8`, `RED8`, `RED8I`, **`DEPTH32`** のみ — `DEPTH24_STENCIL8` も `DEPTH32F_STENCIL8` も **public API として存在しない**

→ 我々の `PortalRenderTarget.java` line 13-15 の comment が **正しい前提だった**:

```
1.21.11 では Mojang が com.mojang.blaze3d 抽象から stencil バッファ
を完全に削除しているため、stencil 不要な「色 + 深度」のみで構築する。
```

### 8.4 結論: Plan W' (= K-δ + stencil) は 1.21.11 では不可能

理論上 LWJGL fixed-function 直叩きで `glRenderbufferStorage(GL_DEPTH24_STENCIL8)` を呼べば可能だが:

- vanilla `Framebuffer` の lifecycle 全部を mixin で hijack する必要
- shader pack (= Iris) が main fb depth attachment を共有する関係上、 vanilla state を破壊する risk が大
- 1.21.11 で先例なし

→ **stencil pivot は dismiss、 Plan B 戦略 2 を継続**

### 8.5 ImmersivePortals 三系統 renderer の借りられる technique

ImmersivePortals は 3 種の Iris 互換 renderer を持つ:

| renderer | paradigm | 我々への lesson |
|---|---|---|
| `IrisPortalRenderer` (= recursive) | `SecondaryFrameBuffer[]` レイヤースタック + main fb 直書き + 最終 blit | 「main 直書き + 最終 blit」 の hybrid |
| `IrisCompatibilityPortalRenderer` (= simple) | `glCopyImageSubData` で depth/color を `deferredBuffer` に snapshot + portal 描画後 `drawScreenFrameBuffer` で main fb に戻す | **戦略 2 に最も近い** (= Plan B 戦略 2 の妥当性確認) |
| `ExperimentalIrisPortalRenderer` | Iris の `LevelRenderer.renderLevel` の "translucent" 文字列定数で injection、 `finalizeLevelRendering` を cancel | **Plan IP-style (= 規模大、 risk 大、 Phase 3.4 候補)** |

→ 戦略 2 は ImmersivePortals の `IrisCompatibilityPortalRenderer` と本質的に同じ方向性。 **Phase 3 で「portal mesh 二重描画経路の disable」 が成功するかが鍵**。

---

## 9. Phase 3.2: PortalBlockEntityRenderer no-op (= pre21)

### 9.1 pre20 実機 test 結果 (= ライさん)

- **HUD 表示**: `rtComp: ON [ok]  (Plan B Phase 2)` (= compositePortalRT は正常実行)
- **shader pack ON**: leak が phase 1 / pre18 と **完全同じ** (= 奥のポータルが手前 block / entity を覆う、 子・孫 portal が見える)
- **shader pack OFF**: portal が **真っ黒** (= portal area 全体が単色黒)

composite が `[ok]` なのに見た目が phase 1 とほぼ同じ → **composite と並行して別経路が portal を描画している**。

### 9.2 診断: PortalBlockEntityRenderer の二重描画

frame 内の rendering タイミング:

```
1. vanilla WorldRenderer.renderLevel (= 1 frame の main pass)
   ├─ solid / cutout / entity / translucent
   │   └─ PortalBlockEntityRenderer.render()  ← portal mesh を main fb に描画
   │       (= v0.9.4 paradigm の名残、 PortalTextureManager 経由で前 frame の
   │          portal RT texture を quad に貼る)
   └─ END_MAIN  (= WorldRenderEvents.END_MAIN hook 発火)
2. PortalRenderer.renderPortalSnapshots()
   ├─ portal world rendering (= portal RT 更新)
   └─ compositePortalRT()  ← portal RT を main fb の polygon area に composite
```

つまり **portal の見た目は `PortalBlockEntityRenderer` 経路が作っており**、 phase 2 の composite は **追加で** main fb depth/color を上書きするだけ。 phase 1 で「rtcomp on でも何も変わらない」 と判明した観察結果は、 **phase 2 でも同じ二重描画が継続している** ことの傍証。

| symptom | 原因 |
|---|---|
| shader ON で leak が phase 1 と同じ | portal の見た目は BlockEntityRenderer 経路が作っていて、 grandchild texture が手前 block より前に書かれる構造的問題は BlockEntityRenderer 由来 |
| shader OFF で portal 真っ黒 | composite の depth 上書きが BlockEntityRenderer の portal mesh を depth fail で discard させる + composite で portal RT color を main fb に書くが何らかの理由で空 (= portal RT に sky/block が書かれていない or 上書きされている) |

### 9.3 fix: BlockEntityRenderer skip (= pre21)

`PortalRenderer.shouldRenderPortalBlockMesh()` static helper を追加:

```java
public static volatile boolean BLOCK_ENTITY_RENDERER_FORCE_ON = false;

public static boolean shouldRenderPortalBlockMesh() {
    if (BLOCK_ENTITY_RENDERER_FORCE_ON) return true;  // A/B test 用 force on
    return !RT_COMPOSITE_ENABLED;
}
```

`PortalBlockEntityRenderer.render()` 冒頭で:

```java
if (!PortalRenderer.shouldRenderPortalBlockMesh()) {
    return;
}
```

これで:

- **`RT_COMPOSITE_ENABLED=false` (K-δ paradigm)**: BlockEntityRenderer 動作 (= 既存挙動維持)
- **`RT_COMPOSITE_ENABLED=true` (RT composite paradigm)**: BlockEntityRenderer skip → composite が portal の **唯一経路** → portal RT の色 / depth が main fb の polygon area に直接書かれる
- **`BLOCK_ENTITY_RENDERER_FORCE_ON=true` 時**: phase 1 動作再現 (= A/B test、 「pre21 で見た目が変わったか」 を比較できる)

### 9.4 期待される効果

phase 2 が portal の唯一経路になることで:

- 子・孫 portal は各 portal RT 内で独立 rendering されるため、 grandchild texture が手前 block より前に書かれる構造的問題が **発生しない** (= leak 構造的解消)
- shader OFF 時は composite shader が portal RT の sky/block/entity を sample して main fb に書く → **portal world が visible** になるはず
- shader ON 時は composite が main fb depth を portal world block.z で上書き → Iris の deferred chain が portal area を block surface として処理 (= 戦略 2 の core idea が機能する)

### 9.5 chat command

- **`/portalmod blockmesh on`**: `BLOCK_ENTITY_RENDERER_FORCE_ON=true` (= phase 1 動作 force、 leak 同じ症状を再現可能)
- **`/portalmod blockmesh off`**: `BLOCK_ENTITY_RENDERER_FORCE_ON=false` (= 通常動作、 RT composite ON 時は BlockEntityRenderer skip)
- **`/portalmod blockmesh toggle`**: 現状 flag を toggle

HUD 表示:

```
blockMesh:ON  (force=off, Plan B Phase 3.2)
```

### 9.6 残る不確実性

shader OFF で portal が黒い問題は、 BlockEntityRenderer skip だけでは説明できない可能性がある:

- composite が portal RT を sample しているが、 portal RT の color attachment が clear されていない / 何かに上書きされている可能性
- `PortalSkyRenderer` / `PortalCelestialRenderer` / `PortalEntityRenderer` が portal RT に正しく書いているか確認が必要

→ pre21 の実機 test で「portal がどう見えるか」 を観察してから、 必要なら次の Phase 3.x (= sub-renderer の出力先確認 + portal RT clear logic) に進む。

---

## 10. 中断時の rollback

Plan B が技術的に困難 (= shader pack 互換の再構築が pre41 milestone を
下回る、 frame rate が許容範囲外、 etc.) と判明した場合、 pre18 (= pre15
互換) に rollback 可能:

```bash
git checkout feature/recursive-portal-rendering
git checkout main
```

または acceptable trade-off として「pre18 leak ありの再帰描画」 を maintain
することも可能。
