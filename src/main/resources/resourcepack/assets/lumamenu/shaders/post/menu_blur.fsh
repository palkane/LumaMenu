#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>

uniform sampler2D InSampler;
uniform sampler2D SharpSampler;
layout(std140) uniform SamplerInfo {
    vec2 OutSize;
    vec2 InSize;
};
layout(std140) uniform BlurConfig {
    vec2 BlurDir;
    float Radius;
};
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec4 sharp = texture(SharpSampler, texCoord);
    if (round(sharp.a * 255.0) == 252.0
            && all(greaterThan(textureSize(SharpSampler, 0), ivec2(4, 2)))
            && round(texelFetch(SharpSampler, ivec2(2, 2), 0).a * 255.0) == 37.0
            && round(texelFetch(SharpSampler, ivec2(4, 2), 0).a * 255.0) == 173.0) {
        fragColor = vec4(sharp.rgb, 1.0);
        return;
    }
    // Same bilinear tap positions and final half weight as the 26.3 vertical box filter.
    vec2 stepUV = BlurDir / InSize;
    float radius = Radius >= 0.5 ? round(Radius) : float(MenuBlurRadius);
    vec4 sum = vec4(0.0);
    for (float i = 0.5 - radius; i <= radius; i += 2.0)
        sum += texture(InSampler, texCoord + stepUV * i);
    fragColor = (sum + 0.5 * texture(InSampler, texCoord + stepUV * radius)) / (radius + 0.5);
}
