#version 150

// v0.10.0-pre20 (Plan B Phase 2): Portal RT composite FSH.
//
// portal RT (= 同 size full screen に portal-camera 視点で書かれた color + depth
// attachment) を main fb の polygon area に composite する。 戦略 2 (= depth +
// color copy back) で shader pack の deferred composite と整合させる。
//
// vsh が portal の 4 corner を MVP transform して main fb 上に raster し、 fsh
// は raster された fragment の `gl_FragCoord.xy` (= screen pixel coord) を使って
// portal RT (= 同 size full screen texture) を sample する。 main fb の (sx, sy)
// pixel と portal RT の (sx, sy) pixel は portal world rendering 段階で 1:1 対応
// するため、 textureSize で正規化した uv で直接 sample すれば correct mapping。
//
// **副作用**:
//   - main fb color: portal RT color で上書き (= portal world の絵が visible)
//   - main fb depth: portal RT depth で上書き (= shader pack の deferred lighting
//     が portal area を valid block surface として処理)
//
// 既知 limitation (= Complementary 調査結果より):
//   - shadow / SSR / spatial fog は main world camera 基準で計算される
//   - colortex1 (normal map) / colortex4 (reflection strength) は portal area で
//     empty なので reflection / specular highlight が flat になる可能性

uniform sampler2D PortalRTColor;
uniform sampler2D PortalRTDepth;

out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(PortalRTColor, 0));
    fragColor = vec4(texture(PortalRTColor, uv).rgb, 1.0);
    gl_FragDepth = texture(PortalRTDepth, uv).r;
}
