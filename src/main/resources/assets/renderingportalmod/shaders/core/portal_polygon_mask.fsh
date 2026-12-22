#version 150

// v0.9.11-pre15 (K-δ-step1 (e) + step1 (f)): Portal polygon depth + sky fill FSH.
//
// vertex color (= portal world の現在 sky color) を fragColor に出力 + 深度を
// 強制 1.0 (= far plane) に書く。 sky は portal world rendering の前に main fb
// の polygon 内を埋める「下地」 として機能し、 後続の block / entity / 太陽
// (celestial) 描画でその上に正しい portal world の景色が重ねられる。 polygon
// 外の領域は depth=0.0 のまま、 block / entity の depth test (LEQUAL) で
// fragment が discard されるので、 portal の polygon の外には portal world の
// 何も描画されない (= main world がそのまま見える)。

in vec4 vertexColor;

out vec4 fragColor;

void main() {
    fragColor = vertexColor;
    // v0.10.0-pre6: gl_FragDepth は出力しない (= gl_FragCoord.z が depth として
    // 使われる)。 vsh で Color.a を gl_FragCoord.z にマップした layer-specific
    // marker が depth buffer に書かれる。
}
