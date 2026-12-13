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

bool signatureAt(ivec2 start, int stepX) {
    return abs(texelFetch(SharpSampler, start, 0).a - 0.125) < 0.01
        && abs(texelFetch(SharpSampler, start + ivec2(stepX, 0), 0).a - 0.375) < 0.01;
}

bool menuFrame() {
    ivec2 hi = textureSize(SharpSampler, 0) - 3;
    return hi.x >= 6 && hi.y >= 2
        && (signatureAt(ivec2(2, 2), 2) || signatureAt(hi, -2)
         || signatureAt(ivec2(hi.x, 2), -2) || signatureAt(ivec2(2, hi.y), 2));
}

void main() {
    bool marked = menuFrame();
    vec4 sharp = texture(SharpSampler, texCoord);
    if (marked && sharp.a > 0.998) {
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
    if (marked) fragColor.a = 1.0;
}
