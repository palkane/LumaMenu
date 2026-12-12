#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    // The GUI clears world depth. Save the near rig (compatible) and the projected band (enhanced) first.
    float depth = texture(DepthSampler, texCoord).r;
    bool menu = depth >= 0.18 && depth < 1.0;
    fragColor = vec4(texture(InSampler, texCoord).rgb, menu ? 252.0 / 255.0 : 1.0);
    // A frame signature keeps ordinary screens with incidental alpha 252 on the vanilla path.
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    if (pixel == ivec2(2, 2)) fragColor.a = 37.0 / 255.0;
    if (pixel == ivec2(4, 2)) fragColor.a = 173.0 / 255.0;
}
