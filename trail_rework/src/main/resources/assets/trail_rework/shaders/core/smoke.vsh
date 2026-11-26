#version 150

// trail_rework: 尾迹专用的顶点着色器（为什么不用 vanilla 的 position_color，见 TrailShaders 的类注释）。
//
// 0.16.0 起与火控 / 面包的导弹尾迹通道逐行一致：Position + UV0 + Color，
// 贴图坐标原样传给片元（尾迹、音爆云、闪光共用一份 64x128 的贴图，见 trail_smoke.png）。

in vec3 Position;
in vec2 UV0;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec4 vertexColor;
out vec2 texCoord;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexColor = Color;
    texCoord = UV0;
}
