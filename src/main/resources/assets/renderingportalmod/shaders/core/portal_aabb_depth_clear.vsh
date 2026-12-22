#version 150

// v0.9.11-pre24 (Plan T): Portal AABB depth=0 clear VSH.
//
// Caller passes AABB rect の 4 corner を NDC で `Position.xy` に積む
// (= portal の screen-space AABB を NDC 矩形として渡す)。 vsh は MVP
// transform を **bypass** し、 NDC 直接で gl_Position を出力する
// (= polygon mask の vsh とは挙動が異なる、 polygon mask は world coord を
// MVP で投影、 こちらは NDC を直接受け取る)。
//
// gl_Position.z = -1.0 (= NDC z = -1 → glDepthRange(0, 1) で depth = 0.0)
// で書き、 fsh の gl_FragDepth = 0.0 と一致させる (= 二重保険)。
//
// Position.z は使わない (= Caller 側で適当な値を渡す)。 Color は使わない
// (= color write が pipeline で off されているので fragColor は無視される)。

in vec3 Position;
in vec4 Color;

void main() {
    gl_Position = vec4(Position.x, Position.y, -1.0, 1.0);
}
