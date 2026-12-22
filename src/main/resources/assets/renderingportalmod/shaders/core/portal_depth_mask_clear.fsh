#version 150

// v0.10.0-pre16 (Plan Z*): Portal depth mask exterior clear FSH.
//
// PortalDepthSnapshot は portal world rendering 完了時点の main fb depth を
// rect 範囲だけ snapshot した depth texture (= snapshotPortalDepth で copy)。
//
// snapshot の値 (= 各 portal 段の portal world rendering 完了時点):
//   - polygon mask written area の sky 部分: V_d (= polygon mask が書いた marker)
//     - root (layer=0): V_d=1.0
//     - child (layer=1): V_d=0.9961
//     - grandchild (layer=2): V_d=0.9922
//   - polygon mask written area の block 部分: portal world block.z (= 0〜0.9)
//     (= polygon mask が depth=V_d で書いた後、 portal world rendering の
//      LESS test で block.z<V_d で pass、 block.z で上書き)
//   - polygon mask written **でない** area:
//     - 子段の AABB 内 polygon area の外: 0 (= clearMainFbDepth or inverted ring)
//     - もしくは 親段の portal world block.z (= 親 portal world block area)
//
// **leak の root cause** (= pre6〜pre15 で fix できなかった):
//   grandchild rendering で portal world LESS test world.z<existing が、
//   「grandchild polygon area の中、 child portal world block area」 で
//   existing=block.z (例 0.5)、 grandchild world.z=0.3 → pass → 描画される。
//   = grandchild が child portal world block の手前に drawn。 「奥のポータル
//   (= grandchild) が手前 block を隠す」 症状。
//
// **Plan Z* fix**: polygon mask written area (= snap == V_d、 つまり sky 部分)
// では V_d を維持し、 それ以外 (= block area + AABB 外) を depth=0 に reset。
// grandchild rendering は LESS world.z<0 で fall して描画されない。
//
// epsilon = 0.0005 は V_d 間 step 0.0039 (= 1/255) より十分小さく、 floating
// point 誤差で polygon mask area が誤判定される risk が無い。

uniform sampler2D PortalDepthSnapshot;

in vec2 v_uv;
in float v_marker;

out vec4 fragColor;

void main() {
    float snap = texture(PortalDepthSnapshot, v_uv).r;
    // polygon mask written area (= snap が V_d marker と一致): skip → V_d 維持
    if (abs(snap - v_marker) < 0.0005) {
        discard;
    }
    // それ以外 (= block area + AABB 外): depth=0 に reset
    gl_FragDepth = 0.0;
    fragColor = vec4(0.0);
}
