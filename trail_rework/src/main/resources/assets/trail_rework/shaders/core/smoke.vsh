#version 150

// trail_rework: 尾迹专用的顶点着色器（为什么不用 vanilla 的 position_color，见 TrailShaders 的类注释）。
//
// 与 vanilla 的 position_color 逐行等价：Position + Color，无贴图、无光照、无雾。

in vec3 Position;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexColor = Color;
}
