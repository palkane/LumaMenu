#version 330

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
in vec4 Color;

out vec4 vertexColor;

// LumaMenu: before 1.21.11 a menu Dialog body is a 454-wide plain message without padding, of
// max(20, floor((H - 50) / 9)) rows, pinned to end 15 above the screen bottom, or 33 above it under a close footer with
// two rows fewer (same top). Its focus outline is four 1-pixel white fills drawn 4 outside the widget.
// All 16 corners of those fills lie on the lines below, so they turn transparent and gui.fsh discards them. Anything
// else keeps its color.
const float LUMA_PAD = 0.0;

bool luma_near(float value, vec4 lines) {
    return any(lessThan(abs(vec4(value) - lines), vec4(0.01)));
}

bool luma_menu_outline(vec2 position) {
    if (ProjMat[3][3] != 1.0) return false;
    vec2 gui = ceil(abs(vec2(2.0 / ProjMat[0][0], 2.0 / ProjMat[1][1])) - 0.001);
    float rows = max(20.0, floor((gui.y - 50.0 - 2.0 * LUMA_PAD) / 9.0));
    float left = max(10.0, floor((gui.x - 454.0 - 2.0 * LUMA_PAD) / 2.0)) - (4.0 - LUMA_PAD);
    float top = gui.y - 19.0 - LUMA_PAD - 9.0 * rows;
    float corner = gui.y - 11.0 - LUMA_PAD, notice = gui.y - 29.0 - LUMA_PAD;
    return luma_near(position.x, vec4(left, left + 1.0, left + 461.0, left + 462.0))
        && (luma_near(position.y, vec4(top, top + 1.0, corner - 1.0, corner))
            || luma_near(position.y, vec4(top, top + 1.0, notice - 1.0, notice)));
}

void main() {
    vec4 position = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * position;

    vertexColor = Color;
    if (all(greaterThan(Color, vec4(0.999))) && luma_menu_outline(position.xy)) vertexColor.a = 0.0;
}
