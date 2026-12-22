#version 150

// v0.10.0-pre20 (Plan B Phase 2): Portal RT composite VSH.
//
// Caller passes the 4 corners of the portal in **camera-relative world space**
// (= corner.world - camera.world) as `Position`, with `Color` set to (255,255,
// 255,255) (= dummy、 fsh で使わない)。 vsh は vanilla の dynamictransforms /
// projection を import して、 portal world rendering と同じ MVP matrix で
// clip-space に投影する。
//
// 本 pass は portal RT (= portal world rendering 完了時点の portal-camera 視点
// full screen color + depth) を main fb の polygon area に composite する役割。
// 戦略 2 (= depth + color copy back) で、 fsh で gl_FragCoord 経由 portal RT
// から sample → main fb color + main fb depth を **同時に上書き** する。
// shader pack (Iris/Complementary) の deferred composite が main fb depth を
// 読んで portal area を「block surface」 として lighting する設計に乗る。

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
}
