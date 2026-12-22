#version 150

// v0.10.0-pre16 (Plan Z*): Portal depth mask exterior clear VSH.
//
// 役割: portal world rendering 完了後、 「polygon mask written area の外」
// (= block area + AABB 内 polygon 外) の main fb depth を 0.0 に reset する。
// これで grandchild rendering の LESS test (V_grandchild < existing=0) が
// fall し、 「奥のポータルが手前 block を隠す」 leak が解消する (= ライさん
// pre6〜pre15 で解決できなかった root cause fix)。
//
// Caller passes AABB rect の 4 corner を NDC で `Position.xy` に積む。
// `Color.a` は polygon mask draw と **同じ encoding** (= 255-layerDepth) で
// 渡され、 fsh で snapshot.z との比較 marker として使う:
//   layerDepth=0 (root)  → Color.a=1.0    → V_d=1.0
//   layerDepth=1 (child) → Color.a=254/255 → V_d≈0.9961
//   layerDepth=2 (grand) → Color.a=253/255 → V_d≈0.9922
//
// vsh は portal_sky_depth_recover.vsh と同じく MVP transform を bypass し
// NDC 直接で gl_Position を出力する。 gl_Position.z = -1.0 (= depth=0.0) で
// 書き、 LEQUAL_DEPTH_TEST で全 fragment が depth test を通過する (= existing
// depth >= 0.0 で通過)。 fsh で snapshot.z と v_marker (= V_d) を比較し、
// 一致すれば discard、 一致しなければ gl_FragDepth=0.0 で write する。

in vec3 Position;
in vec4 Color;

out vec2 v_uv;
out float v_marker;

void main() {
    gl_Position = vec4(Position.x, Position.y, -1.0, 1.0);
    v_uv = vec2((Position.x + 1.0) * 0.5, (Position.y + 1.0) * 0.5);
    v_marker = Color.a;
}
