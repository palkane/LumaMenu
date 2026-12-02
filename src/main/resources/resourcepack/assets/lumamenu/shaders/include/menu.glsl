// LumaMenu enhanced mode.
// The server sends each menu point m (camera-plane units, x right, y up, z = -depth) as
//     view = LUMA_GAIN * m + vec3(0, 0, -LUMA_LIFT)
// i.e. tens of kilometres straight ahead, where nothing the world draws can be. Vertices in that band are
// mapped back to m and drawn with an orthographic camera plane; everything else is left to vanilla.
// Must match DisplayRenderer.MENU_GAIN / MENU_LIFT. Depths 0..64 fill the band; nothing else may use it.
const float LUMA_GAIN = 131072.0;
const float LUMA_LIFT = 65536.0;
const float LUMA_DEEPEST = 64.0;
// Enhanced-mode ItemDisplays with this brightness override (block 14, sky 15) are lit like the inventory
// (DisplayRenderer.LIT_LIGHT). Compatible mode never depends on these shaders: shader packs replace them.
const ivec2 LUMA_LIT_LIGHT = ivec2(14 << 4, 15 << 4);

vec3 luma_carried(vec3 position) {
    return (ModelViewMat * vec4(position, 1.0)).xyz;
}

// Menu point of a carried vertex.
vec3 luma_point(vec3 carried) {
    return vec3(carried.xy, carried.z + LUMA_LIFT) / LUMA_GAIN;
}

bool luma_menu(vec3 position) {
    // GUI and inventory draws use an orthographic projection and are never menu geometry.
    if (ProjMat[3][3] != 0.0) return false;
    float ahead = -luma_carried(position).z;
    return ahead >= LUMA_LIFT && ahead <= LUMA_LIFT + LUMA_GAIN * LUMA_DEEPEST;
}

bool luma_lit(ivec2 light) {
    return light == LUMA_LIT_LIGHT;
}

vec4 luma_menu_project(vec3 position) {
    vec3 point = luma_point(luma_carried(position));
    // Nearer layers win the depth test on reversed (26.3) and forward depth alike: depth 0 maps to the near end.
    float depth = 1.0 + point.z / (2.0 * LUMA_DEEPEST);
    #ifndef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    depth = depth * 2.0 - 1.0;
    #endif
    // The player's current FOV scales the camera plane; perspective is dropped.
    return vec4(ProjMat[0][0] * point.x, ProjMat[1][1] * point.y, depth, 1.0);
}

// Menu point for the fragment's face normal (menu_light.glsl), carried in the overlay varying with w = -2.
vec4 luma_menu_view(vec3 position) {
    return vec4(luma_point(luma_carried(position)), -2.0);
}
