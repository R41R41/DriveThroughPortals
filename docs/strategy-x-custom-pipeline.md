# 戦略 X — 自作 shader + 自作 RenderPipeline (Phase 5)

> 親ドキュメント: [`simplified-portal-renderer.md`](simplified-portal-renderer.md)

## 目的

v0.9.5 (戦略 Y) では vanilla の `RenderPipelines.SOLID_BLOCK` /
`RenderPipelines.CUTOUT_BLOCK` をそのまま使って portal target に block geometry
を描画できているが、これらは Sodium / Iris / shader pack 環境で **差し替え** や
**追加 pre-process** が走ることがある。具体的には:

- shader pack 有効時、Iris は `core/block` shader を独自版に差し替える。我々の
  portal target render pass は普通の framebuffer を読み書きするだけなので
  ほとんどのケースで動くが、Iris の post-process pipeline が「全 SOLID_BLOCK
  draw を 1 frame に 1 回ぶんしか前提していない」場合に追加発火を誤検出する
  可能性がある。
- Sodium はチャンク VBO 経路を独自実装するが、`RenderPipelines.SOLID_BLOCK`
  自体は触らないはず。とはいえバージョン差で予期せぬ介入が起きた経験あり。
- v0.9.0–v0.9.2 で `WorldRenderer.render()` を再呼出した時の Iris 内部 panic
  は、まさに「同じ shader/pipeline を 1 frame に 2 回流す」ことが原因だった。
  我々は WorldRenderer は呼ばないが、**同じ block pipeline を 2 回流すこと**
  自体は同じカテゴリのリスクを残す。

戦略 X はこれらを根絶するため、portal target 専用の **完全独立な shader +
完全独立な RenderPipeline** を作って vanilla の block pipeline には一切
触れない構成に切り替える。

## いつ着手するか

**急がない**。v0.9.5 の状態で:

- shader OFF（Iris "Internal" or shader pack 無効）環境では全機能正常
- shader ON 環境で portal 内が「水色一色」「外側が二重描画」などの破綻が
  実際に観測されたら着手

shader ON で動かないのは現状想定内であり、ライさんの優先度に応じて Phase 5
を発火する。

## 設計概要

### 1. シェーダー (`assets/renderingportalmod/shaders/core/portal_world.{vsh,fsh}`)

vanilla `core/block.{vsh,fsh}` を**コピーして名前空間を変える**ところから始める。
やる予定の差分は最小限:

| 項目 | vanilla `core/block` | `portal_world` |
|---|---|---|
| vertex format | `POSITION_COLOR_TEXTURE_LIGHT_NORMAL` | 同じ（流用） |
| 入力 attribute 名 | `Position`, `Color`, `UV0`, `UV2`, `Normal` | 同じ |
| sampler | `Sampler0` (block atlas), `Sampler2` (lightmap) | 同じ |
| uniform | `DynamicTransforms`, `Projection`, `Fog` | 同じ |
| alpha discard | `SOLID_BLOCK` は無し / `CUTOUT_BLOCK` は ≒ 0.1 | 同じ式を踏襲 |
| 雲・霧・天候 | あり | **fog 計算は残す**（portal 越しの遠景に必要） |

**最初は vanilla とほぼ同じ shader にして** 「vanilla を抜けて自作に
置き換えただけ」の状態を作る。挙動が合っていれば差は無いことが確認できる。
そのあとで必要に応じて lighting や fog の式をいじる。

### 2. パイプライン構成 (2 本)

```java
// SimplePortalPipeline (戦略 X 版)
private static final RenderPipeline SOLID = RenderPipeline.builder(
        TRANSFORMS_PROJECTION_FOG_SNIPPET, BLOCK_SNIPPET)
    .withLocation(Identifier.of("renderingportalmod", "pipeline/portal_solid"))
    .withVertexShader("renderingportalmod:core/portal_world")
    .withFragmentShader("renderingportalmod:core/portal_world")
    .withSampler("Sampler0")
    .withSampler("Sampler2")
    .withVertexFormat(VertexFormats.POSITION_COLOR_TEXTURE_LIGHT_NORMAL,
                      VertexFormat.DrawMode.QUADS)
    .build();

private static final RenderPipeline CUTOUT = RenderPipeline.builder(
        TRANSFORMS_PROJECTION_FOG_SNIPPET, BLOCK_SNIPPET)
    .withLocation(Identifier.of("renderingportalmod", "pipeline/portal_cutout"))
    // ... SOLID と同じ shader だが alpha discard 用の `#define ALPHA_CUTOFF 0.1`
    //     を fragment 側で有効化したい場合は別の fragment shader resource を指定
    .withVertexShader("renderingportalmod:core/portal_world")
    .withFragmentShader("renderingportalmod:core/portal_world_cutout")
    .build();
```

要点:

- 同じ `BLOCK_SNIPPET` snippet を使えば、uniform / sampler の slot 名は
  `RenderPipelines.SOLID_BLOCK` と完全に同じになる。**`bindTexture` /
  `setUniform` の呼び出しは戦略 Y と全く同じコードのまま使える。**
- `withVertexShader` / `withFragmentShader` の identifier を
  `renderingportalmod:core/portal_world` にすれば、Iris は自分の差し替え
  対象 (`minecraft:core/block`) と異なる identifier を見るので **介入しない**。
  これが戦略 X の本質。
- alpha discard は fragment shader 内で `if (color.a < 0.1) discard;` を
  入れるか、cutout 用に別 fragment shader を作る。戦略 Y と挙動を揃えるなら
  CUTOUT_BLOCK の閾値 (= 0.1) に合わせる。

### 3. snippet と uniform 名の互換

`SOLID_BLOCK` と `CUTOUT_BLOCK` で動いていることから、`BLOCK_SNIPPET` 系の
snippet を使う限り uniform / sampler の slot 名は固定:

- `Sampler0` (block atlas)
- `Sampler2` (lightmap)
- uniform block `DynamicTransforms` (model-view + color modulator + offset + texture matrix)
- uniform block `Projection`
- uniform block `Fog`

戦略 X の自作 pipeline でもこれらを宣言する snippet をそのまま流用すれば、
`SimplePortalWorldRenderer.drawLayerPass` のコードは無変更で動く。

## 移行ステップ（破綻を最小化）

各ステップで実機検証を挟む。1 ステップずつ進める。

### Phase 5.1: shader resource の追加

1. `src/client/resources/assets/renderingportalmod/shaders/core/portal_world.vsh`
   を vanilla `block.vsh` のコピーで作る
2. `portal_world.fsh` を vanilla `block.fsh` のコピーで作る
3. cutout 用に `portal_world_cutout.fsh` を作る（fragment 末尾で
   `if (fragColor.a < 0.1) discard;` を強制）
4. shader 自体はまだ pipeline に紐付けない。リソースが reload で読めるか
   `gameRenderer.getShaderProgram` 等でロード確認

### Phase 5.2: 自作 RenderPipeline 定義

1. `SimplePortalPipeline` に `SOLID_X` / `CUTOUT_X` という新 static field を
   `RenderPipeline.builder()` で組み立てる
2. ただし `solid()` / `cutout()` 既存メソッドは **vanilla 経路のまま** にして、
   切替は flag (`USE_STRATEGY_X = false`) で制御
3. 自作 pipeline がロードに成功するか単体検証（`PortalDebugOverlay` に
   `pipeline:` 行を追加して identifier を表示）

### Phase 5.3: SOLID 切替

1. `USE_STRATEGY_X = true` で SOLID pass のみ自作 pipeline に切替
2. 実機で v0.9.5 と同じ portal 内描画になることを確認
3. shader pack ON で portal 内が壊れていないことを確認

### Phase 5.4: CUTOUT 切替

1. CUTOUT pass も自作 pipeline に切替
2. 葉/花の cutout 透明バグが再発しないか確認（戦略 X の alpha discard が
   SOLID_BLOCK 経路と同じ閾値で動くか）
3. shader pack ON で cutout も含めて全描画されるか確認

### Phase 5.5: vanilla 経路の削除（任意）

1. すべて自作経路で安定したら、`SimplePortalPipeline.solid()` /
   `cutout()` を自作 pipeline 直返しに変える
2. `RenderPipelines.SOLID_BLOCK` / `CUTOUT_BLOCK` への参照を削除
3. `USE_STRATEGY_X` flag も削除

ここまで来れば「Sodium/Iris の差し替え対象 identifier に一切触らない renderer」
が完成し、shader pack ON でも portal 内が破綻しないはず。

## 既知の論点・課題

### A) shader pack の **terrain** lighting effect

shader pack は `core/block` だけでなく `gbuffers_terrain` 系で AO や lighting
を上書きする。我々の portal 描画はこれらを使わないので、portal 内の見た目は
**vanilla 風（shader pack OFF 時とほぼ同じ）** になる。これは仕様であり、
完璧に shader pack の見た目を継承したい場合は別の設計が必要（→ Phase 6 以降）。

### B) DynamicUniforms の per-pass write

戦略 Y の現実装では `uniforms.write(...)` で取った `GpuBufferSlice` を
SOLID と CUTOUT の 2 pass で**共有**している。問題なく動いているように見える
が、ringbuffer 実装のため将来の vanilla 改変で壊れる可能性ゼロでない。
戦略 X 移行のついでに **pass ごとに `uniforms.write` を呼ぶ**形に整える方が
安全。

### C) Vertex format の名称固定

`POSITION_COLOR_TEXTURE_LIGHT_NORMAL` を流用するなら、`#version` 行 と
`in vec3 Position; in vec4 Color; in vec2 UV0; in ivec2 UV2; in vec3 Normal;`
の名前を**完全一致**で書く。1 文字違っても link に失敗する。

### D) cutout 閾値

vanilla `RenderPipelines.CUTOUT_BLOCK` は 0.1 だが、自作 shader 内で
`if (a < 0.1)` だけだと grass top 等で粒立ちが目立つことがある。Mipmap level
を考慮した閾値（vanilla `cutout_mipped` の挙動）が必要なら fragment 内で
`textureLod` の dx/dy ベースで補正する。

### E) Iris に「自作 shader を改変させない」設定

Iris は `assets/<modid>/shaders/core/` を一般には触らないが、明示的に opt-out
したい場合は Iris の `iris.toml` 等で `<modid>` を exclude するオプションを
設定するか、shader pack 側の `block.properties` で除外する。**通常は何もしなくても自動的に介入されない**。

## 完了基準

- [ ] shader pack ON 環境で portal 内が「水色一色」にならず block が描画される
- [ ] portal 外の景色が「二重描画」っぽい違和感を出さない
- [ ] cutout block の透明部分がきちんと抜ける
- [ ] 30 fps 以上を維持（戦略 Y と同等）

ここまで満たせば戦略 X 完成、Phase 5 終了。Phase 6 (entity / 再帰) に進む。
