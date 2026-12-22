#version 150

// v0.10.0-pre13: inverted ring debug viz 用 fsh。
// fragColor を **強制的に opaque 赤** で出力 (= vertexColor は無視)。 これで
// pipeline の color write on が機能していれば、 必ず赤い ring が画面に
// visible になる。 inverted ring の area は child polygon area の **外** で
// あり、 portal の中身 (= polygon mask 描画 area) は塗らないので、 portal
// 内部の景色は消えない。

out vec4 fragColor;

void main() {
    fragColor = vec4(1.0, 0.0, 0.0, 1.0);
}
