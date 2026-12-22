#version 150

// v0.10.0-pre17 (Plan Z* diagnostic): Portal depth mask clear DEBUG visualize FSH.
//
// 役割: production version (= portal_depth_mask_clear.fsh) で「全 fragment が 0
// reset → 再帰描画消失」 という症状が pre16 で発生したため、 sampler bind +
// snapshot read が driver で正しく機能しているかを視覚診断する。
//
// fragment color の意味:
//   - **緑 (= polygon mask written area = sky 部分)**: snap が V_d marker と一致
//     ({@code abs(snap - v_marker) < 0.0005})。 期待: portal の polygon shape が
//     画面で緑色に visualize される。
//   - **赤 (= block area = polygon area の中、 portal world block で上書きされた)**:
//     snap が V_d ではない、 かつ snap > 0.001 (= 何らかの depth value が書かれた)。
//     期待: portal の中で portal world の block / terrain がある area が赤。
//   - **青 (= outside = AABB 内 polygon 外、 もしくは AABB 外)**: snap ≈ 0。
//     期待: portal AABB の中で polygon area の外 (= 隅の sliver) が青。
//
// 視覚診断パターン:
//   - **polygon area が緑** = sampler bind OK、 Plan Z* design 自体は正しい。
//     production の root cause は別 (= epsilon、 vertex Color.a 等)。
//   - **全画面青** = snap=0 全 fragment。 sampler bind 失敗 or copy format mismatch
//     で 「sampler から read しても 0 しか返らない」 driver 制約。
//   - **全画面シアン (= 緑+青)** = snap=V_d 全 fragment。 (= ありえない、 でも観察したら
//     copy timing 問題)
//
// pipeline state (= portal_depth_mask_clear と異なる):
//   - color write: **on** (= visualize 出力)
//   - depth write: **off** (= depth state を破壊しない、 既存 leak は depthmask off
//     と同じく残るが、 視覚診断の邪魔にならない)
//   - blend: ON (= alpha=0.7 で portal world の絵と blend、 polygon area の location
//     が画面で確認できる)

uniform sampler2D PortalDepthSnapshot;

in vec2 v_uv;
in float v_marker;

out vec4 fragColor;

void main() {
    float snap = texture(PortalDepthSnapshot, v_uv).r;
    float diff = abs(snap - v_marker);
    if (diff < 0.0005) {
        // polygon mask area = sky 部分 (= V_d marker 維持)
        fragColor = vec4(0.0, 1.0, 0.0, 1.0);
    } else if (snap > 0.001) {
        // block area (= portal world block で上書きされた)
        fragColor = vec4(1.0, 0.0, 0.0, 1.0);
    } else {
        // outside (= snap ≈ 0、 AABB 内 polygon 外 or AABB 外)
        fragColor = vec4(0.0, 0.0, 1.0, 1.0);
    }
}
