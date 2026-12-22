#version 150

// v0.10.0-pre17 (Plan Z* diagnostic): Portal depth mask clear DEBUG visualize VSH.
//
// production の {@code portal_depth_mask_clear.vsh} と内容は同一。 用途のみ
// debug visualize に変更 (= production fsh = discard/0-write、 debug fsh =
// fragment color に snap 比較結果を 3 色 visualization)。

in vec3 Position;
in vec4 Color;

out vec2 v_uv;
out float v_marker;

void main() {
    gl_Position = vec4(Position.x, Position.y, -1.0, 1.0);
    v_uv = vec2((Position.x + 1.0) * 0.5, (Position.y + 1.0) * 0.5);
    v_marker = Color.a;
}
