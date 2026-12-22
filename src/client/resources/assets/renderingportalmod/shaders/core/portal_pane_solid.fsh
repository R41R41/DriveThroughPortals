#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>

// Flat colour pane (sky / fog colour of the dimension behind the portal): the colour comes in ColorModulator.
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(ColorModulator.rgb, 1.0);
}
