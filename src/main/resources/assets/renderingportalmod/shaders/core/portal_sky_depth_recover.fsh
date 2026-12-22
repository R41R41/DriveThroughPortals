#version 150

// v0.9.11-pre30 (Plan H1): Portal sky depth recover FSH.
//
// PortalDepthSnapshot は portal world rendering 完了時点の main fb depth を
// 累積 snapshot した depth texture (= 各 portal の AABB 内のみ更新)。
//
// snapshot の値:
//   - polygon 内 sky 部分: 1.0 (= polygon mask が書いた depth=1.0 が portal world
//     terrain に上書きされず残った)
//   - polygon 内 terrain 部分: terrain block の depth (= 通常 0.0〜0.99)
//   - polygon 外 (= AABB 内 polygon 外、 各 portal 描画前に 0.0 で clear): 0.0
//   - AABB 外 (= snapshot 触っていない、 全画面 0.0 で初期 clear): 0.0
//
// ここでは `snap >= 0.999` (= 限りなく 1.0、 sky 判定) のみ通過させ
// gl_FragDepth = 1.0 を main fb depth に書き戻す。 これで restorePortalAabbDepth
// が main world block depth に上書きしてしまった polygon 内 sky 部分の depth が
// 1.0 に「巻き戻される」 → shader pack の post-process は depth=1.0 を sky として
// 処理するため、 main world block の albedo + lighting で塗り替える現象を回避
// できる。 terrain 部分は snap < 0.999 で discard、 main world depth が維持されて
// 雲 post-process は portal frame block の手前で正しく描画される
// (= pre23 の Plan G で解決した雲問題が再発しない、 と期待)。
//
// fragColor は color write off で pipeline 側で破棄されるので任意。

uniform sampler2D PortalDepthSnapshot;

in vec2 v_uv;

out vec4 fragColor;

void main() {
    float snap = texture(PortalDepthSnapshot, v_uv).r;
    if (snap < 0.999) {
        discard;
    }
    gl_FragDepth = 1.0;
    fragColor = vec4(0.0);
}
