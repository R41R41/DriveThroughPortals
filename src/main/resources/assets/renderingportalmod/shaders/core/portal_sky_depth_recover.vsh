#version 150

// v0.9.11-pre30 (Plan H1): Portal sky depth recover VSH.
//
// 役割: portal world rendering 完了後、 polygon 内 sky 部分 (= portal world で
// 描画されなかった depth=1.0 の領域) のみ main fb depth を 1.0 に保つ。
// その他 (= terrain 部分) は restorePortalAabbDepth が main world depth に
// restore したまま維持する。
//
// Caller passes AABB rect の 4 corner を NDC で `Position.xy` に積む。 vsh は
// MVP transform を bypass し、 NDC 直接で gl_Position を出力する
// (= PortalAabbDepthClearPipeline と同じパターン)。
//
// gl_Position.z = -1.0 (= depth=0.0) で書き、 LEQUAL_DEPTH_TEST で全 fragment
// が depth test を通過する (= existing depth >= 0.0 で通過)。 fsh で snapshot
// から portal world rendering 完了時点の depth を読んで、 sky (= snap >= 0.999)
// なら gl_FragDepth=1.0、 それ以外は discard する。
//
// v_uv は NDC [-1,1] → texture coord [0,1] に変換した uv。 fsh で
// PortalDepthSnapshot の sampling に使う。

in vec3 Position;
in vec4 Color;

out vec2 v_uv;

void main() {
    gl_Position = vec4(Position.x, Position.y, -1.0, 1.0);
    v_uv = vec2((Position.x + 1.0) * 0.5, (Position.y + 1.0) * 0.5);
}
