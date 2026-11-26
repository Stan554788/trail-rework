#version 150

// trail_rework: 尾迹专用的片元着色器。
//
// 与火控 / 面包的 missile_exhaust.fsh 同一形状：贴图 * 顶点色 * ColorModulator，
// alpha 低于阈值整片丢弃（半透明软边在光影包里被当成「有面积的片」时不会留下硬籽）。
//
// 贴图是 64x128 的双图块：上半块（v 0..0.5）是径向软化的烟团，下半块（v 0.5..1）是纯白，
// 音爆云和闪光取纯白块 —— 乘 1 等于没贴图，观感和 0.14.x 的自绘层一模一样。

in vec4 vertexColor;
in vec2 texCoord;

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;

out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord) * vertexColor * ColorModulator;
    if (color.a <= 0.001) {
        discard;
    }

    fragColor = color;
}
