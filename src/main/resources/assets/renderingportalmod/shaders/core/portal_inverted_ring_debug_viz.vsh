#version 150

// v0.10.0-pre13: inverted ring の area を視覚的に debug するための専用 vsh。
//
// pre12 の DebugPipeline は polygon_mask shader を流用していたが、 ライさん実機
// (= Iris ON+pack BSL/Complementary) で `/portalmod ringdebug on` でも黒の ring
// が visible にならなかった。 仮説:
//
// 1. shader identifier (= polygon_mask) が同じだと Iris が「polygon mask は
//    sky 用 shader」 として override path に乗せ、 fragment shader output を
//    Iris の deferred pipeline で上書きする (= 黒が消される)。
// 2. 或いは depth=0 (= near plane) を持つ fragment は Iris の post-process で
//    sky/skybox/fog 扱いされ、 空色などに置き換えられる。
//
// pre13 では debug viz 専用 shader を新規作成。 identifier が違うので Iris の
// override 対象外、 かつ depth は 0.5 (= 中間値) に固定して sky 判定を回避。
// fsh で固定赤を出力 → 必ず色が visible になる。
//
// 用途: 「inverted ring が正しい area に描画されているか」 を確認するための
// debug 機構。 leak fix 効果 (= depth=0 で write) は失われるが、 viz on/off で
// 切替可能なので、 通常運用では off (= LeQUAL clear pipeline で動作) する。

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;

out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    // depth = 0.5 (= NDC.z = 0) で固定。 Iris の sky 判定 (= depth >= 0.999 or
    // depth <= 0.001) を回避し、 通常 surface として処理される。 leak fix の
    // depth=0 write は犠牲になるが、 viz の主目的 (= visible 色を画面に書く)
    // を確実化する。
    gl_Position.z = 0.0;
    vertexColor = vec4(Color.rgb, 1.0);
}
