#version 150

// v0.9.11-pre15 (K-δ-step1 (e) + step1 (f)): Portal polygon depth + sky fill VSH.
//
// Caller passes the 4 corners of each portal in **camera-relative world space**
// (= corner.world - camera.world) as `Position`, and a per-vertex sky tint
// color (= portal world の現在の sky color) as `Color`. vsh は vanilla の
// `dynamictransforms.glsl` と `projection.glsl` を import して `ModelViewMat`
// / `ProjMat` uniform を継承し、 vanilla の world rendering と完全に同じ
// matrix で clip-space に投影する。
//
// pre14 までは polygon mask は **depth=1.0 を書く** ことだけが役目で、 polygon
// 内の color は test 用の赤 (hardcoded) を出していた。 結果、 portal world の
// block / entity で覆われない部分 (= 上空) には赤がそのまま残っていた。 K-δ
// では sky gradient を main fb 全画面に clear することができないので、 sky
// 描画は skip されていた (SimplePortalWorldRenderer.renderSolidBlocks のコメ
// ント参照)。
//
// pre15: polygon mask 自身が sky color の塗装役を兼ねる。 CPU から portal
// world の現在 sky color を Color attribute で渡し、 vsh はそれを fsh に
// パススルーするだけ。 fsh は vertexColor を出力 + gl_FragDepth = 1.0 を
// 書く。 結果、 polygon 内は sky color で塗られ、 後段の block / entity が
// それを上書きする (= 「portal の中だけに portal world の景色」 が完成)。

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;

out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    // v0.10.0-pre6: Color.a を layer-specific depth marker として使う。
    // gl_FragCoord.z = NDC.z * 0.5 + 0.5 で出るので、 NDC.z = Color.a * 2 - 1 を
    // 強制すると gl_FragCoord.z = Color.a に直接マップされる。
    // root layer は Color.a=1.0 (= 既存の depth=1.0 動作と同一)、 child layer は
    // 0.999, 0.998, ... を渡して階層的 AND 制約を depth-test で表現する。
    gl_Position.z = (Color.a * 2.0 - 1.0) * gl_Position.w;
    vertexColor = vec4(Color.rgb, 1.0);
}
