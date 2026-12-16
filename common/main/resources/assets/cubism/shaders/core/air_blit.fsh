#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 air = texture(InSampler, texCoord);
    float luma = max(air.r, max(air.g, air.b));
    float jitter = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    float dither = (jitter - 0.5) / 255.0 * clamp(luma * 32.0, 0.0, 1.0);
    fragColor = vec4(max(air.rgb + dither, 0.0), air.a);
}