#version 330

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
#moj_import <minecraft:fog.glsl>
#moj_import <minecraft:sample_lightmap.glsl>
#endif

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
in ivec2 UV2;
#endif

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
uniform sampler2D Sampler2;
out float sphericalVertexDistance;
out float cylindricalVertexDistance;
#endif

out vec4 vertexColor;
out vec2 texCoord0;

// LumaMenu crosshair and screen-change notice, as in the 26.3 text.vsh: GUI text in #FC04F8 (shadow #3F013E) is the
// 15x15 crosshair glyph a HUD plugin sends in the action bar, moved to ((guiWidth - 15) / 2, (guiHeight - 15) / 2);
// text #07GGBB (shadow #06GGBB, G = 1m00hhhh) is the notice, gold on black only while the GUI height is off by more
// than the margin. GUI text is drawn with an orthographic projection; world text never is.
const ivec3 LUMA_CROSSHAIR = ivec3(252, 4, 248);
const ivec3 LUMA_CROSSHAIR_SHADOW = ivec3(63, 1, 62);
const vec2 LUMA_CORNERS[4] = vec2[](vec2(0.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0), vec2(1.0, 0.0));
const vec4 LUMA_NOTICE = vec4(1.0, 0.851, 0.4, 1.0);

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
    sphericalVertexDistance = fog_spherical_distance(Position);
    cylindricalVertexDistance = fog_cylindrical_distance(Position);
    vertexColor = Color * sample_lightmap(Sampler2, UV2);
#else
    vertexColor = Color;
#endif
    texCoord0 = UV0;

#ifdef IS_GUI
    ivec3 rgb = ivec3(round(Color.rgb * 255.0));
    if (rgb == LUMA_CROSSHAIR_SHADOW) vertexColor.a = 0.0;
    if (rgb == LUMA_CROSSHAIR) {
        vec2 gui = ceil(abs(vec2(2.0 / ProjMat[0][0], 2.0 / ProjMat[1][1])) - 0.001);
        vec2 corner = floor((gui - 15.0) / 2.0) + LUMA_CORNERS[gl_VertexID % 4] * 15.0;
        gl_Position = ProjMat * ModelViewMat * vec4(corner, Position.z, 1.0);
        vertexColor = vec4(1.0, 1.0, 1.0, Color.a);
    }
    if ((rgb.r == 7 || rgb.r == 6) && (rgb.g & 0xB0) == 0x80) {
        int calibrated = ((rgb.g & 15) << 8) | rgb.b;
        float margin = (rgb.g & 0x40) != 0 ? 5.0 : 2.0;
        float height = ceil(abs(2.0 / ProjMat[1][1]) - 0.001);
        vertexColor = rgb.r == 7 ? vec4(LUMA_NOTICE.rgb, Color.a) : vec4(0.0, 0.0, 0.0, Color.a);
        if (abs(height - float(calibrated)) <= margin) vertexColor.a = 0.0;
    }
#endif
}
