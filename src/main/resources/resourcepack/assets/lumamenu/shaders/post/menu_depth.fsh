#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>

uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = texture(InSampler, texCoord);
    if (MenuBlurRadius < 1) return;
    // The GUI clears world depth. Save the near rig (compatible) and the projected band (enhanced) first.
    float depth = texture(DepthSampler, texCoord).r;
    bool menu = depth >= 0.18 && depth < 1.0;
    // HUD source-over leaves alpha 1 invariant: a + (1 - a) * 1 = 1, even as chat fades.
    fragColor.a = menu ? 1.0 : 0.5;
    // Mirror the signature so covering a corner cannot invalidate the whole frame.
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    ivec2 corner = min(pixel, textureSize(InSampler, 0) - 1 - pixel);
    if (corner == ivec2(2, 2)) fragColor.a = 0.125;
    if (corner == ivec2(4, 2)) fragColor.a = 0.375;
}
