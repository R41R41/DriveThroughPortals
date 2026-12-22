#version 150

// v0.9.11-pre24 (Plan T): Portal AABB depth=0 clear FSH.
//
// fragColor は color write off で pipeline 側で破棄されるので任意の値で OK。
// gl_FragDepth = 0.0 で main fb depth attachment に 0.0 を書き戻す。
//
// 後続の polygon mask 描画 (= depth=1.0 を書く) と portal world rendering
// (= LESS test) が AABB 内の polygon 形状で正しく機能する前提を作る。

out vec4 fragColor;

void main() {
    fragColor = vec4(0.0);
    gl_FragDepth = 0.0;
}
