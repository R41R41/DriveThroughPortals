#version 150

#moj_import <minecraft:dynamictransforms.glsl>

// Flat colour pane (sky / fog colour of the dimension behind the portal): the colour comes in ColorModulator.
out vec4 fragColor;

void main() {
    fragColor = vec4(ColorModulator.rgb, 1.0);
}
