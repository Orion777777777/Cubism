#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>

// Inputs, packed into the transform uniforms by CubeSky:
//   TextureMat: columns 0-2 turn the camera face frame into the cube frame. Column 3 is the camera position in the
//               cube frame, and in w the local time at the camera.
//   ColorModulator: x the cube radius, y the brightest stars of the day, z how far the camera is into orbit, 0 to 1, w the sky fog distance of the planet.
//   ModelOffset: the direction toward the sun in the cube frame.
// Sampler0 holds the vanilla colors over one day: row 0 the sky color with the star brightness in alpha, row 1 the
// fog color, row 2 the sunrise and sunset glow with its strength in alpha.
uniform sampler2D Sampler0;

layout(location = 0) in vec3 faceDirection;

layout(location = 0) out vec4 fragColor;

const float DAY = 24000.0;
const float PI = 3.14159265;
// The rounded edges of the cube surface have this radius, as in CubeTime.
const float EDGE = 32.0;
// The air ends this high above the surface, at the build limit.
const float TOP = 256.0;
const float SCALE_HEIGHT = 48.0;
const float DENSITY = 0.15;
// Where the sun stays lower than this at its highest, as a sine, the time follows the height of the sun as if it rose
// this high. Same as CORNER_REACH in CubeTime.java.
const float CORNER_REACH = 0.5;
const vec3 AXIS = vec3(0.57735027);
// The colors of the morning and the afternoon blend where the sun turns from rising to setting, while the sun moves
// across the surface this slowly or slower. Over the middle of a face that is the 14 degrees around noon and midnight,
// where the two colors are nearly the same.
const float SIDE_BLEND = 0.2;
const int STEPS = 48;
// The color of the air changes slowly along a ray, so it is read once every AIR_INTERVAL steps and kept between. 1 reads
// it at every step, as before. The step that reaches the ground always reads it, as it carries the rest of the light.
const int AIR_INTERVAL = 4;
// The rest of the light is under this once the air is thick enough, and the remaining steps can no longer be seen.
const float OPAQUE = 0.004;

// Forms of the constants above that a multiplication can use in place of a division or an exp.
const float LOG2E = 1.4426950408889634;
const float INV_DAY = 1.0 / DAY;
const float INV_STEPS = 1.0 / float(STEPS);
const float RISE_PER_RADIAN = 12000.0 / PI;
const float NEG_K_HEIGHT = -LOG2E / SCALE_HEIGHT;   // exp(-h / SCALE_HEIGHT) == exp2(h * NEG_K_HEIGHT)
const float NEG_DENSITY_LOG2E = -DENSITY * LOG2E;   // exp(-DENSITY * x) == exp2(x * NEG_DENSITY_LOG2E)
const float TOP_DENSITY = exp2(TOP * NEG_K_HEIGHT);
const float INV_ONE_MINUS_TOP = 1.0 / (1.0 - TOP_DENSITY);

// The mean density of the air over a stretch of ray whose height over the surface goes in a straight line from h0 to h1.
// The density falls with the height as an exp, so the mean over the stretch is the integral of that exp, not its value
// at one point. Every pixel of a stretch gets the same answer, so there is no noise to hide and no jitter.
float meanDensity(float h0, float h1) {
    float lo = min(h0, h1);
    float hi = max(h0, h1);
    if (lo >= TOP) {
        return 0.0;
    }
    float span = hi - lo;
    if (span < 1.0E-3) {
        return (exp2(max(0.5 * (lo + hi), 0.0) * NEG_K_HEIGHT) - TOP_DENSITY) * INV_ONE_MINUS_TOP;
    }
    float invSpan = 1.0 / span;
    float mean = 0.0;
    // Under the surface the density is that of the ground, 1.
    if (lo < 0.0) {
        mean += (min(hi, 0.0) - lo) * invSpan;
    }
    float aH = max(lo, 0.0);
    float bH = min(hi, TOP);
    if (bH > aH) {
        // The density goes to zero at the top, so the end of the air has no edge.
        float expInt = (exp2(aH * NEG_K_HEIGHT) - exp2(bH * NEG_K_HEIGHT)) * SCALE_HEIGHT;
        mean += (expInt - TOP_DENSITY * (bH - aH)) * INV_ONE_MINUS_TOP * invSpan;
    }
    return mean;
}

void main() {
#ifdef SPACE
    fragColor = vec4(0.0, 0.0, 0.0, 1.0);
#else
    vec3 view = normalize(faceDirection);
    vec3 direction = mat3(TextureMat) * view;
    vec3 camera = TextureMat[3].xyz;
    float inner = ColorModulator.x - EDGE;
    float starMax = ColorModulator.y;
    vec3 sun = ModelOffset;
    // The fog values of vanilla belong to the camera and change with the face under it, so they turn into the same
    // value for the whole planet as the camera rises.
    float skyEnd = mix(FogSkyEnd, ColorModulator.w, ColorModulator.z);
    float fogAlpha = mix(FogColor.a, 1.0, ColorModulator.z);
    vec3 sunMotion = cross(AXIS, sun);

    // The fog color of vanilla at the camera has extra tints, such as the blend toward the sky at a short render
    // distance, which also go onto the fog of the other times.
    // From orbit it goes away: the fog of vanilla then belongs to one face and would tint the whole planet with it.
    vec3 fogTint = (FogColor.rgb - texture(Sampler0, vec2(TextureMat[3].w * INV_DAY, 0.5)).rgb) * (1.0 - ColorModulator.z);

    vec3 q0 = camera - clamp(camera, -inner, inner);
    float ground = min(-48.0, length(q0) - EDGE - 16.0);

    // The steps span only the part of the ray inside the box around the air. A fixed span of the cube diagonal grew
    // with the size of the cube: on a cube 65536 blocks across the first step was 50 blocks long, so a ray going up
    // took two or three samples in the air, and the jitter showed as grain.
    float outer = inner + EDGE + TOP;
    vec3 invDir = 1.0 / mix(direction, vec3(1.0E-6), lessThan(abs(direction), vec3(1.0E-6)));
    vec3 t0 = (-outer - camera) * invDir;
    vec3 t1 = (outer - camera) * invDir;
    vec3 tNear = min(t0, t1);
    vec3 tFar = max(t0, t1);
    float near = max(max(tNear.x, tNear.y), max(tNear.z, 0.0));
    float exit = min(min(tFar.x, tFar.y), tFar.z);
    // A ray near the horizon crosses a whole face before it meets the ground, and its last steps were thousands of
    // blocks long there. The span also ends where the ray goes into the core box, which lies under the rounded surface
    // everywhere, so the terrain hides all air past it.
    vec3 g0 = (-inner - camera) * invDir;
    vec3 g1 = (inner - camera) * invDir;
    vec3 gNear = min(g0, g1);
    vec3 gFar = max(g0, g1);
    float hit = max(max(gNear.x, gNear.y), gNear.z);
    if (hit > near && hit < min(min(gFar.x, gFar.y), gFar.z)) {
        exit = min(exit, hit);
    }
    float far = max(exit - near, 0.0);
    float transmittance = 1.0;
    float starlight = 0.0;
    vec3 color = vec3(0.0);
    float previous = 0.0;
    float invStarMax = 1.0 / starMax;
    vec4 sky = vec4(0.0);
    vec3 air = vec3(0.0);
    // The height at the start of the first step, where the span begins. Each step then ends where the next one starts.
    vec3 pStart = camera + direction * near;
    vec3 qStart = pStart - clamp(pStart, -inner, inner);
    float heightBefore = length(qStart) - EDGE;
    for (int i = 1; i <= STEPS; i++) {
        // Short steps near the camera, where the air is thick and the colors change.
        float f = float(i) * INV_STEPS;
        float distance = far * f * f;
        float step = distance - previous;
        vec3 p = camera + direction * (near + distance);
        previous = distance;

        vec3 q = p - clamp(p, -inner, inner);
        // One inversesqrt, and the length and the normal follow with multiplications.
        float d2 = dot(q, q);
        float rInv = inversesqrt(d2);
        float r = d2 > 0.0 ? d2 * rInv : 0.0;
        float height = r - EDGE;
        bool underGround = height < ground;

        if (underGround || (i - 1) % AIR_INTERVAL == 0) {
            vec3 normal = d2 > 0.0 ? q * rInv : vec3(0.0, 1.0, 0.0);

            // The local time is the vanilla time with the same height of the sun over this bit of air, against the
            // highest it gets there, as in CubeTime.offsetTicks.
            float sunDot = dot(sun, normal);
            float axial = dot(AXIS, normal);
            float reach = max(sqrt(max(1.0 - axial * axial, 0.0)), CORNER_REACH);
            float rise = acos(clamp(sunDot / reach, -1.0, 1.0)) * RISE_PER_RADIAN;
            // Near the two corners on the axis of the sun, the sun stays lower than CORNER_REACH, its highest is not
            // noon, and the time flips there from morning to afternoon. The colors of the two sides blend across the
            // flip. At the corners the sun circles the horizon, and the air keeps the mean of the two.
            float morning = smoothstep(-SIDE_BLEND, SIDE_BLEND, dot(sunMotion, normal));
            float u = (morning >= 0.5 ? 6000.0 - rise : 6000.0 + rise) * INV_DAY;
            sky = textureLod(Sampler0, vec2(u, 1.0 / 6.0), 0.0);
            vec3 fog = textureLod(Sampler0, vec2(u, 0.5), 0.0).rgb;
            // Vanilla tints the fog with the glow by how much the view looks toward the sun along the horizon. Here that
            // is the horizon of the surface under this bit of air.
            vec4 glow = textureLod(Sampler0, vec2(u, 5.0 / 6.0), 0.0);
            float otherSide = min(morning, 1.0 - morning);
            if (otherSide > 0.0) {
                float v = (morning >= 0.5 ? 6000.0 + rise : 6000.0 - rise) * INV_DAY;
                sky = mix(sky, textureLod(Sampler0, vec2(v, 1.0 / 6.0), 0.0), otherSide);
                fog = mix(fog, textureLod(Sampler0, vec2(v, 0.5), 0.0).rgb, otherSide);
                glow = mix(glow, textureLod(Sampler0, vec2(v, 5.0 / 6.0), 0.0), otherSide);
            }
            vec3 sunAlong = sun - normal * sunDot;
            float sunAlongSq = dot(sunAlong, sunAlong);
            float toSun = sunAlongSq > 1.0E-8 ? max(dot(direction, sunAlong * inversesqrt(sunAlongSq)), 0.0) : 0.0;
            fog = max(mix(fog, glow.rgb, toSun * glow.a) + fogTint, 0.0);
            // Vanilla draws the sky as a disc 16 blocks over the camera, faded into the fog by distance, so the sky turns
            // to fog toward the horizon. Here the horizon is that of the surface under this bit of air, so the haze bends
            // over the edges with the air.
            float elevation = dot(direction, normal);
            float haze = elevation <= 0.0 ? 1.0 : clamp(16.0 / (elevation * skyEnd), 0.0, 1.0);
            air = mix(sky.rgb, fog, haze * fogAlpha);
        }

        float opacity = 1.0;
        if (!underGround) {
            // The air of the step is that between the height where it starts and the one where it ends.
            float optical = DENSITY * meanDensity(heightBefore, height) * step;
            opacity = 1.0 - exp2(optical * -LOG2E);
        }
        heightBefore = height;
        float weight = transmittance * opacity;
        color += weight * air;
        starlight += weight * sky.a * invStarMax;
        transmittance -= weight;
        if (underGround || transmittance < OPAQUE) {
            break;
        }
    }
    // The stars under the air were drawn at the brightest of the day. The alpha dims them to the vanilla brightness of
    // the air they shine through, and leaves them full in space.
    fragColor = vec4(color, 1.0 - transmittance - starlight);
#endif
}
