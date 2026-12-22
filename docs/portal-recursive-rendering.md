# Portal 再帰描画 design (v0.10.0)

v0.9.11-pre41 までで「単一 portal の窓モデル + Eric Lengyel oblique near plane」
が実機で「完璧」 評価を得た (= ライさん pre41 確認)。 本書は v0.10.0 で追加する
**再帰描画 (= portal の中に別 portal、 または同 portal が見える状態の描画)**
の設計。

## 用語

- **realCamera**: プレイヤーの実 camera。 main world を直接見ている。
- **virtualCamera (= virtualCamera_X)**: portal X の仮想 camera。
  realCamera から portal X を「窓」 として見たとき、 X の linked side world で
  対応する camera 位置と向きを {@link PortalCamera#derive} で計算したもの。
- **depth (= recursion depth)**: 0 が realCamera、 1 が virtualCamera_X、
  2 が virtualCamera_(X→Y) のような再帰段。 `MAX_DEPTH = 4` 段で打ち切る。
- **leaf fallback**: depth が `MAX_DEPTH` に達した時に portal の中身を sky
  color で塗る処理 (= 「これ以上奥は見えない」 の自然な表現)。

## paradigm 比較 (= ライさん pre41 完了時の選択)

`docs/iris-integration-design.md` の K-δ paradigm (= 「main framebuffer に直接
描画」) を維持したまま再帰拡張する。 検討された 3 案:

| | shader pack 互換 | 実装 complexity | メモリ |
|---|---|---|---|
| Plan B (= **採用**): 再帰 K-δ | ◎ 全段で deferred 効果 | △ scissor + projection stack | ◯ 既存 backup 流用 |
| Plan A: RTT ハイブリッド | △ 子 portal は raw | ◯ 旧 paradigm 流用 | △ 子 RT が必要 |
| Plan C: maxDepth=2 MVP | ◎ 親のみ deferred | ◎ 最小変更 | ◯ 不要 |

ライさん pre41 完了時の選択: **Plan B + maxDepth=4 + sky color leaf**。

## paradigm 検討の核心 (= 「なぜ backup buffer が depth 段ごとに不要か」)

K-δ paradigm の core invariant は:

```
clear depth = 0.0  (= 全画面)
polygon mask:    GREATER で polygon 内に depth=1.0 を書く (= polygon 外は 0.0 のまま)
linked world:   LESS で書く (= polygon 外 0.0 で「new < 0」 false → discard、
                                polygon 内 1.0 で「new < 1」 true → write 0..1)
```

この機構は 「polygon mask depth=1.0 + LESS test」 で **polygon 内のみ touch を
保証** する。 子 recursion 段で同じ pattern を行うと:

```
子 recursion での Step C: child polygon AABB 内全部 → depth=0.0 で clear
                          (= 親 linked world block depth が 0.0 に化ける)
子 recursion での Step D: child polygon 内のみ depth=1.0
子 recursion での Step E: child linked world LESS で書く
                          → child polygon 外 (= 0.0) は discard
                          → child polygon 内のみ書かれる
```

これにより **child polygon AABB 内 child polygon 外 region** の color は不変
(= 親描画完了時の親 linked world block の絵のまま) で残る。 つまり子 recursion
は color に対しては「child polygon 内のみ overwrite」 を保証するため、 親描画
完了状態を child の前後で snapshot する必要が無い。 depth は子 recursion で
0.0 に化けるが、 親描画完了後の最終 step (= `restorePortalAabbDepth`) で
親 polygon AABB 全体を main world depth に上書きするため、 化けた depth は
無視される。

→ **既存 `MAIN_FB_BACKUP` 1 つで再帰全段が成立**。 メモリ追加なし。

## entity 漏れ対策 (= 既存 GlCommandEncoderScissorMixin の拡張)

vanilla `RenderLayer.draw` 経由の entity (mob/item/nameplate/particle) は
mod 側から scissor を直接渡せない。 既存 `GlCommandEncoderScissorMixin` は
`PortalRenderer.currentScissor()` を読んで全 `createRenderPass` に scissor
を inject する paradigm。

再帰描画では recursion 段ごとに scissor が異なる (= 親 polygon AABB →
子 polygon AABB)。 解決策: **`currentScissor` を stack 化** し、
`pushScissor` / `popScissor` で recursion stack と同期する。 mixin は最深
stack の scissor を読む。

## projection stack (= oblique projection の nested 適用)

vanilla `RenderSystem.backupProjectionMatrix()` は **単一 slot** で、
nested 不可。 自前で `Deque<GpuBufferSlice>` を持って各 recursion 段の
冒頭で push、 末尾で pop。

各段の oblique projection は:
- **base projection**: main camera 視点の vanilla projection (= 全段で共通、
  recursion 中は不変)
- **per-segment oblique modify**: 各 recursion 段の **target portal**
  (= その段で描画する linked world 側 portal) の平面で Eric Lengyel formula を
  適用。 段ごとに `compute(baseProj, viewMatrix_segment, toPortal_segment)`。

## recursion 木と描画順序

```
realCamera が見る main world に visible な portal たち:
   portal_A   portal_B   portal_C
       │         │         │
   depth=1    depth=1    depth=1
   (virtualCamera_A,         ...)
       │
  linked side world で visible な portal たち:
       │
       ├── portal_C (= 親 linked partner、 mirror reflection)
       │       │
       │   depth=2 (virtualCamera_(A→C))
       │       │
       │   linked side world で visible な portal たち:
       │       │
       │       └── portal_A (= mirror が反射、 さらに奥)
       │               │
       │           depth=3
       │               │
       │           ...
       │           depth=MAX_DEPTH-1: leaf fallback で sky color
       │
       └── portal_D (= 隣の portal が visible な場合)
               │
           depth=2 (virtualCamera_(A→D))
               │
           ...
```

描画順序: depth 0 から 1, 2, 3, … と DFS で各 portal を描画 (= K-δ paradigm
の核心は「polygon mask + LESS test」 で順序非依存)。

複数 child が同 pixel に投影される場合は **painter's algorithm** で「親 camera
からの距離が遠い child を先に draw」 する。 後 draw が前面に書かれるので、
近い child が前面に visible になる。

## leaf fallback (= maxDepth 到達時の sky color)

`MAX_DEPTH` に達した portal は polygon 内を「対応 linked side world の sky color」
で塗る (= polygon mask の depth=1.0 を書きつつ、 polygon 内に sky 色を直接 fill。
linked world の block / entity は draw しない)。

「窓の向こうに空が見える」 視覚で自然な打ち切り。 BSL/Complementary 等の shader
pack では polygon 内の sky 色も deferred composite を経るので、 親の絵と shader
レタッチが揃う。

## algorithm 擬似コード

```
renderPortalSnapshots():           # = WorldRenderEvents.AFTER_TRANSLUCENT
    backup main framebuffer (= 既存 MAIN_FB_BACKUP)
    save base projection (= 全段の oblique base)
    visiblePortals = main world で visible な portal を frustum cull
    visiblePortals.sortByDistanceDescending(realCamera.pos)   # painter
    for portal in visiblePortals:
        renderPortalRecursive(realCamera, portal, depth=0)
    restorePortalAabbDepth(unionAabb)             # 既存
    restoreMainFramebufferOutsideRegion(unionAabb) # 既存

renderPortalRecursive(camera, portal, depth):
    linked = portal.linkedPortal
    if linked is null:
        return

    polygonAabb = computePolygonScreenAabb(camera, portal)
    if polygonAabb is empty:
        return

    if depth >= MAX_DEPTH:
        drawLeafFallback(camera, portal, polygonAabb)
        return

    virtualCamera = transform(camera, portal -> linked)

    pushScissor(polygonAabb)
    pushObliqueProjection(baseProjection, virtualCamera, linked)
    PortalRenderContext.push(portal)
    try:
        clearMainFbDepth(polygonAabb)
        writePortalPolygonMask(camera, [portal])
        renderSinglePortalWorld(camera, virtualCamera, portal, linked)
        # ↑ ここで polygon 内に linked world (block + entity + sky) が描画される

        # 再帰: linked side world に visible な child portal
        childPortals = findVisiblePortalsForCamera(virtualCamera, exclude=portal)
        childPortals.sortByDistanceDescending(virtualCamera.pos)
        for child in childPortals:
            renderPortalRecursive(virtualCamera, child, depth + 1)
    finally:
        PortalRenderContext.pop()
        popObliqueProjection()
        popScissor()

drawLeafFallback(camera, portal, polygonAabb):
    pushScissor(polygonAabb)
    try:
        clearMainFbDepth(polygonAabb)
        # polygon 内に「対応 linked side world の sky color」 を直接 fill
        writePortalPolygonMaskWithSkyColor(camera, [portal])
        # block / entity は draw しない (= sky color のみ)
    finally:
        popScissor()
```

## 既存 paradigm からの change set

1. **`PortalRenderContext.maxLayer = 4`**: 既存 default 3 から bump。
2. **`PortalRenderer.currentScissor`** を `Deque<ScreenRect>` stack に。
   `pushScissor`/`popScissor` を追加し、 mixin は `peek` の値を読む。
3. **`PortalRenderer.projectionStack`** 新規 (= `Deque<GpuBufferSlice>`)。
   `pushObliqueProjection`/`popObliqueProjection`。 vanilla
   `backupProjectionMatrix` は使わない。
4. **`writePortalPolygonMask` / `clearMainFbDepth`** に camera 引数追加
   (= 既存は `WorldRendererArgsCache.camera()` を使うが、 recursion で
   parent virtualCamera に切り替えるため)。
5. **`SimplePortalWorldRenderer.render`** に camera 引数追加 (= 既存も
   virtualCamera を使うが、 oblique 計算で parent camera 視点が必要)。
6. **`renderPortalSnapshots`** の per-portal cycle ループを recursion call
   `renderPortalRecursive(realCamera, portal, 0)` に置き換え。
7. **`drawLeafFallback`** 新規 (= polygon 内 sky color)。
8. **`findVisiblePortalsForCamera`** 新規 (= 全 linked portal を camera 視点で
   frustum cull、 親 stack に既に居る portal は exclude しない =
   「向き合う 2 portal mirror」 paradigm を可能にする)。
9. **`PortalDebugOverlay`** に recursion depth / child count を表示。

## v0.10.0-pre6 改修: layer-specific depth marker scheme

### 問題

v0.10.0-pre5 まで polygon mask は 全 layer で `fragment.z=1.0` を hard-coded
で書いていた。 child layer (depth>=1) は EQUAL=1.0 test で「親 polygon area
内」 area のみ通す paradigm。

しかし grandchild segment (depth>=2) では:

- child portal world rendering で `depth-write=on` のため、 「親 polygon area
  内 child polygon area 内」 area の depth が `block_child.z` (= 0..1、 通常
  < 1.0) に上書きされる。
- grandchild の polygon mask EQUAL=1.0 test は「親 polygon area 内 child
  polygon area **外**」 area (= depth=1.0 のまま、 child segment で touched
  せず) で通り、 grandchild の絵がそこに描画される (= **leak**、 ライさん
  pre5 報告)。

### 解決方針 (= layer-specific depth markers)

各 layer i に固有の marker depth value を割り当てる:

```
V_0 = 1.0       (root)
V_1 = 0.9961    (= 254/255、 Color.a=254 で encode)
V_2 = 0.9922    (= 253/255)
V_3 = 0.9882    (= 252/255)
...
```

**実装**:

- `portal_polygon_mask.vsh` に `gl_Position.z = (Color.a * 2 - 1) * gl_Position.w`
  を追加 (= NDC.z = Color.a * 2 - 1 → gl_FragCoord.z = Color.a)。
- `portal_polygon_mask.fsh` から `gl_FragDepth = 1.0` を **削除** (=
  gl_FragCoord.z が depth として使われる)。
- `PortalPolygonMaskRecursePipeline` の depth-test を EQUAL から **LESS** に
  変更 (= fragment.z=V_i < current.z=V_{i-1} で通る = 親 marker area のみ通る)。
- `writePortalPolygonMask` に `layerDepth` 引数を追加。 child layer は
  `Color.a = 255 - layerDepth` で encode。

### 残課題 (= pre7 で対応予定)

pre6 単独では grandchild leak が解消されない (= ライさん pre6 報告「まだ直って
いません」)。 残る leak の root cause は以下の 2 つ:

1. **portal world rendering の depth-write が on**: child segment で「親 polygon
   area 内 child polygon area 内」 area の depth が `block_child.z` に上書き。
   grandchild の LESS test が `block_child.z` を current として動作し、
   「block_child.z>V_2 area (= 子 sky / 遠い area)」 で通る (= **正しい挙動**:
   子 portal の中の sky の向こうに grandchild が見える)。 これは leak ではない。
2. **親 polygon area 内 child polygon area **外** area の depth が V_0=1.0 のまま**:
   child segment は child polygon shape の rasterization で fragment が出るので、
   child polygon area の **外** は touched せず親 marker (= V_0=1.0) のまま。
   grandchild polygon mask LESS=V_2=0.992 test で 0.992<1.0 通る → grandchild の
   絵が「親 polygon area 内 child polygon area 外」 area に leak (= **真の leak**、
   user の症状)。

## v0.10.0-pre7 改修: inverted ring depth reset

### paradigm

子 segment 開始時に「**親 polygon area 内 子 polygon area 外**」 area の depth を
**0** に書き戻すことで、 後段の polygon mask LESS test が `V_i<0` で fall (=
書かれない) するようにする。 階層的に AND 制約 (= 親 ∩ 子 ∩ 孫) が depth-test
だけで成立する。

### 実装

#### inverted ring shape

- **outer**: NDC 全画面 [-1, 1] x [-1, 1] の四角 (4 corner)
- **inner hole**: 子 portal の 4 corner を親 camera の MVP で NDC に投影
- 4 trapezoid (top / right / bottom / left) で ring 形状、 各 trapezoid を 2
  triangle に triangulate → 計 8 triangle = 24 vertex

scissor stack の top (= ∩ 全段 AABB) によって draw が clip されるので、 outer =
全画面 を渡しても実効 area = 親段 scissor area となる。 outer の正確な形状は scissor
が決めるので、 NDC 全画面で OK。

#### shader / pipeline

`PortalAabbDepthClearPipeline` (= 既存の AABB depth clear) をそのまま流用。 vsh が
NDC 直接受け取り、 fsh で `gl_FragDepth=0` を書く。 LEQUAL test + depth-write on +
color-write off + cull off。 別 shader を作る必要なし。

#### depth state の遷移 (= maxLayer=2 の例)

| step | 親 polygon ∩ child polygon | 親 polygon ∩ child 外 | 親 polygon 外 ∩ child AABB |
|---|---|---|---|
| root segment 終了 | V_0=1.0 (sky) or block.z | V_0=1.0 (sky) or block.z | 0 (AABB clear) |
| **child inverted ring** | (touched せず) | **0** (リセット) | **0** (no-op) |
| child polygon mask LESS=V_1 | V_1 (was V_0、 V_1<1.0 通る) | (touched せず) 0 | (V_1<0 fall) 0 |
| child portal world rendering | block_child.z (depth-write on) | 0 | 0 |
| **grandchild inverted ring** | (touched せず) | **0** (no-op) | **0** (no-op) |
| grandchild polygon mask LESS=V_2 | V_2 (was V_1、 V_2<V_1 通る) | (V_2<0 fall) 0 ✓ leak 解消 | (V_2<0 fall) 0 ✓ |

### 期待される effect

- **leak 解消**: 「親 polygon area 内 子 polygon area 外」 area で grandchild が
  描画されない (= depth=0 area で LESS test fall)。
- **portal world rendering の挙動は変えない**: depth-write on のままで OK。 子
  block の前後関係は vanilla 通りに保たれる。

### 限界

- **子 polygon corner が camera 後方の場合**: clip space `w<=0` で perspective
  divide が不安定 → inverted ring clear を skip (= leak 残るが artifact なし)。
  通常 visible portal で全 corner が camera 前方なので問題は限定的。
- **複雑な polygon 形状**: 4 corner quad portal を仮定。 異形 portal は未対応。

## v0.10.0-pre8 改修: ringclear chat command + default off

pre7 の inverted ring clear を default ON で出した結果、 ライさん実機で **shader
pack ON (BSL/Complementary)** 環境で「再帰描画自体が消える」 regression が発生
(= ライさん pre7 報告 「そもそも再帰のポータル描画がなくなっちゃった」)。

切り分けのため pre8 で:

- `INVERTED_RING_CLEAR_ENABLED` flag を導入、 default `false` (= pre6 互換動作で
  再帰描画は動くが leak は残る)。
- `/portalmod ringclear on|off|toggle` chat command で動的に切替可能。

ライさん pre8 報告 「{@code /portalmod ringclear on} で再帰描画が消えました」
で **inverted ring clear が再帰描画消失の root cause** であることが確定。

## v0.10.0-pre9 改修: polygon mask shader 流用 + world coord 投影

### 問題分析: なぜ inverted ring clear で再帰描画が消えるのか

pre7/pre8 の inverted ring 実装は:

1. CPU 側で `WorldRendererArgsCache.projection() * computeRotationOnlyModelView`
   で MVP を組み立て、 子 portal の 4 corner を NDC に投影 (= inner hole の
   screen 座標)。
2. NDC 全画面 [-1, 1] (= outer rect) と inner hole で 4 trapezoid を triangulate。
3. {@link PortalAabbDepthClearPipeline} (= NDC bypass shader、
   {@code gl_Position = vec4(Position.x, Position.y, -1.0, 1.0)}) で描画 →
   {@code gl_FragDepth = 0.0}。

**shader pack OFF では問題なし**: vanilla は `RenderSystem.setProjectionMatrix`
で global state を設定し、 polygon mask shader の bound `ProjMat` uniform は
{@link WorldRendererArgsCache#projection} と同一値。 inner hole NDC が polygon
mask の screen 投影と pixel-perfect に一致 → child polygon area は inverted ring
の hole の中 → 触られない → 子 polygon mask LESS test が機能する。

**shader pack ON で問題発生**: Iris は polygon mask shader の bound `ProjMat`
uniform を **独自の matrix** に置き換える (= shader pack の deferred composite
が要求する projection、 例えば oblique 修正済みなど)。

```
polygon mask draw: bound ProjMat = Iris の置き換え後 matrix
                   → 子 polygon screen 投影 = Iris 修正後の screen 位置
inverted ring draw: 使用 NDC = WorldRendererArgsCache (= 置き換え前 raw projection)
                   → inner hole = raw projection 由来の screen 位置
                   → polygon mask の draw 位置と **ズレる**
```

inner hole が child polygon area の **外側** に投影されると、 child polygon area
内の depth が inverted ring の trapezoid によって 0 に上書きされる:

1. child polygon mask LESS=V_1=0.996 test: current=0、 0.996<0 で fall → V_1
   marker 書かれない。
2. child portal world rendering LESS test: current=0、 child fragment.z<0 で
   全 fragment fall → 子の絵が描画されない。
3. → **再帰描画消失** (= ライさん報告の症状そのもの)。

### 解決方針: bound ProjMat の共有

inverted ring も polygon mask と **同じ shader** で描画する:

- shader: {@code core/portal_polygon_mask}
  ({@link com.renderingportal.client.render.PortalInvertedRingClearPipeline}
  で wrap)
- pipeline state: color write off + LEQUAL + depth write on + cull off (=
  polygon mask とは色/深度 test が違うが shader は同じ)

vsh は `gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0)` で投影する
ため、 polygon mask の draw と **同じ bound ProjMat** を使う → shader pack ON で
Iris が matrix を置き換えていても両者は一致 → inner hole が child polygon area
と pixel-perfect に揃う。

### vertex 構成の変更

| | pre7/pre8 | pre9 |
|---|---|---|
| vertex 形式 | NDC 直接 ([-1, 1] x [-1, 1] + 子 polygon NDC) | world coord (camera-relative) |
| outer rect | NDC 全画面 [-1, 1] | 子 portal plane を **200x scale** した巨大 corner |
| inner hole | 子 polygon NDC (CPU 計算) | 子 polygon の 4 corner を world coord で渡す (= polygon mask draw と完全に同じ vertex) |
| MVP transform | bypass | shader 内で `ProjMat * ModelViewMat * Position` |

200x scaled outer corner は MVP 投影で確実に NDC frustum 外に投影される (= GL
clip pipeline が screen 端で clip)。 実効 outer 境界は scissor 矩形 (= ∩ 親段
AABB) と一致する。

### w-check による安全策

outer corner が camera 後方になる極端な viewing angle (= camera が portal plane
に近い) では trapezoid 形状が崩壊する。 そのケースでは inverted ring clear を
skip する (= leak 残るが artifact なし)。 w 判定は CPU 側 raw projection で行う
(= shader pack ON で微小な projection ズレがあっても w 符号は変わらない)。

### 期待される effect

- **shader pack ON でも再帰描画動作**: inner hole が polygon mask draw 位置と
  一致するため、 child polygon area の depth が 0 にされない。
- **leak 解消**: 「親 polygon area 内 子 polygon area 外」 area の depth が 0 に
  リセット → grandchild polygon mask LESS test fall → grandchild が leak しない。

### 限界

- **outer 200x scale の portal plane が camera 後方に伸びる場合**: w-check で
  skip。 leak 残るが artifact なし。 通常の portal viewing angle では発生しない。
- **複雑な polygon 形状**: 4 corner quad portal を仮定。 異形 portal は未対応。

## v0.10.0-pre18 結論: Plan Z* 失敗 + Plan B (RT composite) 採用決定

### Plan Z* 試行の流れ

| 版 | 内容 | 結果 |
|---|---|---|
| pre16 | sampler-bind snapshot で polygon mask written area を判定し block area の depth を 0 reset (= leak fix) | depthmask off (= pre15 互換) で leak、 depthmask on で **再帰描画消失** |
| pre17 | debug visualize 追加 (= polygon mask area=緑、 block area=赤、 outside=青)、 sampler 動作の視覚診断 | shader OFF: 「画面全体青」 (= snap=0)。 別場面: 「親=赤、 child=緑、 grandchild=赤」 = sampler bind 自体は機能 |
| pre18 | default を pre15 互換に戻す (= INVERTED_RING_CLEAR_ENABLED=true、 DEPTH_MASK_CLEAR_ENABLED=false) | pre15 互換動作復旧 (= leak ありの再帰描画) |

### Plan Z* design の structural problem

pre17 の debug visualize で「**親=赤**」 観察 (= 親 polygon area の中で block area が dominant) が示すように、 多くの場面で portal world rendering 後の polygon area は block.z で覆われている (= sky 部分は限定的)。

Plan Z\* は「polygon mask written area の **外**」 (= block area + AABB 内 polygon 外) を **depth=0 reset** することで grandchild leak を防ぐ design。 しかし、 child segment の polygon mask LESS test (V_1<existing) が:

```
親 sky area (existing=V_0=1.0): V_1<V_0=true → child polygon mask written ✓
親 block area (existing=0、 reset 済): V_1<0=false → child polygon mask NOT written ✗
```

→ **child portal が「親 polygon area の中 block area と screen 上で重なる area」 で消える**。 ライさんの test 環境では block area dominant の場面が多く、 child portal が大幅に消失して「再帰描画消失」 と認識された。

### K-δ paradigm + LESS test の structural limitation

| 戦略 | grandchild leak | block 越し child portal の可視性 |
|---|---|---|
| block area の depth 維持 (pre6〜pre15) | **leak あり** (= 奥のポータルが手前 block を隠す) | **可視** (= block の前に child portal visible) |
| block area の depth を 0 reset (pre16 Plan Z\*) | leak fix | **不可視** (= block 越し child portal 消える) |

両方を両立させるには depth-only paradigm では実装不可能 (= same depth value で「手前 portal の中身」 と「block の上の portal」 を区別できない)。 stencil buffer も使えない (= 1.21.11 で blaze3d から削除)。

### 教訓

- **K-δ paradigm の inherent constraint**: 「main fb 直接書き込み + LESS test polygon mask」 では layer-specific gating の表現力が depth value range と LESS test paradigm に縛られる
- **sampler bind は driver で機能** (= pre17 visualize で確定)、 でも depth-only gating の表現力不足が解決できない
- **shader pack 互換 (= K-δ の主目的) は維持できたが、 leak fix と two-way trade-off**

### Plan B (= RT composite paradigm) 採用決定

ライさん意思決定 (pre18 時点): K-δ paradigm を放棄し、 **portal world を separate framebuffer に rendering、 main fb に composite** する Plan B (= 当初検討で「Plan Z」 と呼んでいた高 risk 改修) を採用。 leak 完全 解消 + block 越し child portal 可視性の両立を目指す。

実装は別 docs (= [`portal-rt-composite.md`](portal-rt-composite.md)) に design + phase 計画を記録。 pre18 までの K-δ paradigm 実装は branch `feature/recursive-portal-rendering` に history 保存、 Plan B 実装は branch `feature/plan-z-rt-composite` で進める。

---

## v0.10.0-pre16 改修: Plan Z* (K-δ keep + sampler-bind snapshot depth mask clear)

### 背景

pre15 で sort 順を反転 (= 距離昇順 = 近い先) して painter's algorithm を試したが、
ライさん実機で **leak は解消せず**、 さらに `シェーダーをOFFにしてもleakは発生`
を確認。 これで `仮説 (a) 同 layer 兄弟 sort` も `仮説 A2/A3 shader pack 介入` も
否定された。 leak の root cause は K-δ paradigm 自身の **構造的欠陥**:

> **portal world rendering は polygon mask area で gating されない**

`PortalPolygonMaskRecursePipeline` (= LESS test) は polygon mask 自身の write を
gating するが、 後段の portal world rendering は別 mechanism (= scissor + LESS
depth test) で gated される。 scissor=AABB 内全 pixel に raster され、 LESS test で
「polygon mask not written area」 (= AABB 内 polygon 外 = block area) の existing
depth (= block.z) より手前なら write されてしまう。 結果:

```
grandchild rendering での portal world (= linked world) draw:
  - polygon mask area (existing=V_2=0.9922): world.z<V_2 で pass → polygon area
    に grandchild が描画 (✓ 期待挙動)
  - block area (existing=block.z 例 0.5): world.z=0.3<0.5 で **pass** → block の
    手前に grandchild が描画 (✗ leak)
```

これが pre6〜pre15 までずっと残っていた leak の root cause。

### 検討した解決策と難点

#### Plan W (stencil buffer) → 不可能

per-pixel に「polygon mask area = 1、 それ以外 = 0」 の bitmask を持って portal
world rendering を `stencil==1` で gating する canonical 解。 しかし Mojang は
1.21.11 で **blaze3d 抽象から stencil buffer support を削除** している
({@link PortalRenderTarget} 内コメント参照)。 → 不可。

#### GL depth test 系の代替 → 全て難点

`gl_FragDepth` で depth を override すると test/write の value が同一になり、
「polygon mask area を skip しつつ block area の depth を 0 reset」 logic を
1〜2 pass で実装できない。 dual-draw + dynamic reference value 切替も blaze3d で
public API がない。 → impractical。

#### Plan Z (RT composite paradigm) → 高 risk

K-δ paradigm を放棄し、 portal world を separate RT に描いて main fb に composite
する。 K-δ で得られた「Complementary level mostly fine」 を再構築する大改修で、
pre41 milestone 以降の積み重ねが reset される risk がある。

#### Plan Z* (K-δ keep + sampler-bind snapshot depth mask clear) ← 採用

fragment shader で sampler bind した main fb depth snapshot を read することで GL
の depth test 制約を bypass する。 各 portal 段で polygon mask + portal world
rendering の **直後** に:

1. `snapshotPortalDepth(client, polygonAabb)` で main fb depth を
   `PORTAL_DEPTH_SNAPSHOT` の AABB rect 範囲だけ累積 copy。
2. `clearPolygonMaskExteriorDepth(client, polygonAabb, layerDepth)` で snapshot.z
   と vertex Color.a に渡した V_d marker を fragment shader 内で comparison。
   `abs(snap - V_d) < 0.0005` (= polygon mask written area) なら `discard`、
   それ以外 (= block area + AABB 外) なら `gl_FragDepth = 0.0` を出力。

### Plan Z* の core component

#### 新 shader

| | vsh | fsh |
|---|---|---|
| 入力 | `Position.xy` (= AABB rect の NDC 4 corner)、 `Color.a` (= V_d marker) | `PortalDepthSnapshot` sampler、 `v_uv`、 `v_marker` |
| 出力 | `gl_Position.z=-1` (= depth=0)、 `v_uv`、 `v_marker` | `discard` or `gl_FragDepth=0.0` |
| 役割 | NDC quad を生成、 V_d を fsh に pass | snapshot 比較で gating、 polygon area 外を 0 reset |

#### 新 pipeline (`PortalDepthMaskClearPipeline`)

| state | value |
|---|---|
| color write | off (= depth-only pass) |
| depth write | on |
| depth test | LEQUAL (= fragment.z=0 ≤ existing で全 fragment pass、 fsh の discard で gating) |
| blend | off |
| cull | off |
| vertex format | POSITION_COLOR |
| sampler | `PortalDepthSnapshot` |

#### V_d encoding

`PortalPolygonMaskPipeline` と **同一の Color.a encoding** を流用:

```
alpha = 255 - layerDepth (clamped to [1, 255])
V_d   = alpha / 255.0
```

| layerDepth | alpha | V_d |
|---|---|---|
| 0 (root) | 255 | 1.0 |
| 1 (child) | 254 | 0.9961 |
| 2 (grandchild) | 253 | 0.9922 |
| 3 | 252 | 0.9882 |

epsilon = 0.0005 は V_d 間 step 0.0039 (= 1/255) より十分小さく、 floating point
誤差で polygon mask area が誤判定される risk が無い。

#### fragment 単位 effect

| 領域 | snap (= portal world rendering 後の main fb depth) | shader 動作 |
|---|---|---|
| polygon mask area (= sky 部分) | V_d (= polygon mask written、 portal world で touch なし) | `discard` → V_d 維持 |
| polygon area の中 block area | block.z (= portal world block で上書き) | `gl_FragDepth=0` → 0 reset |
| AABB 内 polygon area の外 | main world block.z (= 触っていない) | `gl_FragDepth=0` → 0 reset |
| AABB 外 | (本 quad は AABB rect なので raster されない) | (no-op) |

### 結果として後段 grandchild rendering は

```
child polygon mask LESS V_1=0.9961 < existing:
  - polygon mask area (existing=V_0=1.0): V_1<V_0=true → polygon mask written ✓
  - block area + AABB 外 (existing=0): V_1<0=false → not written ✓

child portal world LESS world.z < existing:
  - polygon mask area (existing=V_1=0.9961): world.z<V_1 で pass → drawn ✓
  - block area + AABB 外 (existing=0): world.z<0=false → fall → not drawn ✓ (leak 解消)
```

### Plan H1 撤回時 (= pre32) との関係

`PORTAL_DEPTH_SNAPSHOT` 自体は pre30 (Plan H1) で導入し pre32 で撤回された。 用途は
全く異なる:

| | Plan H1 (pre30〜31) | Plan Z* (pre16) |
|---|---|---|
| 目的 | polygon 内 sky 部分の depth=1.0 書き戻し | polygon mask 外の depth=0 reset |
| snapshot 用途 | sky 判定 (snap >= 0.999) | polygon mask 判定 (snap == V_d) |
| frame 内 timing | portal-loop 完了後 1 回 | 各 portal 段直後 |
| shader | `portal_sky_depth_recover` | `portal_depth_mask_clear` |
| pipeline 動作 | snap >= 0.999 で gl_FragDepth=1 | abs(snap-V_d)<eps で discard、 else gl_FragDepth=0 |

Plan H1 で発生した shader OFF 雲問題は Plan Z* では再発しない。 vanilla render
order (= solid → cutout → entities → translucent → clouds → particles → END_MAIN)
で **cloud rendering は END_MAIN より前に完了済み**。 Plan Z* の snapshot/depth
mask clear は END_MAIN 内で行われるため、 cloud renderer は Plan Z* の depth state
を見ない。

### `INVERTED_RING_CLEAR_ENABLED` の default 変更 (= true → **false**)

Plan Z* depth mask clear が「polygon mask area の外」 を完全 cover するため、
inverted ring (= AABB 内 polygon 外を 0 reset) は **不要** になる。 default を
false に変更。 fallback として method/pipeline/chat command は keep し、 regression
比較用に `/portalmod ringclear on` で再有効化可能。

### 切替フラグ + chat command

新 flag `DEPTH_MASK_CLEAR_ENABLED` を導入 (= default true、 chat command
`/portalmod depthmask on|off|toggle` で動的切替):

- `on` (default): Plan Z* 有効、 leak 解消が期待される
- `off`: pre15 互換 (= leak ありの recursive rendering)、 regression 比較用

HUD overlay (= `PortalDebugOverlay`) に `depthMsk: ON  [ok WxH V=N]` 行を追加し、
shader/pipeline 動作の status を表示。

### 期待される効果

- ライさん実機で「奥のポータル (= grandchild) が手前 block を隠す」 leak が
  **完全 解消** すること (= K-δ paradigm の root cause fix)
- pre41 milestone (= Complementary level mostly fine) の visual quality は K-δ
  paradigm を keep するため **維持** されること
- shader pack ON/OFF どちらでも leak fix が機能すること (= snapshot mechanism は
  shader pack agnostic)

### 残る uncertainty

- Iris の deferred composite が **PortalDepthMaskClearPipeline** を override する
  可能性。 同 pattern の `PortalSkyDepthRecoverPipeline` は識別子を分けて生き残った
  ため、 同様に問題ないはずだが、 ライさん実機検証が必要。
- 各 portal 段で snapshot copy + 全画面 quad の追加 cost (= portal 数 × 2 GPU
  command per frame)。 通常 portal 1〜数個程度なら negligible。 frame budget で
  制限されているため上限あり。

## v0.10.0-pre15 改修: painter's algorithm の order 逆転 (= sort 順 reverse)

### 背景

pre14 で `INVERTED_RING_INNER_INSET_RATIO` を導入したが、 ライさん実機で
「奥のポータルが手前に描画されることによって 手前 block / entity が一部見えなく
なる」 leak は **解消せず**。 ライさん新仮説: 「描画順序 / priority の問題では？」

### 仮説 (= LESS test gating での painter's order)

私の K-δ paradigm の core invariant の一つは
`PortalPolygonMaskRecursePipeline = LESS test V_i<existing` で gating する点
(= 親 polygon area 内 子 polygon area 外を保護する)。 だがこの LESS gating は
古典的 painter's algorithm (= 「奥から先、 手前を後から塗る、 後の描画が前面」)
と **逆向き** の挙動を生む:

```
子 A (= 近い) を先に描画:
  → polygon area 内に 子 A portal world depth=0.5 が write される

子 B (= 遠い、 子 A と screen 上で重なる) を後に描画:
  → polygon mask LESS test V_1=0.9961 < existing=0.5 → false → not written
  → 子 B mask が書かれない、 子 B portal world も書かれない
  → 子 A の絵が残る (= 前面に visible)
```

つまり LESS test gating の実効挙動は **「first-written wins」** (= 古典 painter's
の **逆**)。

しかし pre10〜pre14 までは慣習的に sort を **距離降順** (= 古典 painter's の
「遠い先」) で行っていた。 これだと同 layer に 2+ portal が screen 上で重なる
場合:

- **遠い portal が先描画 → 前面に居座る**
- **近い portal が後描画 → polygon mask LESS test fall で隠れる**

結果、 ライさん観察の「奥のポータル (= 同 layer の遠い子) が 手前 (= 近い側) を
隠す」 症状と一致する。

### pre15 の対策

`PortalRenderer.java` 2 箇所の sort comparator を反転 (= 距離 **昇順** に変更):

```java
// before (= 距離降順、 遠い先 = 古典 painter's = LESS gating で逆挙動を生む)
list.sort((a, b) -> Double.compare(b.dist, a.dist));

// after (= 距離昇順、 近い先 = LESS gating での正しい painter's)
list.sort((a, b) -> Double.compare(a.dist, b.dist));
```

修正対象:
1. `renderRecursivePortalSession` 内の `rootPortals.sort(...)` (= depth=0)
2. `renderPortalRecursive` 内の `childPortals.sort(...)` (= depth>=1)

### 期待される効果

- 同 layer 内で複数 portal が screen 上で重なる場合、 **近いが前面、 遠いが奥** に
  visible する (= 直感的に正しい painter's の結果)
- ライさん D1 (= maxlayer=2) の leak が「同 layer 内の 兄弟 子 portal の sort 順」
  に起因していれば、 これで解消する

### 残る uncertainty (= pre15 で **fix されない可能性**)

ライさんの「奥のポータル」 の意味が:
- **(a) 同 layer 内の 遠い 兄弟 子 portal** → pre15 で fix
- **(b) recursive 段 の grandchild (= 1 段奥の portal)** → pre15 では fix されない

(b) の場合、 親と 子 / 孫 の前後関係は polygon mask V_i (= layer-specific depth
marker) で gating されており、 sort 順とは独立。 V_i marker のズレ or shader pack
介入が原因なら、 仮説 A (= polygon mask depth を portal_plane.z に変更し shader
pack の sky 誤判定を回避) に進む必要がある。

実機 test で切り分け:
- (a) なら leak が完全 解消 → pre15 で完了
- (b) なら leak 残る → 仮説 A (= pre16 で paradigm shift) に進む

## v0.10.0-pre14 改修: inner hole inset で sliver leak 解消

### 背景

pre13 で debug viz を追加し、 ライさん実機テスト (= A/B/C/D 比較) で次が判明:

| | 設定 | leak |
|---|---|---|
| A | ringclear off (= pre6 互換) | 最大 |
| B | ringclear on (= pre13 既定) | 中 |
| C | ringclear on + maxlayer=1 | なし |
| D | ringclear on + maxlayer=2 | あり (= D1) |

D1 確定 = depth=2 で leak 発生。 これは「depth=1 inverted ring が child polygon
area の境界で **sliver (= 数 pixel の帯)** を残し、 depth=2 polygon mask V_2 が
その sliver area で pass して grandchild が leak する」 構造を示す。

### sliver の root cause

GL の rasterization fill rule:
- 隣接する 2 primitive の共通 edge の pixel は 「左上 fill rule」 で **どちらか
  1 つ** がclaim する (= no double-coverage)。
- 私の inverted ring の inner edge と polygon mask の outer edge は **同じ line** だが、
  別 primitive で、 boundary pixel の claim 方向が **不一致** になる場合がある。
- 結果、 boundary 数 pixel が **どちらでもない** sliver 状態になる:
  - inverted ring が cover しない (= depth=0 が書かれない、 既存 V_0=1.0 のまま)
  - polygon mask V_1 も書かれない (= 元の depth = V_0=1.0 のまま、 LESS test fail
    なので、 そもそも recursive layer の polygon mask は LESS=V_1 < V_0 で pass する)
  - depth=2 で polygon mask V_2 が LESS V_2 < V_0=1.0 → pass → V_2 written
  - depth=2 grandchild world LESS world.z < V_2 → pass → grandchild drawn → leak

### pre14 の対策: inner hole の inset

inner hole の 4 corner を **child portal の中心方向に少し inset** する:

```java
double insetRatio = INVERTED_RING_INNER_INSET_RATIO;  // 既定 0.005 = 0.5%
double halfWFactor = 0.5 * (1.0 - insetRatio);
double halfHFactor = 0.5 * (1.0 - insetRatio);
hwVec = portal.right * portal.width * halfWFactor;
hhVec = portal.up * portal.height * halfHFactor;
```

これで inverted ring が polygon area の **boundary 数 pixel 内側まで cover** し、
sliver が消える。

### trade-off

- **leak 解消**: sliver で grandchild が leak しなくなる。
- **副作用**: portal の縁が inset 比率で削れる:
  - inner hole 周辺の polygon area boundary 数 pixel で polygon mask V が fall (=
    LESS V < 0 false で boundary に V written されない) → portal world が描画
    されない (= 縁が 数 pixel だけ「main world」 で見える)。
  - 0.5% (= 既定) の inset は 3m portal で 1.5cm = 近距離なら 数 pixel、 遠距離
    なら 1 pixel 未満。

### chat command による調整

```
/portalmod ringinset <0.0-0.05>
```

実機で leak 残るなら inset 増やす (= 0.01 / 0.02 等)、 portal 縁削れが目立てば
減らす (= 0.002 等) でバランス調整。 default 0.005 は中庸値。

### HUD 表示

```
ringclr: ON ring=4 skip=0 inset=0.005
```

## v0.10.0-pre13 改修: 専用 shader 版 inverted ring debug viz

### 背景

pre12 で polygon_mask shader 流用版の `INVERTED_RING_DEBUG_VISUALIZE` フラグを
追加したが、 ライさん実機 (= Iris ON+pack BSL/Complementary) で
`/portalmod ringdebug on` でも **何も見えない** という結果が出た。 HUD では
`DEBUG-VIZ` 表示 + `ring=4` で draw call は正常発行。

### 原因仮説

- shader identifier (= `core/portal_polygon_mask`) を流用したことで Iris が
  override path に乗せ、 fragment output を deferred pipeline で上書きする。
- 或いは `depth=0` (= near plane) を持つ fragment は Iris の post-process で
  sky/skybox 扱いされ、 空色などに置き換えられる。

### pre13 の対策

専用 debug viz shader を新規作成 (= identifier 別):

| | pre12 (polygon_mask 流用) | pre13 (専用 shader) |
|---|---|---|
| shader identifier | `core/portal_polygon_mask` | `core/portal_inverted_ring_debug_viz` |
| Iris override 対象 | 同じ identifier なので含まれる | 別 identifier なので外れる |
| depth output | `Color.a` で制御 (= 0.0 で leak fix) | `0.5` 固定 (= sky 判定回避) |
| color output | `vertexColor` (= Color.rgb pass-through) | `vec4(1.0, 0.0, 0.0, 1.0)` 強制赤 |
| color write | on | on |
| depth write | on (= leak fix 効果あり) | off (= viz 専用、 leak fix なし) |
| depth test | LEQUAL | NO_DEPTH_TEST (= 必ず通過) |

### 切り分けのフローチャート

ライさん実機で `ringdebug on` にして:

1. **赤い ring が child portal の周囲に visible** → inverted ring が想定 area
   を covering している。 leak の root cause は **inverted ring 以外**。 pre12
   の黒が見えなかったのは Iris 介入が原因 (= 仮説確定)。
2. **赤い ring が visible にならない** → pipeline / RenderPass の根本的問題
   (= scissor reject、 framebuffer mismatch、 etc.)。 viz と clear で同じ buffer
   / 同じ scissor 使ってるので、 両方 fail する。
3. **赤い ring が portal の中身まで覆う** → inner hole が polygon と ズレ
   (= sort/vertex 計算間違い、 pre11 sort が不十分)。

## v0.10.0-pre12 改修: inverted ring 視覚的 debug 機能 (= polygon_mask 流用版、 pre13 で改修)

### 背景

pre9〜pre11 で inverted ring の topology / vertex 配置を段階的に修正したが、
ライさん pre11 報告で 「再帰描画 OK + leak 残ってます」 という不可解な状態になった:

- 再帰描画 OK = inverted ring の inner hole は child polygon と (おそらく) 一致
- leak 残る = でも 「親 polygon area 内 子 polygon area 外」 の depth が 0 に
  リセットされていない

理論的には pre11 で fix されるはずだが、 user 視認できる症状が継続。 root cause
の切り分けには **inverted ring が実際にどの area を覆っているか** を視覚的に
確認する必要がある。

### 実装

新しい pipeline {@link PortalInvertedRingDebugPipeline} を導入:

| | clear pipeline (pre9〜pre11) | debug pipeline (pre12) |
|---|---|---|
| color write | off | **on** (= 黒の opaque ring を画面に描画) |
| depth write | on (= depth=0 リセット) | on (= 同じ leak fix 効果) |
| depth test | LEQUAL | LEQUAL |
| shader | core/portal_polygon_mask | core/portal_polygon_mask |
| vertex format | POSITION_COLOR | POSITION_COLOR |

shader / vertex format / depth state は同じなので、 **vertex buffer は共有**。
{@link PortalRenderer#clearMainFbInvertedRing} 内で `INVERTED_RING_DEBUG_VISUALIZE`
flag によって pipeline だけ切替。

新 chat command `/portalmod ringdebug on` で flag を有効化。

### 切り分けのフローチャート

debug viz on で次のいずれかが観察できる:

1. **child portal の周囲に黒の ring が出る** = inverted ring が想定 area を
   covering している。 leak area も黒で覆われていれば、 root cause は別 path
   (= depth restore? 別の rendering path? Iris hook?)。
2. **child portal の周囲に黒が出ない** = inverted ring が機能していない (=
   `ring=N` カウンタが 0、 or pipeline state が wrong)。 → ring counter 確認。
3. **child portal の <b>内側</b> も黒で覆われる** = inner hole が portal polygon
   と ズレている (= sort or vertex 計算が間違っている)。 → pre11 sort 修正が
   不十分。
4. **黒の ring が parent polygon area 外までは伸びない** = scissor は機能してる
   が、 leak area の一部が黒で覆われていない (= scissor が大きすぎる？)。

### 残課題 (= pre12 後の方針)

ライさん実機で debug viz on にして、 1〜4 のどのパターンかを切り分け。
パターンに応じて:

- パターン 1: leak 原因が inverted ring 以外。 frame の他 path を疑う。
- パターン 2: pipeline の bind 不全 / scissor 大きすぎ。 RenderPass の log を確認。
- パターン 3: inner hole 計算 (= sort) を修正。
- パターン 4: 親段の scissor を狭める。

## 既知の限界

- **複数 dimension portal**: 現在は同 dimension 仮定。 future TODO。
- **child entity 漏れ**: scissor stack で抑えるが、 vanilla の Iris hook が
  scissor を override する場合は漏れの可能性あり。 ライさん実機で検証。
- **同一 pixel 重複 child**: painter's algorithm で order 解決するが、
  「半透明 portal + 親 portal の絵」 の混合は depth-only paradigm では困難 →
  acceptable trade-off。
