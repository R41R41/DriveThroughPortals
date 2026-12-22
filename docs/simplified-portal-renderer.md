# Simplified Portal World Renderer — 設計メモ

## 背景：なぜ vanilla 再呼出しを諦めたか

v0.9.0–v0.9.2 では `RenderSystem.outputColorTextureOverride` に portal 用の
`GpuTextureView` を差し込み、`WorldRenderer.render()` を END_MAIN 内で再呼出する
「Daniel Ilett 方式」を採用していた。

しかし v0.9.2 をデプロイした初フレームで、`class_9976.method_62318`
（= `WeatherRenderer.renderPieces`、雨/雪/雹の piece 描画）が **`Index 1031 out of bounds for length 1024`**
で死んだ。Iris の `wrapMethod$bff000$iris$disableWeather` も間に挟まっており、
他にも以下の panic ログが連鎖した:

- `Missing program minecraft:pipeline/panorama in override list. This is likely an Iris bug!!!`
- `Missing program minecraft:blur/0..5 in override list.`
- `Missing program minecraft:pipeline/gui_textured / gui / gui_text in override list.`

つまり Mojang/Sodium/Iris/shader pack のあらゆる内部キャッシュが
**「1 フレームに `WorldRenderer.render` が 1 回だけ呼ばれる」前提**で書かれており、
2 回目の呼び出しでは

1. 固定長 1024 の Weather piece バッファが overflow する（**今回観測**）
2. Sodium の chunk render list がリセット前に再消費される
3. Iris の post-process program override list が破綻する
4. shader pack の uniform / SSBO state が二重発火する

これらは workaround で塞いでも別の場所が死ぬモグラ叩きになる。**設計を変える**。

## 新方針：vanilla とは独立した simplified renderer

vanilla の `WorldRenderer` は一切呼ばない。代わりに **portal target にだけ描く専用の
小さな world renderer を自作**する。本来の vanilla render は通常通り 1 フレームに
1 回だけ走るので、Sodium/Iris/shader pack の前提は保たれる。

### 描画スコープ（V1）

- **静的 block geometry**：cutout / translucent / solid の各 RenderLayer を 1 パスで
- **lightmap サンプリング**：vanilla の `LightmapTextureManager` の texture binding を流用
- **単色 sky**：`Vec3d` で fog color に近い色をクリア。雲・太陽・月・天気はナシ

### V1 で諦めるもの

- entity（player を含む）
- particle
- weather（雨/雪/雹）
- block entity の動的描画（PortalBlockEntity 自体も含む）
- post-process / shader pack 連携（Iris は portal ターゲットには影響しない）
- sky 詳細

これでも「portal の向こうに見える地形と建物」は表示できる。entity は v2 で。

### V2 以降

- entity 描画（`EntityRenderDispatcher` を呼ぶ。1 frame に N 回呼んでも壊れにくいはず。要検証）
- 再帰（portal の中にもう 1 つ portal が見える場合、target を再帰的に描画）
- sky の天気・雲

## アーキテクチャ

```
END_MAIN callback                                             (vanilla render 完了直後)
  ├─ for each linked portal:
  │    ├─ build virtual camera  (PortalCamera)
  │    ├─ ensure portal target  (PortalRenderTarget)
  │    └─ SimplePortalWorldRenderer.render(target, camera)
  │         ├─ bind portal target framebuffer (custom framebuffer)
  │         ├─ clear (sky color, depth=1.0)
  │         ├─ collect visible chunks  (SimplePortalChunkScanner)
  │         ├─ batch block quads       (SimplePortalChunkBatcher)
  │         ├─ flush batches with custom RenderPipeline
  │         └─ unbind framebuffer
  └─ portal quad に target を貼って表示  (PortalQuadRenderer)
```

vanilla の global state（`outputColorTextureOverride` 等）には**触らない**。
独自の framebuffer + 独自の VAO + 独自の RenderPipeline で完結させる。

## クラス構成（V1 の雛形）

| ファイル | 役割 |
| --- | --- |
| `simple/SimplePortalWorldRenderer.java` | エントリーポイント。1 portal を 1 target に描画 |
| `simple/SimplePortalChunkScanner.java` | virtual camera 周辺 N チャンクの BlockPos 列挙 |
| `simple/SimplePortalChunkBatcher.java` | block を BakedModel から quad 化して batch buffer に積む |
| `simple/SimplePortalPipeline.java` | 専用 RenderPipeline + シェーダー（pos / uv / light / normal） |
| `simple/SimplePortalShaders.java` | `assets/.../shaders/portal_world.{vsh,fsh}` ロード |

## OpenGL state 保護方針

- 描画前後で push/pop する state：
  - bound framebuffer
  - viewport
  - depth test / write enable
  - cull face
  - blend func
  - active texture unit / bound textures
- vanilla の `RenderSystem` 状態は**読まない・書かない**
- 自前 GpuTexture / GpuTextureView は AutoCloseable で確実に open/close

## パフォーマンス予算（目安）

- 16 chunk render distance のうち、portal の cone 内に入る ~32–64 chunks のみ描画
- chunk 単位で BakedQuad を cache（key: chunkPos + state hash）
- 各 portal は 1 frame に 1 回だけ描画。複数 portal は逐次（同期）

## 状態遷移

```
v0.9.3               : recursive vanilla render を OFF。クラッシュ止め。HUD は targets/captured 表示維持
v0.9.4               : SimplePortalWorldRenderer の skeleton + 単色 clear のみ           [達成]
v0.9.5-pre1          : 上下 2 段塗り (sky/ground) + portal quad 経路の z-fight 解消        [達成]
v0.9.5-pre2          : 戦略 Y solid layer 描画。SOLID_BLOCK pipeline 借用                  [達成]
v0.9.5-pre5          : lightmap GpuSampler を SamplerCache から取得して描画安定          [達成]
v0.9.5-pre6          : 上下反転 fix (UV)、cutout 一時除外で SOLID layer のみ描画         [達成]
v0.9.5-pre7          : SOLID + CUTOUT を 1 pass / SOLID_BLOCK pipeline で混在描画        [達成]
v0.9.5-pre8          : multi-pass 化トライ。BlockRenderLayer.X.getPipeline() を採用      [失敗: 描画ゼロ]
v0.9.5-pre9          : clearColor を 1 pass 目に inline。それでも描画ゼロ                [失敗: 同上]
v0.9.5-pre10         : pipeline を SOLID_BLOCK 1 本に戻して 2 pass 切り分け              [SOLID layer 復活]
v0.9.5               : pre11 = 戦略 Y multi-pass 完成。SOLID_BLOCK + CUTOUT_BLOCK 2 pass [達成]
v0.9.6-pre1          : sky clear color を EnvironmentAttributes.SKY_COLOR_VISUAL で動的取得
                       (時間帯・天候・biome を反映。HUD に sky:#AARRGGBB を表示)        [達成]
v0.9.6-pre2          : sky gradient (天頂↔地平線) を 16-band segmented clear で描画。
                       FOG_COLOR_VISUAL を地平線色として取得し、pitch 反映で水平線が
                       portal 内で動く。HUD に horizon:#AARRGGBB を追加               [達成: ただし
                       16 段の段差が目視で見える / 描画半径不足で水平線が形成されない問題]
v0.9.6-pre2.1        : RADIUS 6→32 (球体カット + 仮想カメラ前方 cone frustum culling
                       で走査量爆発を抑制)。SKY_GRADIENT_BANDS 16→48 で段差緩和。
                       HUD に scanned/cull(F/S) を追加                                 [達成]
v0.9.6-pre3          : 雲 [SKIP - 戦略 X v0.9.10 で書き直す方が綺麗にまとまる]
v0.9.6-pre4-a        : 太陽を portal target に描画。POSITION_TEX_COLOR_CELESTIAL pipeline
                       を借用し、Atlases.CELESTIALS から sun sprite を取り、
                       30×30 quad を 100m 先の天球上に配置。skyAngle は getTimeOfDay 経由
                       vanilla 公式 (a4-a.4 で sun rendering 安定)。
                       a4-a.6/.7 で teleport→window モデル化と表裏 UV flip 入れ替え。 [達成]
v0.9.6-pre4-a.8      : screen-space UV mapping を導入。portal A の 4 vertex を player の
                       view×projection で投影 → NDC → 0..1 UV → portal target を screen
                       space で sampling。これで window モデルの「player が動くと portal の
                       中身も視差付きで動く」距離感が出る。Immersive Portals と同等の手法。 [達成: ただし
                       表側 quad (depth=0.501) と裏側 quad (depth=0.499) が両方
                       screen-space で同じ UV を持ち、二重描画ジャギーが出る問題発覚]
v0.9.6-pre4-a.9      : camera が portal の表/裏どちらにいるかを CameraRenderState.pos と
                       BlockEntityRenderState.pos から判定し、camera 側の quad のみ描画。
                       裏面側からは vanilla の linked portal block (紫) が見える。
                       マルチプレイでは各クライアントが自分視点で描画するので、他プレイヤー
                       が反対側にいても影響しない。                                      [達成: ジャギー消失。
                       ただし近距離・斜め視点で「山型シェブロン」「水平線が portal 中央に
                       追従する」歪み発覚]
v0.9.6-pre4-a.10     : portal 表面を SUBDIVISIONS_PER_BLOCK=4 で tessellate (3x3 portal で
                       12x12 = 144 sub-quad)。GPU の perspective-correct interpolation は
                       「world space で affine な attribute」を前提とするため、screen NDC を
                       直接 4 vertex に渡すと中間 fragment の UV が歪む。sub-quad を細かく
                       することで sub-quad 内の非線形性を無視可能にし、近接視点でも
                       window 距離感が保たれる。                                          [達成: ライさん
                       「割と完璧な描画」確認]
v0.9.6-pre4-b        : 月 + 月相 (8 phase) を描画。1.21.11 では位相ごとに個別 PNG
                       (celestial/moon/{new_moon,...,waning_crescent}.png) で celestials
                       atlas に取り込まれる (sprite ID = "moon/<phase>")。
                       EnvironmentAttributes.MOON_PHASE_VISUAL で仮想カメラ位置の MoonPhase
                       を取得し、MoonPhase.asString() を sprite ID 末尾に使う。
                       初版は quad y を -100 (天球反対側) に置く方式で実装したが、
                       quad 法線が反転 → POSITION_TEX_COLOR_CELESTIAL pipeline の
                       back-face cull で完全に消える問題発覚 (HUD は ok だが画面に
                       何も出ない)。                                                       [実装したが見えない]
v0.9.6-pre4-b.1      : vanilla SkyRendering.renderMoon を decompile して再現。
                       月も translate(0, +MOON_DISTANCE, 0) で太陽と同じ向きに置き、
                       rotateX を skyAngle*2π + π にすることで天球の真反対に配置。
                       これで quad 法線方向が常に太陽と同じ -Y 向きになり、camera
                       から見て front face → cull されず描画される。
                       20×20 m quad (vanilla 互換)。HUD に moon: ok/FAIL p=<phase> 行追加。
                                                                                          [達成: ライさん
                                                                                          月確認]
v0.9.6-pre4-b.2      : 月の UV 配置を vanilla createMoonPhases に合わせる。
                       sun の UV は (minU,minV)→(maxU,maxV) だが、moon は U/V 両方
                       反転して (maxU,maxV)→(minU,minV) で並べる。これは renderCelestialBodies
                       で sun の rotateX(sunAngle) と moon の rotateX(moonAngle = sunAngle + π)
                       が 180° 違うため、月の sprite を vanilla 同様 180° 回転させないと
                       月相の欠け方が左右上下逆になる。pre4-b.1 ではこれを忘れていた。
                                                                                          [達成: ライさん
                                                                                          月相確認]
v0.9.6-pre5          : 星空を portal target に描画。
                       vanilla SkyRendering.createStars と同じ Random.create(10842L) seed・
                       1500 個の POSITION-only quad を 100m 球面上に配置、初回のみ
                       PortalCelestialRenderer.createStars で生成して GPU buffer cache。
                       描画は POSITION_STARS pipeline で、starBrightness を ColorModulator
                       (Vector4f(b,b,b,b)) に流して半透明合成 → 真昼=不可視, 夕方→深夜で
                       ゆっくりフェードイン。STAR_BRIGHTNESS_VISUAL / STAR_ANGLE_VISUAL を
                       仮想カメラ位置で評価。HUD に stars: ok/FAIL b=<brightness> 行追加。
                                                                                          [達成: ライさん
                                                                                          星空確認]
v0.9.6               : 確定リリース。 portal 越しに sky 全体（gradient + 太陽 +
                       月相 + 星空）が見える。 雲は省略（戦略 X v0.9.10 で書き直す）。
                                                                                          [リリース]
v0.9.7-pre1          : entity 描画 foundation。
                       WorldRendererAccessor で vanilla の worldRenderState
                       (= 同 frame の entityRenderStates) と entityRenderDispatcher
                       (RenderDispatcher) を借用。 PortalEntityRenderer は:
                         (a) RenderSystem.outputColorTextureOverride / depth を
                             portal target に切り替え (vanilla RenderLayer.draw が
                             override を見るので、 pipeline を fork せずに portal
                             target に書き込まれる)。
                         (b) modelView stack を仮想カメラ用に rotateX(pitch) →
                             rotateY(yaw+180) の chain で setup。
                         (c) entityRenderStates を iterate して
                             EntityRenderManager.render(state, virtualCamState,
                             dx, dy, dz, matrices, dispatcher.getQueue()) で submit。
                             dx/dy/dz は entity.pos - virtualCamera.pos。
                         (d) dispatcher.render() で queue を flush。
                         (e) immediate.draw() で全 RenderLayer を flush。
                         (f) override / matrix を pop して後始末。
                       同 frame で vanilla の entity render はまだ呼ばれていない
                       （portal は terrain pass 中に実行される）ので、 queue / immediate
                       buffers は空。 borrow しても vanilla 後続と干渉しない。
                       HUD に entities: ok n=<count> 行追加。
                                                                                          [達成: ライさん
                                                                                          mob/player 確認、
                                                                                          ただし angle/dist
                                                                                          で消える指摘あり]
v0.9.7-pre1.1        : ライさんの「角度・距離で消える」フィードバック対応。
                       worldRenderState.entityRenderStates の borrow を廃止し、
                       自前で world.getEntities() を iterate して仮想カメラから半径
                       ENTITY_RENDER_DIST=64 block 以内の entity を全部 render する。
                       同じ frame で vanilla も getAndUpdateRenderState を呼んでいるが、
                       同じ tickProgress なら結果は同じなので副作用なし。
                       自分自身（cameraEntity / player）は除外（pre6 で対応）。
                       HUD は 22 行 → 12 行に圧縮（「UI の高さがもう限界」対応）：
                       portals/blocks/scan/cull/sky-horizon/sun-moon を同行に統合。
                       entities 行は n=<submitted>/<scanned> 表示に拡張。
                                                                                          [実装済 / 検証待ち]
v0.9.7-pre2          : 単一 mob (zombie 等) を仮想カメラから描画して動作確認。
                                                                                          [skip:
                                                                                          pre1.1 で
                                                                                          pig/落ちアイテム
                                                                                          確認済み]
v0.9.7-pre3          : entity の cone-based frustum culling。
                       SimplePortalChunkBatcher と同じパターン:
                       仮想カメラ forward と (entity - cameraPos) を正規化した
                       dot product が FRUSTUM_DOT_THRESHOLD (-0.3 ≈ 252°) より
                       小さい entity を「視野後方」として skip。 近接 entity
                       (CONE_NEAR_RADIUS = 4 block 以内) は FOV 端で切れないよう
                       常に render する。 厳密な vanilla Frustum よりは緩いが、
                       Minecraft FOV 70° に対して十分な余白がある。
                       HUD の entities 行に cull D/F=<dist>/<frust> を追加表示。
                                                                                          [達成: ライさん
                                                                                          落ちアイテム/projectile
                                                                                          確認、 nameplate
                                                                                          見えない指摘あり]
v0.9.7-pre4          : nameplate を仮想カメラ基準で表示する。
                       原因: vanilla EntityRenderer.getAndUpdateRenderState は
                       state.squaredDistanceToCamera < 4096 (本世界 camera から
                       64 block 以内) の entity だけ state.displayName をセットする。
                       portal 越しに見えるが本世界 camera から離れた entity は
                       displayName=null のため LabelCommandRenderer に submit されない。
                       対策: portal の submit 直前に仮想カメラ距離 dSq で再判定し、
                       entity.shouldRenderName() || entity.hasCustomName() なら
                       state.displayName / state.nameLabelPos / squaredDistanceToCamera
                       を override → manager.render → finally で元に戻す。
                       dispatcher.render() で queue が clear() されるため
                       vanilla 本世界 render に持ち越されない（同 frame の vanilla
                       entity render の挙動は維持される）。
                       ※ ポーション effect particles は particle system 経由で
                          描画されるため、 entity render layer override では
                          扱えない。 v0.9.8 (天候) で雨/雪/particle と一緒に対応。
                                                                                          [達成: ライさん
                                                                                          名札つき mob 確認]
v0.9.7-pre6          : 自分自身が portal 越しに映る。
                       原因: pre1 から self（cameraEntity / player）を skip していた。
                       vanilla WorldRenderer.shouldRenderEntity は first-person view で
                       self を skip するが、 これは vanilla の本世界 render path 限定。
                       portal は EntityRenderManager.render を直接呼ぶので、
                       self の skip を loop で外すだけで第三者視点の player モデルが
                       portal 越しに描画される。
                       追加対応: self は frustum cull 対象外（portal の正面に立つ
                       普通の使い方で self は仮想カメラの forward と反対側に来るため、
                       cone cull で誤って外されるのを防ぐ）。 distance cull は適用。
                       vanilla 本世界 render は dispatcher.queue.clear() で隔離される
                       ので double-render しない。
                       ※ self の nameplate (= 自分の名前) は vanilla の hasLabel で
                          抑止される想定だったが portal 越しには表示される（hasLabel が
                          dispatcher.targetedEntity 比較依存で、 portal の仮想視点では
                          targetedEntity 判定が外れるため）。 ライさん「問題ない」と判断。
                                                                                          [達成: ライさん
                                                                                          self/防具/持ち物
                                                                                          全項目 ok]
v0.9.7               : full entity リリース確定。
                       portal 越しに player（自分含む）/ mob / 落ちアイテム / projectile
                       が全角度・全距離で正しく描画され、 nameplate も仮想カメラ基準で
                       正しく出る。 cone-based frustum culling で性能も妥当。
                                                                                          [リリース]
v0.9.8               : portal 越しに雨/雪 + particle (ポーション effect 含む)
                                                                                          [skip:
                                                                                          ライ判断
                                                                                          v0.9.10 を優先]
v0.9.9               : translucent layer (水・氷) 追加 (任意)
                       → 旧 v0.9.6 のスコープ。sky 完成後に再評価
                                                                                          [skip:
                                                                                          ライ判断
                                                                                          v0.9.10 を優先]
v0.9.10 (戦略 X)     : 自作 shader + 自作 RenderPipeline へ置換 (Sodium/Iris 完全独立)
                       → 詳細は [`strategy-x-custom-pipeline.md`](strategy-x-custom-pipeline.md)
  pre1               : Phase 5.1 + 5.2:
                       (5.1) shader resource 追加 ―
                             assets/renderingportalmod/shaders/core/portal_world.{vsh,fsh}
                             を vanilla core/block.{vsh,fsh} の完全コピーで作成。
                             #ifdef ALPHA_CUTOUT 分岐は vanilla と同じ仕組みで
                             SOLID/CUTOUT pipeline 側の withShaderDefine から制御。
                       (5.2) 自作 RenderPipeline 定義 ―
                             SimplePortalPipeline に SOLID_X / CUTOUT_X を
                             RenderPipeline.builder() で組み立て、
                             RenderPipelines.register() でグローバルに登録。
                             vanilla snippet (FOG_AND_SAMPLERS_SNIPPET +
                             TRANSFORMS_AND_PROJECTION_SNIPPET) を借用するので
                             uniform/sampler の slot 名は SOLID_BLOCK / CUTOUT_BLOCK と
                             完全互換、 自前 bindTexture/setUniform はそのまま流用可能。
                             USE_STRATEGY_X = false 固定で描画には未使用。
                             ShaderLoader.apply はリソース reload 時に
                             RenderPipelines.getAll() を iterate して shader を
                             precompile するので、 起動して落ちなければ
                             portal_world.{vsh,fsh} の compile + link が成功している。
                             HUD に "pipe: solid=Y cutout=Y X-regd=ok" 行を追加。
                                                                                          [達成]
  pre2 (現在)        : Phase 5.3: SOLID のみ自作 pipeline 切替。
                       USE_STRATEGY_X_SOLID = true / USE_STRATEGY_X_CUTOUT = false。
                       SOLID layer (土・石・板・建材・木の幹 等の不透明 block) が
                       renderingportalmod:pipeline/portal_solid 経由で描画される。
                       CUTOUT layer (草・葉・花・grass overlay 等) は引き続き
                       vanilla minecraft:pipeline/cutout_block で描画。
                       shader が vanilla core/block.{vsh,fsh} の完全コピーなので
                       視覚的差異は出ないはず。 SOLID/CUTOUT を個別切替することで、
                       万一 regression が出てもどちらの pipeline が原因か切り分け可能。
                       HUD 行は "pipe: solid=X cutout=Y X-regd=ok" に変化。
                                                                                          [実装済 / 検証待ち]
  pre3               : Iris 互換 (戦略 Y-Iris): IrisCompatHelper 新設し、
                       SimplePortalWorldRenderer.render() を try-finally で
                       IrisCompatHelper.setIsMainBound(false/true) に囲む。
                       Iris の IrisRenderingPipeline.shouldOverrideShaders()
                         return isRenderingWorld && isMainBound;
                       が false を返すようになり、 portal pass 中の draw が vanilla
                       経路（RenderSystem.outputColorTextureOverride で redirect 済
                       の portal target）に流れる。 これにより Iris ON + shader pack
                       環境で起きていた main 世界の二重描画 + portal 外に自分のスキン
                       が見えるバグを解消。 Iris OFF 環境では reflection で Iris
                       クラス検出に失敗し no-op になるので regression なし。
                       新規 file: client/compat/IrisCompatHelper.java
                       HUD 行追加: "iris: ON+pack / ON-no-pack / off"
                                                                                          [達成]
v0.9.10 (現在)       : pre3 を release。
                       残課題 (色味差): shader pack ON 時に portal 内外で色味が違う。
                       portal 内は vanilla 経路なので shader pack のトーンマッピング/
                       atmospheric が効かず、 portal 外と並べると判別できる。 この
                       課題は v0.9.11 (feature/iris-portal-integration ブランチ) で
                       portal target にも shader pack を効かせる大改修で解決予定。
                       pre4-a (debug variant) は仮説検証のみで release せず。 結果:
                       portal 内が「薄い紺色」 = portal block 表面の Iris shader
                       override (shader pack の lightmap / atmospheric 固定被さり)
                       が portal target sample 結果を薄めている。 距離非依存。
                                                                                          [リリース]
v0.10.0              : 再帰描画 (portal 越しに portal が見える)
                       → K-δ paradigm 完成 (= v0.9.11) 後に着手

別ブランチ                 : feature/main-fb-portal-rendering (v0.9.11)
                             K-δ paradigm = 「main framebuffer に直接 portal world を
                             描画 + portal block を depth マスクとして使い、
                             fragment shader の clipping plane で portal 領域だけに
                             portal world を限定する」 paradigm への大改修。
                             結果として Iris の post-process (= color tone, fog tint,
                             bloom, tonemap) が portal 内外で同一に適用され、
                             atmospheric が seamless に揃う。
                             Immersive Portals の IrisCompatibilityPortalRenderer 相当
                             の paradigm。 詳細設計は
                             [`iris-integration-design.md`](iris-integration-design.md)
                             参照。

                             既知制約 (K-δ paradigm の限界、 IP も同じ):
                             - shader pack の advanced lighting (= 影/PBR/godrays/
                               SSAO/water reflection) は player camera 用の uniform
                               で計算されるため、 portal 内では歪む。
                             - これを直すには K-ε (= 各 logical viewpoint 用に shader
                               pack uniform を切替) が必要。 Iris 本体への PR を伴う
                               将来 path。
                             - IP も「BSL/Complementary works mostly fine」 までしか
                               到達していない (= 現状の到達可能ライン)。
                             - TAA / Motion Blur は portal 内で破綻するので shader pack
                               側で OFF 推奨 (IP も同じ)。

                             移行による paradigm 変化:
                             | 項目 | v0.9.10 (RTT)         | v0.9.11 (K-δ)         |
                             |---|---|---|
                             | portal world 描画先 | 専用 portal target | main framebuffer |
                             | portal quad の役割 | target texture を screen-space で sample | depth マスクで領域定義 |
                             | Iris post-process | portal target には届かない | main fb 経由で全体に効く |
                             | shader pack atmospheric | portal 内外で違う | 同一 |
                             | shader pack の advanced lighting | 効かない | portal 内では歪む (未対応) |

                             Steps:
                               K-δ-step1 : paradigm pivot 実装
                                            (a) SimplePortalWorldRenderer.render() から
                                                RenderSystem.outputColorTextureOverride
                                                を外し、 main fb に直接描画
                                            (b) SOLID_X / CUTOUT_X の fragment shader に
                                                clipping plane uniform を追加 (portal 平面
                                                より手前の fragment を discard)
                                            (c) PortalBlockEntityRenderer に「depth だけ
                                                書く」 モードを追加 (portal block 表面の
                                                位置に portal 平面の depth を main fb に
                                                登録)
                                            (d) IrisCompatHelper.setIsMainBound の扱いを
                                                再評価 (main fb 描画では override がむしろ
                                                必要かも) → 検証                          [pending]
                               K-δ-step2 : portal 縁の品質調整 (clipping 精度、 depth bias、
                                            mirror face culling 状態の調整)               [pending]
                               release   : v0.9.11 確定 (= atmospheric が揃う検証)        [pending]

                             完成後 main にマージ → v0.10.0 (再帰描画) を K-δ 上に積む。

将来 (v0.11.x+)       : K-ε = Iris の各種 uniform を portal の仮想カメラ用に切り替えて、
                       shader pack の影/PBR/godrays/SSAO/water reflection も portal 内
                       で正しく適用する。 Iris 本体への PR が必要。 任意 path。
```

### v0.9.5 で確定したこと

- `RenderPipelines.SOLID_BLOCK` / `RenderPipelines.CUTOUT_BLOCK` を **そのまま** 使えば、
  自前 `setUniform("DynamicTransforms"/"Projection"/"Fog")` /
  `bindTexture("Sampler0"/"Sampler2")` で描画可能。
- ただし **`BlockRenderLayer.X.getPipeline()` 経由の pipeline は使えない**。
  これは内部で `SOLID_TERRAIN` / `CUTOUT_TERRAIN` を返しており、terrain (chunk batcher)
  用に vertex format / uniform 構成が `*_BLOCK` と異なる。slot 名が一致せず、
  draw コマンドは流れるが framebuffer に何も書かれない（pre8/pre9 で観測）。
  自前 bind から触るなら `RenderPipelines.*_BLOCK` を直接指す。
- multi-pass 構造（SOLID → CUTOUT 同 framebuffer）は機能する。各 pass の
  `RenderPass#close()` で commit され、後続 pass は depth を保持して上書きできる。
  `clearColor` は最初の pass の `createRenderPass` 引数で渡すと安全。
- `encoder.clearColorAndDepthTextures` で先に clear → 後続 pass を `OptionalInt.empty()`
  で「load existing」させる方式は、動くケースもあるが安全側の使い方ではない。
  vanilla 流に「最初の pass で clear、後続は empty」の方が確実。

## 戦略 Y / X の使い分け

| | 戦略 Y (v0.9.5)             | 戦略 X (v0.9.8+)              |
|---|-----------------------------|-------------------------------|
| shader              | vanilla `core/block` 流用   | 自作 `portal_world.{vsh,fsh}` |
| RenderPipeline      | vanilla `RenderPipelines.SOLID_BLOCK` / `CUTOUT_BLOCK` | 自作 `SimplePortalPipeline` |
| VertexFormat        | vanilla `POSITION_COLOR_TEXTURE_LIGHT_NORMAL` | 同上 (流用) |
| uniform (Projection / Fog) | vanilla の global slice を read-only で借用 | 自作 UBO で完結 |
| Sodium/Iris の影響     | shader 差し替えがあれば多少受ける | **完全ゼロ** |
| 実装コスト             | 小（shader 不要）           | 中〜大（shader + 検証）       |

戦略 Y を経由してから X に進化するのは、shader 自作 + 配線同時デバッグだと
原因切り分けが難しいため。Y で「ジオメトリ + uniform + texture binding は正しい」
ことを確認してから shader だけ自作に置き換えれば、X 版で問題が出ても shader 起因と特定できる。

→ 戦略 X の具体的な設計と移行計画は [`strategy-x-custom-pipeline.md`](strategy-x-custom-pipeline.md) 参照。

