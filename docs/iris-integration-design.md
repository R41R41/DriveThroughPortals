# Iris Integration Design — K-δ paradigm (v0.9.11)

## 0. このドキュメントの位置づけ

`feature/main-fb-portal-rendering` ブランチで進める「**K-δ paradigm への大改修**」の
設計書。 paradigm の core / 描画タイミング / 段階手順 / 影響ファイル / 既知制約 /
将来 path を整理する。

ロードマップ全体は [`simplified-portal-renderer.md`](simplified-portal-renderer.md) 参照。

> **paradigm 改訂 (2026-04-28 v2)**:
> 初版は「自作 shader (SOLID_X) に clipping plane / screen-space region check
> uniform を仕込む」 paradigm だったが、 v0.9.11-pre1 で実装したところ Iris ON+pack
> 環境で SOLID block が描画されない事象が発生。 pre2 で `USE_STRATEGY_X_SOLID = false`
> に切替えて vanilla pipeline (`RenderPipelines.SOLID_BLOCK`) に戻したところ、
> Iris が shader pack 用 deferred shader (`gbuffers_terrain`) に書き換えて GBuffer
> に正しく書けるようになり、 **portal 内外で atmospheric が揃う** ことが確認された
> (= K-δ paradigm 成立)。 これを受けて、 step1 (b)/(c)/(d) は「自作 shader 改変」
> から「**main fb backup + depth マスク**」 paradigm に改訂。 詳細は本文参照。

## 1. 目的と非目的

### 目的
- **portal 内外で shader pack の post-process atmospheric が同一に適用される**
  - 具体的には: color tone, fog tint, bloom, tonemap, vignette
  - 結果として「現実世界の中に別空間への扉がシームレスにある」感じが達成される
  - Iris OFF 環境でも regression がないこと

### 非目的 (= K-δ paradigm の限界、 IP も同じ)
- shader pack の **chunk shader による advanced lighting** (= 影/PBR/godrays/SSAO/
  water reflection) を portal 内で正しく適用すること
  - これは K-ε の領域。 Iris 本体への PR が必要。 v0.11.x+ の任意 path
- TAA / Motion Blur が portal 内で正しく動作すること
  - shader pack 側の制約。 OFF 推奨 (IP も同じ)

## 2. paradigm 比較

### v0.9.10 (RTT)
```
┌─ portal target fb ─┐    ┌─ main fb ──────────────────┐
│ portal world       │    │ main world                 │
│ (vanilla shader)   │    │ (shader pack chunk shader) │
└─ depth + color ────┘    │  ┌─portal quad ────┐       │
       │ texture          │  │ ScreenSpaceUV → │       │
       └────────────►─────┴──┤ portal target   │       │
                             │ から sample     │       │
                             └─────────────────┘       │
                             shader pack post-process  │
                             (portal quad の色が       │
                              shader pack 経路で       │
                              二重発火 → portal 内外  │
                              で色味が異なる)          │
                             └────────────────────────┘
```

問題点:
- portal 内 = vanilla 経路で描画 → shader pack の色味が乗らない
- portal 外 = shader pack 経路で描画 → portal 内外で色味が違う
- 「シームレス感」 が出ない

### v0.9.11 (K-δ depth + backup paradigm)
```
 ① 描画前: main fb の color/depth を backup fb に コピー
                          ┌─ mainFbBackup ────────────┐
                          │ main world                │ ← copyTextureToTexture
                          │ (shader pack chunk shader)│   で snapshot
                          └───────────────────────────┘

 ② portal block 描画時に portal block 表面の depth だけ main fb に書く
    (color は書かない or 縁の装飾のみ) ⇒ portal 平面より手前の portal world は
    vanilla の depth test (LESS) で自動 discard

 ③ portal world を main fb に描画 (vanilla pipeline + 通常 depth test LESS)
                          ┌─ main fb ──────────────────┐
                          │ main world (= 部分上書き) │
                          │  ┌─portal world ──┐       │
                          │  │ block / entity │       │ ← portal 平面より奥のみ描画
                          │  │ celestial      │       │   (depth test で discard)
                          │  └────────────────┘       │
                          │ portal world は portal 領域外にも広がる(= まだ重なる)
                          └────────────────────────────┘

 ④ portal 領域外の pixel を mainFbBackup から main fb に blit 復元
                          ┌─ main fb ──────────────────┐
                          │ main world (= 復元済み)   │
                          │  ┌─portal region ──┐       │
                          │  │ portal world    │       │ ← portal 領域内のみ
                          │  │                 │       │   portal world が残る
                          │  └─────────────────┘       │
                          │ shader pack post-process   │
                          │ (main fb 全体に効く →     │
                          │  portal 内外で同じ色味)   │
                          └────────────────────────────┘
```

paradigm の核:
- portal world は **main fb に直接描画** (= portal target framebuffer は廃止)
- 描画は **vanilla pipeline** (= `RenderPipelines.SOLID_BLOCK` 等) を使う
  → Iris が shader pack 用 deferred shader に書き換える → GBuffer と互換 → 描画成功
- 描画前に main fb の color/depth を **backup**、 描画前に main fb の **depth を 1.0 で clear**
  (= portal world fragment が LESS test を通過するように)、 描画後 portal 領域外を
  **blit 復元** で portal 領域内だけ portal world にする (= 自前 screen-space region check
  shader 不要)
- shader pack の post-process は main fb 全体に効く → atmospheric が portal 内外で同一

> **v3 改訂メモ (pre9)**: 当初の設計では「portal block 表面の depth マスクを書いて、 portal
> world 描画時に LESS test で portal 平面より手前を discard」 と書いていたが、 実装中に
> 致命的な誤りに気付いた: portal world fragment は **仮想カメラ視点** の NDC depth、 main
> fb の既存 depth は **player camera 視点** の NDC depth で、 同じ projection を使っても
> camera origin が違うので NDC depth は coordinate space が異なる ⇒ 直接比較は意味を成さない。
> 偶然 portal world fragment が「奥」 と判定されて全 fragment が discard されることが多発
> し、 portal block 領域に何も描かれない症状が出た。
>
> 解決策: portal world rendering 直前に main fb の depth 全体を 1.0 で clear する。 これで
> portal world rendering の LESS test は「fragment depth &lt; 1.0」 で全 fragment 通過し、
> portal world 内部の SOLID/CUTOUT pass 間 occlusion は depth write で維持される。 portal
> 領域外は backup から depth+color を復元するので main world も保護される。

## 3. K-δ paradigm の core

### 3-1. 描画タイミング

`WorldRenderEvents.END_MAIN`:
- terrain pass (solid + cutout + entities + translucent + clouds + particles) 後
  = main fb の color/depth が出揃っている
- post-process 前 = shader pack の `composite/0..N` / `final` が portal world を含めて
  main fb に効く

> **メモ**: 設計初稿では `AFTER_TRANSLUCENT` と書いていたが、 1.21.11 の Fabric API
> (= fabric-rendering-v1 16.x) には `AFTER_TRANSLUCENT` symbol が存在しない。
> 利用可能なのは `STARTMAIN` / `AFTER_ENTITIES` / `BEFORE_BLOCK_OUTLINE` /
> `BEFORE_TRANSLUCENT` / `DEBUG_RENDER` / `END_EXTRACTION` / `ENDMAIN` 等。
> このうち目的 (terrain + entity + translucent 全部後 / post-process 前) に最も
> 一致するのが `END_MAIN`。 既存 `PortalRenderer` も `END_MAIN` で hook しており、
> timing 自体は変えずに **描画先のみ portal target → main fb** に切替える。
> 不足タイミングがあれば後段で mixin 補完 (= IP は `LevelRenderer` の各 phase に
> 細かく inject している)。

### 3-2. main fb backup → 描画 → 領域外復元

paradigm の中核:

```
 ┌─────────────────────────────────────────────────────────────────────────┐
 │ END_MAIN コールバック内 (= terrain + entity + translucent 後)            │
 ├─────────────────────────────────────────────────────────────────────────┤
 │ ① backup: main fb の color/depth を mainFbBackup fb に                  │
 │     copyTextureToTexture でコピー                                       │
 │                                                                         │
 │ ② depth=1.0 clear: main fb の depth attachment 全体を 1.0 で clear       │
 │     - 既存 main world depth は player camera 視点。 portal world         │
 │       fragment は仮想カメラ視点 → coordinate space が違うので比較        │
 │       不可。 一旦 main fb depth を 1.0 (= 一番遠い) にリセット           │
 │     - clearDepthTexture(GpuTexture, double) を使う                       │
 │                                                                         │
 │ ③ portal world を main fb に描画 (vanilla pipeline + depth test = LESS) │
 │     - vanilla SOLID_BLOCK / CUTOUT_BLOCK / entity / celestial pipeline  │
 │     - depth test LESS で「fragment depth < 1.0」 → 全 fragment 通過      │
 │     - portal world 内部の SOLID/CUTOUT/entity 間 occlusion は depth     │
 │       write で維持される (= 各 layer 描画後の depth が次の layer に     │
 │       LESS test として作用)                                            │
 │                                                                         │
 │ ④ 復元: portal 領域外の pixel を mainFbBackup から main fb に blit       │
 │     - portal 領域 = portal block 群の bounding rectangle (screen-space) │
 │     - 領域外 = portal rectangle の上 / 下 / 左 / 右 の 4 矩形を順次     │
 │       copyTextureToTexture で backup → main fb にコピー                 │
 │     - color と depth 両方を blit (= portal 領域外は ① より前の状態に    │
 │       完全復元、 ② で clear した depth も上書きで戻る)                  │
 └─────────────────────────────────────────────────────────────────────────┘
```

### 3-3. depth=1.0 clear (= portal world の LESS test を通すため)

main fb の depth 全体を 1.0 (= 一番遠い) にリセットすることで、 portal world rendering の
LESS test を通過させる。

**なぜ必要か**:
- main fb の既存 depth = player camera 視点で main world geometry までの NDC depth
- portal world fragment depth = **仮想カメラ視点** で portal world geometry までの NDC depth
- coordinate space が違うので直接比較は意味を成さない (= 偶然「奥」 判定で discard される)
- 一旦 1.0 にリセットすれば「fragment depth &lt; 1.0」 で全 fragment 通過し、 portal world
  内部の occlusion (= SOLID 描画後の depth が CUTOUT pass の LESS test に効く) は維持される

**実装**: `CommandEncoder.clearDepthTexture(GpuTexture, double)` (= MC 1.21.11 の blaze3d API、
javap で confirm 済み) を `PortalRenderer.clearMainFbDepth(client)` 経由で呼ぶ。 backup
(= step1 (b) の `backupMainFramebuffer`) が成功している場合のみ実行 (= 失敗時は復元不可
なので main world depth を保護)。

**`PortalBlockEntityRenderer` は不要**: 当初の設計 (= depth マスクで portal 平面より手前
を LESS test で discard) は coordinate space の違いで機能しない (上述)。 そのため
`PortalBlockEntityRenderer` を改修する step1 (d) は **不要** に。 vanilla の portal block
model (= `portal_block_linked.json`) は既に空 (`elements: []`) なので terrain pass で
何も描画されない (= portal block 表面は透明) → portal 領域には portal world がそのまま
透けて見える。

### 3-4. main fb backup の paradigm 詳細

`mainFbBackup` framebuffer:
- main fb と同じサイズ / format で作成
- color attachment + depth attachment
- 既存の `PortalRenderTarget` を**転用** (= GPU resource 使い回し、 名前は misnomer だが
  step2 で `MainFbBackup` 等にリネーム予定)

backup の流れ:
1. `CommandEncoder.copyTextureToTexture(mainFb.color → backup.color)` で color snapshot
2. `CommandEncoder.copyTextureToTexture(mainFb.depth → backup.depth)` で depth snapshot
3. portal world 描画
4. portal 領域外を backup から blit 復元 (= 後述 3-5)

復元 (step1 (c)) の paradigm:
- 単純な選択肢 A: **fullscreen blit + scissor**
  - portal 領域の screen-space rectangle を計算
  - GL の scissor で「rectangle の外側」 を有効化 → backup texture を fullscreen quad で blit
  - 但し scissor は単一 rectangle しか設定できないので「領域外 = 4 つの rectangle (上下左右)」 を
    分割して 4 回 blit、 もしくは
- 選択肢 B: **fullscreen quad + fragment shader で region check**
  - vanilla の `Framebuffer.drawBlit(GpuTextureView)` を借用
  - blit 用 shader (vanilla の `core/blit_screen` 系) を fork し、 「portal region 内なら discard」
    の 1 行を追加した自作 blit shader を作る
  - これは shader だが、 描画 pipeline は post-process (= ストレートな fullscreen quad) なので
    Iris の介入を受けない (= post-process pipeline は shader pack の対象外)
- 選択肢 C: **portal 領域だけ portal world からコピー、 残りは backup を全画面 blit**
  - 順序: 全画面 backup → main fb (= 一度 main world に戻す) → portal 領域だけ portal world
    描画
  - これは順序が逆だが、 portal world 描画前に portal block depth マスクが必要なので順序が複雑

選択肢 A が最も簡単 (= shader 改変なし) だが、 step1 (c) の見た目で「portal 領域の境目が
階段状」 になる可能性。 高品質には B が必要。 step1 (c) では A で先に動かして、 step2 で B を検討。

### 3-5. portal 領域 (screen-space rectangle) の計算

各 portal pair について、 portal の「outline 4 corner」 (= portal block 群の外周 4 頂点) を
player camera で screen-space に投影し、 axis-aligned bounding rectangle を取る:

```java
// CPU 側で計算
Vec3d[] corners = portal.getOutlineCorners(); // world space, 4 vertices
Vector4f[] ndc = new Vector4f[4];
for (int i = 0; i < 4; i++) {
    ndc[i] = projection × view × Vector4f(corners[i], 1.0);
    ndc[i] /= ndc[i].w; // perspective divide
}
float minX = min4(ndc[i].x); // ... 同様に minY/maxX/maxY
// NDC (-1..1) → pixel (0..screenW)
int rectMinX = (int) ((minX + 1) * 0.5 * screenW);
// ...
```

注意:
- portal が L 字型等の非凸形状の場合は bounding rectangle で過剰に広く取られる
  (= portal 領域外でも portal world が見える)。 v0.9.11 では受容、 v0.9.12+ で対応
- portal の一部が画面外の場合は rectangle が画面に clip される (= 自然挙動)
- portal が背面 (= camera の後ろ) にある場合は描画スキップ (= 復元不要)

## 4. 段階的 step

各 step で build & deploy & ライさんテストを挟む。

### K-δ-step1 (a): outputColorTextureOverride を外す

**目標**: portal world が main fb に描画される状態を作る (= 全画面 portal world が
出る状態)。 atmospheric が portal world 部分に効くか確認。

**触るファイル**:
- `SimplePortalWorldRenderer.java`: `drawLayerPass` の `target.colorView()`/`depthView()`
  attachment を main fb の view に置換。 `IrisCompatHelper.setIsMainBound(false)` の
  try-finally を削除 (= main fb 描画では Iris の override がむしろ効くべき)。
  sky gradient の clear は暫定無効化 (step1(c) で paradigm 変更予定)
- `PortalRenderer.java`: timing は `END_MAIN` のまま (= 描画先だけ切替)。
  Javadoc を K-δ paradigm に書き換え
- `PortalEntityRenderer.java`: `RenderSystem.outputColorTextureOverride` の override
  を削除。 vanilla の `RenderLayer.draw` がそのまま main fb (or 現在の override 値) に書く
- `PortalCelestialRenderer.java`: 各 RenderPass の attachment を main fb view に置換

**期待される見た目**:
- 画面全体に portal world が描画される (= portal block 領域以外も portal world で覆われる)
- shader pack の post-process が portal world に効く (= color tone が揃う)
- portal block 周辺の vanilla portal model も依然として見える (= 半透明紫が portal world の上に重なる)

**検証ポイント**:
- Iris ON+pack で画面全体に「shader pack の色味」 で portal world が描画される? ✅
- Iris OFF で画面全体に「vanilla の色味」 で portal world が描画される? ✅
- log に redirect 関連のエラーが出ない?
- crash しない?

### K-δ-step1 (a): outputColorTextureOverride を外す ✅ 完了 (v0.9.11-pre1/pre2)

**結果サマリ**:
- pre1: SOLID_X 自作 pipeline で main fb 描画 → Iris OFF 成功 / Iris ON+pack で SOLID block
  消える事象発生
- pre2: `USE_STRATEGY_X_SOLID = false` (vanilla pipeline) に切替 → Iris ON+pack でも block
  描画成立 + atmospheric が main world と揃うことを確認 = **K-δ paradigm 成立**
- 重なり (= 全画面 portal world + main world) は step1 (a) の中間状態として想定通り

### K-δ-step1 (b): main fb backup を実装

**目標**: portal world 描画前に main fb の color/depth を backup fb にコピーする。
描画後の復元 (step1 (c)) に必要な前提を整える。

**触るファイル**:
- `PortalRenderTarget.java`: 既存の `PortalRenderTarget` を「main fb backup 用 fb」 に転用。
  サイズは main fb と同じ。 color + depth attachment。 (step2 で `MainFbBackup` にリネーム予定)
- `PortalRenderer.java`: `renderPortalSnapshots()` の冒頭で main fb の color/depth を backup fb
  に `copyTextureToTexture` でコピーする処理を追加。 portal が 0 個なら backup スキップ
- `simple/SimplePortalWorldRenderer.java`: 描画はそのまま (= step1 (a) で main fb 描画に切替済み)。
  `target` 引数は backup fb を指すが、 描画には使わない (= main fb への描画は変わらず)

**期待される見た目**: 
- step1 (a) と完全に同じ (= 全画面 portal world + main world が重なる)
- 見た目に変化なし。 内部で backup を取っているだけ
- HUD に backup 関連の情報を追加 (= backup ok/FAIL、 backup size 等)

**検証ポイント**:
- crash しない
- backup fb のリソース確保が成功している (= `cap=` 表示)
- 描画 fps に明らかな低下がない (= copyTextureToTexture は GPU 内コピーで軽量のはず)

### K-δ-step1 (c): portal 領域外を backup から復元

**目標**: portal world 描画後に portal 領域外を main fb backup から main fb に復元する。
これで「portal 領域内だけ portal world、 portal 領域外は main world」 状態になる。

**触るファイル**:
- `PortalRenderer.java`: `renderPortalSnapshots()` の末尾で、 portal 領域外を blit 復元する
  処理を追加
- (新規) `PortalScreenRegion.java`: portal の outline 4 corner を world → screen space に
  投影し、 axis-aligned bounding rectangle (NDC + pixel) を計算するヘルパ
- (新規) `MainFbRestoreRenderer.java`: backup fb の color/depth を「portal 領域外」 に
  blit する処理。 paradigm は **選択肢 A: scissor で 4 分割 blit** を採用
  (= portal rectangle の上 / 下 / 左 / 右 の 4 つの矩形を順次 scissor + 全画面 blit)

**期待される見た目**:
- portal 領域内: portal world が表示される
- portal 領域外: 元の main world が見える (= 重なりが解消)
- portal 内外で atmospheric が同じ tone (= K-δ の本命検証で確認済み)
- 但し portal block 表面はまだ vanilla の portal model (= 紫の半透明) が見える
  (= step1 (d) で対処)
- portal 領域の境目は階段状 (= scissor の rectangle 単位で復元するため)。 step2 で改善

**検証ポイント**:
- portal 領域外が main world に戻る
- portal 領域内が portal world のままで残る
- portal 形状が L 字等の場合は bounding rectangle で過剰に portal world 領域が広がる
  (= 受容、 v0.9.12+ で対応)

### K-δ-step1 (d): main fb depth=0.0 clear (= 旧「全画面 1.0 clear」 を v4 で改訂)

**v4 改訂理由 (pre10)**: pre9 では「main fb depth を全画面 1.0 で clear」 して portal world rendering
の LESS test を全 fragment 通過させたが、 これでは portal の AABB 全体 + その外にも portal world が
見える状態になり、 後段 step1 (c) の AABB 矩形復元では polygon と AABB の隔たりに portal world
が漏れて視認できる jagged edge が発生した (= ライさん検証で `vis=8/8` 時に確認)。 portal の中だけ
に portal world が見える状態を達成するには、 polygon 単位でのマスクが必要。

**v4 paradigm**: depth clear の値を 0.0 (= 一番手前) に変更し、 全画面で portal world rendering の
LESS test を **失敗** させる。 portal の polygon 内のみ depth=1.0 を別 step (e) で書き戻すことで、
polygon 内だけ LESS test が通過する。

**触るファイル**:
- `PortalRenderer.java`: `clearMainFbDepth(client)` の clear 値を 1.0 → 0.0 に変更。
  `renderPortalSnapshots()` で `backupMainFramebuffer()` の **直後**、 `writePortalPolygonMask`
  の **直前** に呼ぶ
- `PortalDebugOverlay.java`: HUD `depthClr: [ok|disabled|clear-fail:Xxx]` (既存)

**期待される挙動 (単体)**: depth=0.0 clear 直後の状態では portal world rendering が画面全体で
LESS 失敗 → portal world が画面に何も描画されない。 step1 (e) と組み合わせて初めて意味を持つ。

### K-δ-step1 (e): portal polygon depth mask (v4 改訂で追加)

**目標**: portal の 4 corner で形成される **polygon 内のみ** depth を 1.0 で書き戻し、 portal
world rendering の LESS test を polygon 内だけで通過させる。 これで「portal の中だけに portal
world が見える、 polygon 外には main world が見える」 が pixel 単位で成立する。

**paradigm**:
1. step1 (b): main fb backup (color + depth)
2. step1 (d) v4: main fb depth 全体を **0.0** で clear
3. step1 (e): portal の 4 corner を player camera MVP で NDC に投影 → polygon 内 depth=1.0 を書込
4. portal world rendering (vanilla pipeline + LESS test)
   - polygon 内 (depth=1.0): fragment depth &lt; 1.0 で大半通過 → 描画
   - polygon 外 (depth=0.0): fragment depth &gt; 0 で確実に discard
5. step1 (c): portal 領域外 (= AABB 外) を backup から復元 (= main world depth+color が戻る)

**触るファイル (新規)**:
- `assets/renderingportalmod/shaders/core/portal_polygon_mask.{vsh,fsh}` (新規):
  vsh は NDC を直接受け取り `gl_Position = vec4(pos.xy, 1.0, 1.0)` を出力。 fsh は dummy color
  (= color write は pipeline で off)。 uniform / sampler は一切使わない (= Iris の介入対象外)
- `client/render/PortalPolygonMaskPipeline.java` (新規):
  自作 RenderPipeline。 `withColorWrite(false)` / `withDepthWrite(true)` /
  `withDepthTestFunction(NO_DEPTH_TEST)` / `withCull(false)` / `withoutBlend()` /
  `withVertexFormat(POSITION, TRIANGLES)`
- `client/render/PortalRenderer.java`:
  新規 method `writePortalPolygonMask(client)` を追加し、 `clearMainFbDepth()` の **直後** に
  呼ぶ。 各 portal の 4 corner を BufferBuilder に流して 2 triangle (= 6 vertex) を emit。
  全 portal の vertex を 1 つの GpuBuffer にまとめて 1 RenderPass で描画
- `client/PortalDebugOverlay.java`:
  HUD に `polyMask: [ok-NportalsM] tris=N covered=N (fallback)` 行を追加

**部分 visible portal (= corner が camera 平面を跨ぐ) の暫定処理**:
4 corner のうち 1 つでも `clip.w ≤ 0` の portal は polygon mask を作れない (= NDC 投影が壊れる)。
暫定で「全 portal が部分 visible (= portalsCovered = 0 かつ portalsBehind > 0)」 の場合は
**全画面 quad で polygon mask を fallback 描画** する。 これは step1 (c) の `computePortalScreenUnion`
の「visibleCorners < total → 全画面 portal 領域扱い」 と整合する暫定挙動で、 portal がカメラの
すぐ前にある状況でも portal world が見える状態を維持する。 step2 で proper な near-plane
polygon clipping に置き換える。

**Iris 互換性**: 自作 shader は uniform を一切使わず、 自作 RenderPipeline は post-process 系
(= color write off, depth-only) なので Iris の deferred shader 書換対象外。 Iris ON+pack でも
同じ挙動になるはず (= pre10 では Iris OFF を優先検証)。

**期待される見た目** (Iris OFF):
- `vis=8/8` (全 corner 前方): portal の polygon 内のみに portal world が見える、 polygon 外
  (= AABB 内含む) は main world が見える ⇒ jagged edge 解消 ⇒ K-δ paradigm 完成
- `vis=4/8` (部分 visible): fallback で全画面 quad polygon mask → 全画面 portal world →
  AABB 復元 full-region で全画面 portal world (暫定挙動)
- `vis=0/8` (全 corner 後方): polyMask covered=0、 portalsBehind=0 で polygon mask は何も
  emit されない (= 描画 skip) → portal world rendering 全画面 LESS 失敗 → AABB 復元 fullscreen
  で main world (= 通常状態)

**完成形** → 検証中。 OK なら v0.9.11 release 候補。

### K-δ-step2: portal 縁の品質調整

**目標**: portal の縁での pixel-precision な切れ目を実現する。

調整項目:
- clipping plane の精度 (= z-fighting 対策)
- depth bias (= portal block 表面の depth を僅かに portal block の前/奥にずらす)
- mirror face culling (= 仮想カメラから見たときの face culling 状態)
- screen-space region check の edge antialiasing (= 縁が階段状になるのを smooth)
- portal の縁の装飾描画 (= 細い枠を出すか、 自然な切れ目にするか)

ライさんと検証しながら詰める。

### K-δ-step1 (a)〜(d) の確認の進め方

各 step で:
1. 実装 → build → deploy
2. ライさんが Minecraft で確認 (Iris OFF / Iris ON+pack 両方)
3. 想定通りの見た目か検証
4. ログを確認して redirect / crash の問題がないか確認
5. 想定外の挙動があれば原因調査 → 修正 → 再 build

step1 (a) で全画面 portal world が出ない / step1 (b) で clipping plane が効かない
等の問題が出た場合、 各 step ごとに原因を切り分けやすい。

## 5. 影響ファイル一覧

新規・改修するファイル:

| ファイル | 状態 | 改修内容 | 進捗 |
|---|---|---|---|
| `simple/SimplePortalWorldRenderer.java` | 中改修 | main fb 描画 (mainOutputColorView/DepthView ヘルパ)、 IrisCompatHelper 削除、 sky gradient 暫定無効化 | step1 (a) ✅ |
| `simple/PortalEntityRenderer.java` | 中改修 | outputColorTextureOverride の override 削除 | step1 (a) ✅ |
| `simple/PortalCelestialRenderer.java` | 中改修 | 各 RenderPass attachment を main fb view に置換 (sun/moon/stars 3 箇所) | step1 (a) ✅ |
| `simple/SimplePortalPipeline.java` | 軽微 | `USE_STRATEGY_X_SOLID = false` に切替 (= vanilla SOLID_BLOCK 使用) | step1 (a) ✅ (pre2) |
| `PortalRenderer.java` | 中改修 | END_MAIN のまま、 Javadoc K-δ 化、 main fb backup を冒頭に追加、 main fb depth=0.0 clear を追加、 portal polygon mask を追加、 portal 領域外復元を末尾に追加 | step1 (a) ✅ → step1 (b) ✅ → step1 (c) ✅ → step1 (d) ✅ → step1 (e) で `writePortalPolygonMask` 追加 |
| `PortalPolygonMaskPipeline.java` (新規) | 新規 | step1 (e) で polygon depth mask 専用の自作 RenderPipeline を追加 | step1 (e) |
| `assets/.../shaders/core/portal_polygon_mask.{vsh,fsh}` (新規) | 新規 | step1 (e) で polygon mask 専用の自作 shader (NDC 直接受取、 z=1.0 出力) | step1 (e) |
| `PortalBlockEntityRenderer.java` | **改修不要** | 当初の depth マスク改修は coordinate space の違いで機能しないため不要に。 v3 改訂で `clearMainFbDepth` paradigm に置換 | - (改修対象から外れた) |
| `PortalRenderTarget.java` | 転用 → 改名 | main fb backup fb として使い回す。 step2 で `MainFbBackup` にリネーム予定 | step1 (b) で転用 |
| `simple/PortalTextureManager.java` | 廃止候補 | step1 (d) で削除 (= portal target texture 不要に) | step1 (d) |
| `simple/PortalDynamicTexture.java` | 廃止候補 | step1 (d) で削除 | step1 (d) |
| (新規) `PortalScreenRegion.java` | 新規 | portal の outline 4 corner を screen-space に投影、 bounding rectangle 計算 | step1 (c) |
| (新規) `MainFbRestoreRenderer.java` | 新規 | backup fb の color/depth を portal 領域外に scissor + blit で復元 | step1 (c) |
| `client/compat/IrisCompatHelper.java` | 簡素化 | setIsMainBound 関連は K-δ では使わない。 isShaderPackInUse は HUD で残す | step1 (a) ✅ |
| `assets/.../shaders/core/portal_world.{vsh,fsh}` | **使わない** | K-δ では vanilla shader を使うので自作 shader は dead code。 step2 で削除 | - |
| `client/PortalDebugOverlay.java` | 軽微 | K-δ status 表示 (`mode: K-δ main-fb /...`) | step1 (a) ✅ |

## 6. 既知制約 (= K-δ の限界)

### 効果が portal 内外で同一になる項目 ✅
- color tone / 色彩補正 (= shader pack の `composite` パス)
- atmospheric fog tint
- bloom (= 光源の輝き)
- tonemap (= 階調圧縮)
- vignette
- vanilla の lighting (= block light, daylight cycle, vanilla AO)

### 効果が portal 内では効かない項目 ⚠
- shader pack の影 (= shadow map による sun/moon shadow)
  - 影は仮想カメラ位置の shadow map が必要。 K-δ paradigm では「player camera から見える
    portal world」 を描画するだけで shadow map の portal-aware な切替えはしていない
  - portal world の block は shader pack 用 deferred shader (= `gbuffers_terrain`) で
    描画されるが、 shadow map は player camera 用のままなので影が間違った方向に向く
- shader pack の PBR / 金属反射 (= 仮想カメラ位置からの reflection が必要だが対応していない)
- shader pack の godrays / volumetric light
- shader pack の SSAO / SSR (= screen-space effects、 portal 領域内では正しく動かない可能性)
- shader pack の water reflection / refraction (= 仮想カメラ位置からの reflection が必要)

### portal 内で破綻する項目 ❌
- TAA (= Temporal Anti-Aliasing): 前 frame buffer が portal 用に分かれていないため残像
- Motion Blur: 同上
- 対策: shader pack の設定で OFF にすることを推奨 (IP も同じ)

### IP との比較
- IP も `IrisCompatibilityPortalRenderer` paradigm では同じ制約
- 公式 doc では「BSL works mostly fine」 「Complementary works」 等の表現
- 重い PBR shader (= SEUS PTGI、 Sildurs 等) は portal 内では効果が完全に欠落

## 7. K-ε への将来 path (v0.11.x+)

K-δ で「色味は揃うけど影は portal 内で vanilla 並み」 を確認後、 もしライさんが
「やはり影も揃えたい」 と判断すれば K-ε に進む。

K-ε の core:
- portal 描画時に、 Iris の各種 uniform (= camera position, view direction, sun direction,
  shadow matrix, projection matrix etc.) を **portal 越しの仮想カメラ用に書き換える**
- 各 logical viewpoint (= 各 portal の virtual camera) ごとに前 frame buffer / shadow map
  / TAA history buffer を別 store
- これにより shader pack の chunk shader が portal 内でも正しい uniform で動く ⇒
  影、 PBR、 godrays、 SSAO 等が portal 内でも正しく適用される
- 前提: Iris 側に「portal-aware uniform / per-view buffer」 の API が必要
- 現状 Iris にはこの API がない → **Iris 本体への PR が必要**

工数の目安: 6 ヶ月以上 (= IP も部分的にしか達成していない)。 v0.11.x+ の任意 path。

## 8. 移行時のロールバック方針

K-δ paradigm への移行で重大な問題が出た場合のロールバック:
- 各 step で git commit を切る
- step1 (a) → step1 (b) → ... の順で commit
- 問題が出た step を `git revert` で戻せる
- v0.9.10 の paradigm は `main` ブランチに保持されているので、 そちらに切り戻せば
  最悪のケースでも v0.9.10 状態に戻れる

---

更新履歴:
- 2026-04-28 初版 (= K-δ paradigm 設計確定 / 自作 shader + clipping plane + screen-space
  region check uniform paradigm)
- 2026-04-28 v2 改訂 (= K-δ paradigm 改訂 / **main fb backup + depth マスク + 領域外
  blit 復元** paradigm)
  - 動機: pre1 で SOLID_X 自作 pipeline が Iris ON+pack の deferred GBuffer と format
    不一致を起こし block 描画失敗。 pre2 で vanilla pipeline に切替えたら成功
  - 帰結: vanilla pipeline で main fb 描画する以上、 自作 shader の改変は paradigm として
    機能しない (= shader 自体が Iris に書き換えられる)。 代わりに「描画前に backup、 描画
    後に portal 領域外を復元」 という java 側完結の paradigm に切替え
  - メリット: shader 改変なし、 Iris との互換性が高い、 実装が簡素
  - デメリット: GPU resource 1 framebuffer 分追加 (= main fb backup 用)、 portal 縁が
    階段状になる可能性 (= step2 で改善)
- 2026-04-28 v3 改訂 (= step1 (d) paradigm 修正 / **PortalBlockEntityRenderer depth マスク
  → main fb depth=1.0 clear**)
  - 動機: pre7/pre8 で「portal block 領域に portal world が描画されない」 症状を観測。
    調査結果、 portal world fragment depth (= 仮想カメラ視点) と main fb 既存 depth
    (= player camera 視点) は coordinate space が違うので LESS test の比較が意味を成さない
    ことが判明。 設計 doc v2 の「depth マスクで portal 平面より手前を discard」 は
    実装上機能しない
  - 帰結: portal world rendering 直前に main fb の depth 全体を 1.0 で clear する
    paradigm に変更。 portal world fragment は LESS test (fragment depth &lt; 1.0) で
    全通過、 portal world 内部の occlusion は depth write で維持される
  - 関連 API: `CommandEncoder.clearDepthTexture(GpuTexture, double)` (= MC 1.21.11
    blaze3d、 javap で confirm 済み)
  - `PortalBlockEntityRenderer.java` の改修は **不要** に (= 当初設計で大改修予定だった)
  - メリット: 実装が更に簡素 (= 1 line の API call)、 vanilla の portal block model が
    既に空 (`elements: []`) なので透明性も既に達成
  - デメリット: 全画面 depth clear なので portal 領域外も一旦 1.0 になるが、 step1 (c) の
    backup 復元で depth+color が戻るので問題なし
- 2026-04-28 v4 改訂 (= step1 (e) 追加 / **portal polygon depth mask** で polygon と AABB の
  隔たりに portal world が漏れる jagged edge を解消)
  - 動機: pre9 で「全画面 depth=1.0 clear」 paradigm を実装したところ、 ライさん検証
    `vis=8/8 restore: [restored:N]` で portal の polygon と AABB の隔たりに portal world が
    漏れて視認できる jagged edge が発生。 「portal の中だけに portal world が見える」 が
    K-δ paradigm の根本要件 (= 再帰描画 v0.10.0 の前提) のため、 polygon 単位でのマスクが必要
  - 帰結: depth clear の値を 1.0 → 0.0 に変更し、 portal の 4 corner を NDC で受け取る
    自作 shader + 自作 RenderPipeline で polygon 内のみ depth=1.0 を書き戻す paradigm に
    変更。 portal world rendering の LESS test は polygon 内のみ通過、 polygon 外は
    確実に discard される
  - 関連実装: `PortalPolygonMaskPipeline` (= depth write only, color write off, NO_DEPTH_TEST)、
    `portal_polygon_mask.{vsh,fsh}` (= NDC 直接受取、 z=1.0 出力、 uniform 無し)、
    `PortalRenderer.writePortalPolygonMask` (= portal 4 corner を player MVP で NDC 投影、
    BufferBuilder で 2 triangle/portal を emit、 1 RenderPass で描画)
  - 部分 visible portal (= corner が camera 平面を跨ぐ) は暫定で「全 portal が部分 visible
    なら全画面 quad を fallback」 の方針 (= step1 (c) の `computePortalScreenUnion` の
    visibleCorners < total → 全画面 portal 領域扱いと整合)。 step2 で proper な
    near-plane polygon clipping に置き換え
  - Iris 互換性: 自作 shader は uniform 無し、 自作 RenderPipeline は depth-only post-process
    系なので Iris の deferred shader 書換対象外。 Iris ON+pack でも同じ挙動になる想定
  - メリット: portal の中だけに portal world が見える状態が pixel 単位で成立 ⇒ K-δ paradigm
    完成 ⇒ v0.9.11 release 候補 ⇒ v0.10.0 再帰描画に進める
  - デメリット: 自作 shader (vsh+fsh) と自作 RenderPipeline が増える (= 設計シンプル性の
    若干の犠牲)
