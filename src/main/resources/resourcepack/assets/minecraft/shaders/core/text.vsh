#version 330
#extension GL_ARB_separate_shader_objects : require

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
#include <minecraft:fog.glsl>
#include <minecraft:sample_lightmap.glsl>
#endif

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <lumamenu:menu.glsl>
#ifdef IS_GUI
#include <lumamenu:item_faces.glsl>
#endif

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
layout(location = 3) in ivec2 UV2;
#endif

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
uniform sampler2D Sampler2;
layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
#endif

layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec2 texCoord0;

#ifdef IS_GUI
uniform sampler2D Sampler0;
// LumaMenu item icons (BlockIcons): each face is an atlas sprite moved (face % 2048 + 33)*2000 pixels left by spaces. Its glyph
// in colour #3EEF02 is hidden; its shadow, whose RGB is the payload (marker bit, 6 page bits, size - 1: 7 bits, y + 512:
// 10 bits; the alpha is the text's opacity), is moved onto the face: corner k goes to the slot position of record row k
// (times size), its texture coordinate is offset by that row's texture pixels, and it takes the record's colour (row 4).
const uvec3 LUMA_FACE_HIDDEN = uvec3(62u, 239u, 2u);
#if LUMA_FACES > 0
uvec3 luma_rgb(ivec2 p) { return uvec3(round(texelFetch(Sampler0, p, 0).rgb * 255.0)); }
bool luma_header(ivec2 p, ivec2 dims, out ivec2 origin) {
    uvec3 mark = luma_rgb(p);
    origin = p - ivec2(mark.gb);
    if (mark.r != 218u || any(greaterThan(mark.gb, uvec2(127u))) || any(lessThan(origin, ivec2(0))) ||
            any(greaterThanEqual(origin + ivec2(128, 0), dims))) return false;
    return luma_rgb(origin + ivec2(128, 0)) == uvec3(56u, 187u, 103u);
}
bool luma_origin(out ivec2 origin) {
    ivec2 dims = textureSize(Sampler0, 0);
    if (any(lessThan(dims, ivec2(128)))) return false;
    if (luma_header(ivec2(127), dims, origin)) return true;
    for (int y = 127; y < dims.y; y += 128) for (int x = 127; x < dims.x; x += 128)
        if (luma_header(ivec2(x, y), dims, origin)) return true;
    return false;
}
float luma_scalar(ivec2 origin, int i) {
    uvec3 v = luma_rgb(origin + ivec2(i % 512, 128 + i / 512));
    return uintBitsToFloat((v.r << 24u) | (v.g << 16u) | (v.b << 8u));
}
vec4 luma_row(ivec2 origin, int i) {
    return vec4(luma_scalar(origin, i), luma_scalar(origin, i+1), luma_scalar(origin, i+2), luma_scalar(origin, i+3));
}
#endif
// LumaMenu crosshair: GUI text in colour #FC04F8 (its shadow is #3F013E) is a 15x15 glyph that a HUD plugin sends in
// the action bar. It is drawn where the vanilla crosshair sprite would be: ((guiWidth - 15) / 2, (guiHeight - 15) / 2).
const ivec3 LUMA_CROSSHAIR = ivec3(252, 4, 248);
const ivec3 LUMA_CROSSHAIR_SHADOW = ivec3(63, 1, 62);
// Glyph quads are emitted top-left, bottom-left, bottom-right, top-right; every GUI vertex belongs to a quad.
const vec2 LUMA_CORNERS[4] = vec2[](vec2(0.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0), vec2(1.0, 0.0));
// LumaMenu screen-change notice (HitSurface.notice): text #07GGBB, shadow #06GGBB, G = 1m00hhhh, B = low height byte.
// The 12-bit height is the GUI height the player calibrated on; m picks the margin (5, else 2). Drawn gold on black
// only while the current GUI height is off by more than that margin, otherwise transparent.
const vec4 LUMA_NOTICE = vec4(1.0, 0.851, 0.4, 1.0);
#endif

void main() {
    bool menuDisplay = false;
    #ifndef IS_GUI
    menuDisplay = luma_menu(Position);
    #endif
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    if (menuDisplay) gl_Position = luma_menu_project(Position);

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
    sphericalVertexDistance = fog_spherical_distance(Position);
    cylindricalVertexDistance = fog_cylindrical_distance(Position);
    if (menuDisplay) { sphericalVertexDistance = 0.0; cylindricalVertexDistance = 0.0; }
    vertexColor = Color * sample_lightmap(Sampler2, UV2);
#else
    vertexColor = Color;
#endif
    texCoord0 = UV0;

#ifdef IS_GUI
    mat4 guiProjection = ProjMat * ModelViewMat;
    #if LUMA_FACES > 0
    int localFace = int(floor((-guiProjection[3].x / guiProjection[0].x - Position.x) / 2000.0 + 0.5)) - 33;
    if (localFace >= 0 && localFace < 2048) {
        uvec4 bytes = uvec4(round(Color * 255.0));
        uint payload = (bytes.r << 16u) | (bytes.g << 8u) | bytes.b;
        if (bytes.rgb == LUMA_FACE_HIDDEN) vertexColor.a = 0.0;
        else if ((payload >> 23u) == 1u) {
            int face = int((payload >> 17u) & 63u) * 2048 + localFace;
            ivec2 dataOrigin;
            if (face >= LUMA_FACES || !luma_origin(dataOrigin)) { vertexColor.a = 0.0; return; }
            int corner = gl_VertexIndex % 4;
            float size = float(((payload >> 10u) & 127u) + 1u);
            float y = float(int(payload & 1023u) - 512);
            vec4 row = luma_row(dataOrigin, face * 20 + corner * 4);
            // The shadow sits one pixel right and down of the glyph; the sprite glyph is 8 pixels square.
            vec2 origin = vec2(Position.x + float((localFace + 33) * 2000), Position.y) - LUMA_CORNERS[corner] * 8.0 - vec2(1.0);
            gl_Position = guiProjection * vec4(origin + row.xy * size + vec2(0.0, y), Position.z, 1.0);
            texCoord0 = UV0 + row.zw / vec2(textureSize(Sampler0, 0));
            // The shadow's alpha is the text's opacity (a fading chat line): the face fades with it.
            vertexColor = luma_row(dataOrigin, face * 20 + 16) * vec4(1.0, 1.0, 1.0, Color.a);
        }
        return;
    }
    #endif
    ivec3 rgb = ivec3(round(Color.rgb * 255.0));
    if (rgb == LUMA_CROSSHAIR_SHADOW) vertexColor.a = 0.0;
    if (rgb == LUMA_CROSSHAIR) {
        // The GUI orthographic projection spans width/scale x height/scale; the game rounds those sizes up.
        vec2 gui = ceil(abs(vec2(2.0 / ProjMat[0][0], 2.0 / ProjMat[1][1])) - 0.001);
        vec2 corner = floor((gui - 15.0) / 2.0) + LUMA_CORNERS[gl_VertexIndex % 4] * 15.0;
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
