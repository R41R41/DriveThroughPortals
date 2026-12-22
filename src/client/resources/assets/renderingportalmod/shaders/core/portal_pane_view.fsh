#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:globals.glsl>

// The pre-rendered view of the world behind the portal. It was drawn from the same screen position (only the
// camera is virtual), so it is read by screen position and needs no texture coordinates.
uniform sampler2D Sampler0;

layout(location = 0) out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / max(ScreenSize, vec2(1.0));
    fragColor = vec4(texture(Sampler0, uv).rgb, 1.0);
}
