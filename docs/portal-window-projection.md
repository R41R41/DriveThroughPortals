# Portal Window Projection — 「窓」 として正しく見せるための投影設計書

## 1. 問題提起 (ライさん 2026-04-29)

> プレイヤー視点からのポータルを窓とした描画の計算方法が違う気がします。
> ポータル目の前の正面に立っているときはほぼ完ぺきなのですが、
> ポータルから離れたところから見たり、 斜めから見たりすると、
> 期待している見え方とは違っていそうです。

つまり:
- **正面ケース** (= main camera が portal A の法線上、 視線も portal A 法線と平行): ほぼ完璧
- **斜めケース / 離隔ケース** (= main camera が portal A の側面 or 距離が遠い): 期待した「窓越しの絵」 とずれる

本ドキュメントは window モデルの幾何を整理し、 「現状の実装で何が起きているか」、 「真の窓モデルは何を要求するか」、 「修正方針」 を図と数式で示す。


## 2. 用語と座標系の定義

| 記号 | 意味 |
| --- | --- |
| `portal A` | 入口側 portal。 player が立つ世界側 |
| `portal B` | 出口側 portal。 portal A 越しに見える世界側 |
| `C_A`, `C_B` | portal A / B の中心 (world 座標) |
| `n_A`, `n_B` | portal A / B の法線 (= facing 方向、 portal の表側) |
| `r_A`, `u_A` | portal A の右 / 上 (local 軸) |
| `C_M` | main camera 位置 (= player の視点) |
| `V_M_fwd` | main camera の forward vector (= 画面中央方向) |
| `R_M` | main camera の rotation matrix (= yaw + pitch) |
| `C_V`, `R_V` | virtual camera の位置 / rotation (= portal world rendering の視点) |
| `T(p)` | window 変換 (Vec3): `worldToLocal(A, p)` の z 反転後 `localToWorld(B, ·)` |
| `T_dir(v)` | window 変換 (direction): translation を抜いた T (= `R_T`、 旋転のみ) |
| `P_main` | main camera の projection matrix (= vanilla の symmetric perspective) |
| `Δ_yaw` | `transformYaw` で加算される yaw 差 = `facing_B - facing_A + 180°` |

座標規約:
- Minecraft world axes: +X=east, +Y=up, +Z=south
- yaw: 0° = +Z (south), 90° = -X (west), 180° = -Z (north), -90° = +X (east)
- view space は camera が `-Z` を向く右手座標系 (vanilla 規約)


## 3. 現状の virtual camera 計算 (= pre34 時点)

`PortalCamera.derive` (`PortalCamera.java`) より:

```
C_V       = T(C_M)                          (= 位置を window 変換)
yaw_V     = yaw_M + Δ_yaw                   (= transformYaw)
pitch_V   = pitch_M                         (= そのまま)
R_V       = R_X(pitch_V) · R_Y(yaw_V + 180) (= computeModelViewMatrix)
P_virtual = P_main                          (= 借用、 同じ symmetric frustum)
```

そして `SimplePortalWorldRenderer.computeModelViewMatrix` でこの (yaw_V, pitch_V, C_V) から view matrix を構築し、 main world と同じ projection を当てて portal world geometry を描画する。

polygon mask 側は `writePortalPolygonMask` で portal A の 4 corner を **main camera MVP** で NDC に投影し、 polygon 内に `depth=1.0` を書く。

つまり以下の 2 つの NDC が一致するかどうかが「窓モデルが正しく動くか」 の鍵:

```
NDC_A_corner = P_main · R_M · (C_corner_A - C_M)        (polygon mask)
NDC_B_corner = P_virtual · R_V · (C_corner_B - C_V)     (portal world)
                = P_main · R_V · (T(C_corner_A) - T(C_M))
```

両方が **すべての corner で等しい** ことが、 window モデル成立の必要十分条件。


## 4. 図1: 正面ケース (= 現状でほぼ完璧)

真俯瞰 (top-down)。 north が上、 east が右。 portal A は北向きの壁 (= +Z 側に face)、 portal B は南向きの壁 (= -Z 側に face) と仮定。

```
                              N
                              ↑
                              │
   . . . . . . . . . . . . . .│. . . . . . . . . . . . . .
                              │
            ┌──── portal B (in portal world)
            │     ████████
            │     ▲ n_B (south = -Z)
            │     │ V_to_B_TL (corner direction)
            │     │
            │  C_V = T(C_M)
            │   ↑
            │   │ V_M_fwd_transformed = T_dir(V_M_fwd)
            │
   . . . . .│. . . . . . . . . . . . . . . . . . . . . . .
            │
                              ████████ ─── portal A
                              ▼ n_A (north = -Z)
                              │
                              │ V_M_fwd ≈ V_to_A
                              │ (camera forward と portal 中心方向が一致)
                              C_M (main camera, 正面)
```

正面ケースの特徴:
- `V_M_fwd` (camera forward) と `V_to_A = (C_A - C_M)` がほぼ平行 → portal A 4 corner が画面 **中央付近に対称的** に映る
- portal A 4 corner の direction `V_to_A_corner` を main view space で見ると、 そのまま T_dir で virtual view space の `V_to_B_corner` に対応する
- symmetric perspective projection (= 中央軸対称) なら、 NDC_A_corner と NDC_B_corner が一致 → window モデル成立


## 5. 図2: 斜めケース (= 観察された問題)

main camera が portal A の **側面** から見ている。 視線は portal A 中心に向いているが、 portal A 法線 `n_A` とは平行ではない。

```
                              N
                              ↑
                              │
            ┌──── portal B (in portal world)
            │     ████████ ▲ n_B
            │            │
            │            ▼ V_to_B_TL'  ←← どこ?
            │
            │  C_V = T(C_M)
            │   ↘
            │    ↘ V_M_fwd_transformed = T_dir(V_M_fwd)
            │     ↘  (portal B center を **見ていない** 方向)
            │
   . . . . .│. . . . . . . . . . . . . . . . . . . . . . .
            │
                              ████████ ─── portal A
                              ▲ n_A
                              │
                              │
                          .   │   .  V_to_A_TR (右 corner)
                            . │ .
                              ╳        4 corners は画面の "右側" に
                            . │ .      まとめて投影される (= 中央ではない)
                          .   │   .
                              C_M (main camera, **斜め前**)
                              ↗ V_M_fwd
                                (camera 自身は portal A 中心方向ではない場所を見ている)
```

斜めケースで気になる症状:
- portal A 4 corner は画面の **右に偏った位置** (= NDC で右側) に投影される (`NDC_A_corner` が中央軸非対称)
- 「窓モデル」 として正しい絵は `NDC_B_corner = NDC_A_corner` (= virtual camera で portal B 4 corner も同じ右側 NDC に投影される) であるべき
- 現状の実装が **理論的に** これを満たしているか、 **次の §6** で検証


## 6. 数学的検証: 現状の式は窓モデルを満たすか

### 6.1 必要条件

window モデルが成立する必要十分条件:

```
∀corner ∈ {TL, TR, BL, BR}:
  P_main · R_M · (C_corner_A - C_M)  ≃  P_main · R_V · (T(C_corner_A) - T(C_M))     (eq. 1)
```

両辺で `P_main` が共通 → `R_M · v_A_corner = R_V · v_B_corner` であれば良い。 ここで:

```
v_A_corner = C_corner_A - C_M
v_B_corner = T(C_corner_A) - T(C_M) = T_dir(v_A_corner)     (T が等距離変換だから)
```

つまり (eq. 1) は次に帰着:

```
R_M = R_V · T_dir          (eq. 2)
⇔  R_V = R_M · T_dir⁻¹
```

### 6.2 「両方が水平壁 portal」 のケース

portal A の up 軸 = portal B の up 軸 = world Y のとき、 `T_dir` は world frame で **y 軸まわりの旋転** だけ:

```
T_dir = R_Y(α)  where α = -(facing_B - facing_A + 180°) = -Δ_yaw     (符号注意)
```

(α の符号は portal facing の規約と worldToLocal/localToWorld の組み合わせで決まる。 §6.4 で実測検証する。)

現状実装では:
```
R_V = R_X(pitch_M) · R_Y(yaw_M + Δ_yaw + 180)
    = R_X(pitch_M) · R_Y(yaw_M + 180) · R_Y(Δ_yaw)
    = R_M · R_Y(Δ_yaw)
```

(eq. 2) を要求するのは `R_V = R_M · T_dir⁻¹ = R_M · R_Y(-α)`。 つまり:

```
R_Y(Δ_yaw) =? R_Y(-α)
⇔ Δ_yaw =? -α
```

§6.1 で `α = -Δ_yaw` と書いたので `-α = Δ_yaw` → 一致する **はず**。

### 6.3 結論 (理論)

両方が水平壁 portal の場合、 `transformYaw` の delta が正しい符号なら、 現状実装は **理論上 window モデルとして正しい**。 4 corner NDC は polygon mask と portal world rendering で一致し、 「離れた / 斜めから見るケース」 でもずれは発生しないはず。

### 6.4 ところがライさんは「ずれる」 と観察

理論と現実が違うので、 以下のいずれかが起きていると推測:

| 候補 | 内容 | 検証方法 |
| --- | --- | --- |
| **(a) Δ_yaw 符号バグ** | `transformYaw` の `facing_B - facing_A + 180` が portal facing 規約 (= LEFT/RIGHT/CW/CCW のいずれか) と不一致 | portal A↔B を yaw 差別の組合せ (north↔south, north↔east, etc.) で配置し、 portal A 4 corner NDC と portal B 4 corner NDC を debug overlay で比較 |
| **(b) up 軸不一致** | portal A と portal B の up 軸が world Y と違う (= 床/天井 portal、 傾いた portal)。 現状 `pitch_V = pitch_M` でこのケースを取りこぼす | up 軸が同じ portal だけでも症状が出るかライさんに確認 |
| **(c) projection 不整合** | main camera projection と portal mod が借用する `RenderSystem.getProjectionMatrixBuffer()` のスナップショットがずれる (= aspect / FOV / near が frame 内で書き換わる、 third-person mode で別 FOV、 spyglass、 hand transition 等) | HUD に main camera FOV と借用 projection FOV を両方表示して比較 |
| **(d) polygon mask vs portal world で異なる camera を見ている** | polygon mask は `WorldRendererArgsCache.modelView()` を使い、 portal world は `RenderSystem.getProjectionMatrixBuffer()` + `computeModelViewMatrix(virtualCamera)` を使う。 同 frame でも source が違うので、 third-person / vehicle camera で snapshot がずれる可能性 | 1 frame に取得した camera/modelView を全 portal stage で共有する path を作り比較 |
| **(e) view matrix 構築順違い** | `computeModelViewMatrix` は `R_X · R_Y · T(-pos)`。 vanilla は `R_Z(roll) · R_X(pitch) · R_Y(yaw+180) · T(-pos)`。 通常 roll=0 で問題ないが、 第一人称 view bobbing / camera shake 由来の小さな roll を取りこぼす | F3 等で player 動作をミニマムにし、 静止状態でずれが残るか確認 |


## 7. 真の「窓モデル」 と oblique projection (§6 で原因が確定しなかった場合)

§6 の 5 候補をすべて潰しても残るずれは、 **より厳密な oblique projection が必要** ということになる。 一般的な portal mod (Immersive Portals 等) は標準で oblique projection を使う:

### 7.1 oblique projection が必要な理由 (一般論)

window モデルが symmetric projection で成立する条件 (= R_V = R_M · T_dir⁻¹) は **両方が水平壁 + 平行な up 軸** に限られる。 portal が傾いていたり、 異なるサイズだったりすると symmetric では NDC が一致しない。 そのとき:

```
oblique projection P_obl_virtual:
  virtual view space で portal B 4 corner の (x/-z, y/-z) を計算
  → これが near plane 上の 4 corner 座標 (l, r, b, t) を決める
  → JOML: Matrix4f.frustum(l, r, b, t, near, far)
```

これで **virtual camera から見た portal B 4 corner の NDC** が **main camera から見た portal A 4 corner の NDC と一致する** ように projection を構築する。

### 7.2 図3: oblique projection (top-down、 frustum 模式)

```
                            画面 (NDC)
                            ┌─────────────┐
                            │             │
                            │   portal A  │
                            │   ┌─────┐   │   (= NDC_A_corner)
                            │   │     │   │
                            │   └─────┘   │
                            │             │
                            └─────────────┘

   main camera 側:                          virtual camera 側:
   symmetric frustum                        oblique frustum (portal B 4 corner を
        ╱╲                                  near plane の同じ NDC 位置に貼り付ける)
       ╱  ╲                                       ╱│
      ╱    ╲                                     ╱ │     (= asymmetric)
     ╱   .--+--. portal A                       ╱  │
    ╱   /   ╲   ╲                              ╱   │
   ╱   /     ╲   ╲                           portal B
  ╱___/_______╲___╲                            (corner)
   C_M                                        C_V
```

symmetric では「画面中央 = camera forward」 に固定されるが、 oblique では「画面中央 = portal B center」 ではなく、 「画面の portal B が占める領域 = polygon A 領域」 と一致する 4 corner 由来の非対称 frustum を作る。

### 7.3 oblique projection の具体的式

`(l, r, b, t)` を portal B 4 corner から計算:

```
1. portal B 4 corner C_corner_B (world 座標) を計算 (= T(portal A 4 corner))
2. virtual view space に変換: vs_corner = R_V · (C_corner_B - C_V)
3. near plane (z = -near) に投影: x_proj = -near · vs_corner.x / vs_corner.z
                                  y_proj = -near · vs_corner.y / vs_corner.z
4. l = min(x_proj over 4 corners)
   r = max(x_proj over 4 corners)
   b = min(y_proj over 4 corners)
   t = max(y_proj over 4 corners)
5. P_obl = Matrix4f.frustum(l, r, b, t, near, far)
```

ただし portal が camera の near plane を跨ぐと (`vs_corner.z >= -near` の corner がある) 投影が壊れる → near-plane clipping が必要 (= polygon mask の `clip.w <= 0` fallback と同じ問題)。


## 8. 修正方針 (案、 確定は §6.4 検証後)

### Plan A: 現状実装の検証 + bug fix (= まず候補 a〜e を潰す)

1. **debug HUD を強化**: 4 corner ごとに `NDC_A_corner` と `NDC_B_corner` を表示し、 ずれを数値で観察する
2. portal A↔B の facing 組合せ別 (north↔south, north↔east, north↔west, etc.) で、 ずれの規則性を調べる
3. ずれが Δ_yaw 符号由来なら `transformYaw` を修正
4. ずれが projection 由来なら snapshot 経路を統一
5. これで「両方水平壁 portal」 のケースが完璧になれば、 大半のユースケースが解決する (= ライさんの環境はおそらく水平壁 portal)

**コスト**: 低 (= 既存実装の検証 + パッチ)
**リスク**: 低 (= 構造変更なし、 shader pack 互換性影響なし)

### Plan B: oblique projection の導入

§7 の (l, r, b, t) を計算して `Matrix4f.frustum` を借りた projection を `RenderSystem.getProjectionMatrixBuffer()` の代わりに使う。

ただし:
- shader pack (Iris) は projection uniform を gbuffer pass に流し込んで sky / cloud / atmospheric を描く。 portal world rendering で oblique projection を使うと、 shader pack の sky/cloud/fog が「main camera と異なる frustum で描画」 され、 atmospheric の見え方が崩れる可能性
- vanilla の terrain frustum culling と整合させる必要 (= chunk の near/far culling で見えるはずの chunk が culled out される、 など)
- near-plane clipping (= portal が camera near plane を跨ぐ場合) を実装する必要

**コスト**: 中 (= projection 計算 + Iris uniform 整合 + culling 整合)
**リスク**: 中 (= shader pack の atmospheric が崩れる可能性、 BSL/Complementary で再検証必要)

### Plan C: virtual camera forward を「portal B center 方向」 に向ける (= 妥協案)

`R_V` を「camera から portal A 中心方向 (= V_to_A) を T_dir で transform した方向 (= V_to_B) を camera forward にする」 に変える。 これで polygon の **画面中央** に portal B center が映る (= 「斜めから見ても polygon 内に portal B 中心が常に映る」)。

ただし、 これは window モデルではなく portal-centric モデル (= 「portal B 中心を覗き込む」) になり、 portal A polygon が画面の右に映っているのに polygon 内の絵は portal B 中心方向、 という違和感が残る。 一般論として oblique projection が無いと真の窓モデルにはならない。

**コスト**: 低
**リスク**: 低だが、 ライさんの「窓のように見せたい」 期待からはやや外れる


## 9. shader pack (Iris) との互換性懸念

§7 の oblique projection を採用する場合、 以下の影響を受ける:

| 機能 | 影響 |
| --- | --- |
| sky / cloud / fog (gbuffers_skybasic, gbuffers_clouds, gbuffer_terrain の fog uniform) | shader pack は main projection / main camera を前提にしているので、 portal world rendering で異なる projection を使うと sky/atmospheric が崩れる可能性 |
| terrain shadow map | shader pack の shadow pass は main camera projection で動く。 portal world rendering の oblique projection は影響しない (shadow は別 pass) |
| SSAO / SSR | screen-space effect は main fb の depth + color から計算するので、 portal mod が描いた絵 (= polygon 内) に対して SSR/SSAO が走る。 oblique projection でも main fb 上の絵は polygon 4 corner に正しく嵌まるので大きな影響はないはず |

shader pack 互換性を厳密に保つなら **Plan A (= 現状実装の bug fix で済むなら理想)**。 ずれが本当に oblique projection 起因なら **Plan B** に進む。


## 10. 次のステップ

1. **ライさんに観察の詳細を確認**:
   - 「ずれる」 = portal world geometry が portal A polygon の **どの方向** に ずれて見えるか? (左/右/上/下、 ZOOM で大きく/小さく)
   - portal A↔B を north↔south、 north↔east、 north↔west、 east↔west で配置した時、 ずれの方向が変わるか?
   - shader pack ON / OFF で症状の傾向は変わるか?
2. **debug HUD を実装**: portal A 4 corner と portal B 4 corner の NDC をリアルタイム表示 (= Plan A の検証手段)
3. **検証結果に基づいて Plan A/B/C を選択**

debug HUD 拡張は portal mod 内で完結し副作用がないので、 まず **Plan A の検証** から始めるのを推奨。
