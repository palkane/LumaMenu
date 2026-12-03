#version 150

// Can't moj_import in things used during startup, when resource packs don't exist.
// This is a copy of dynamicimports.glsl and projection.glsl
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
    float LineWidth;
};
layout(std140) uniform Projection {
    mat4 ProjMat;
};

in vec3 Position;
in vec2 UV0;
in vec4 Color;

out vec2 texCoord0;
out vec4 vertexColor;

// LumaMenu escape-footer: a menu Dialog's hidden close footer holds one blank button, 1 wide and 20 high, at
// (floor((W - 1) / 2), H - 26). Every vertex of its nine-slice sprite lies on those two columns and two rows, so the
// whole button turns transparent and position_tex_color.fsh discards it. Anything else keeps its color.
bool luma_near(float value, vec2 lines) {
    return any(lessThan(abs(vec2(value) - lines), vec2(0.01)));
}

bool luma_footer_button(vec2 position) {
    if (ProjMat[3][3] != 1.0) return false;
    vec2 gui = ceil(abs(vec2(2.0 / ProjMat[0][0], 2.0 / ProjMat[1][1])) - 0.001);
    float left = floor((gui.x - 1.0) / 2.0), top = gui.y - 26.0;
    return luma_near(position.x, vec2(left, left + 1.0)) && luma_near(position.y, vec2(top, top + 20.0));
}

void main() {
    vec4 position = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * position;

    texCoord0 = UV0;
    vertexColor = Color;
    if (all(greaterThan(Color.rgb, vec3(0.999))) && luma_footer_button(position.xy)) vertexColor.a = 0.0;
}
