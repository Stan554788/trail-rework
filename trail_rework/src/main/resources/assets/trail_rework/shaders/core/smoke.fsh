#version 150

// trail_rework: 尾迹专用的片元着色器。
//
// 就是 vanilla position_color 的那三行：顶点色 * ColorModulator，alpha 原样输出，
// 由 RenderType 的 TRANSLUCENT_TRANSPARENCY（SRC_ALPHA / ONE_MINUS_SRC_ALPHA）负责混合。
// 没有贴图、没有光照采样 —— 「烟雾的半透明」完全来自顶点的 alpha 渐变。

in vec4 vertexColor;

uniform vec4 ColorModulator;

out vec4 fragColor;

void main() {
    vec4 color = vertexColor;
    if (color.a == 0.0) {
        discard;
    }

    fragColor = color * ColorModulator;
}
