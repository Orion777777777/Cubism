#ifndef MINECRAFT_SAMPLE_LIGHTMAP_GLSL
#define MINECRAFT_SAMPLE_LIGHTMAP_GLSL

// Cubism: the lightmap can be the one of the camera over, for each face of the cube, its own and the ones across its +X,
// -X, +Z and -Z edges, 16 rows each. The bits that the light leaves free then say the face of an entity, a block entity
// or a particle, its nearer edges in x and in z and their weights (see FaceLightmaps#tag), so it blends toward the
// diagonals as the terrain does.
vec4 cubism_row(sampler2D lightMap, vec2 coord, int slot, int maps) {
    return texture(lightMap, vec2(coord.x, (coord.y + float(min(slot, maps - 1))) / float(maps)));
}

vec4 sample_lightmap(sampler2D lightMap, ivec2 uv) {
    vec2 coord = clamp(((uv & 0xFF) / 256.0) + 0.5 / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    int maps = textureSize(lightMap, 0).y / 16;
    int face = (uv.y >> 8) & 7;
    if (maps <= 1 || face == 0) {
        return cubism_row(lightMap, coord, 0, max(maps, 1));
    }
    int base = 1 + (face - 1) * 5;
    float wx = float((uv.x >> 8) & 31) / 62.0;
    float wz = float(((uv.x >> 13) & 7) | (((uv.y >> 13) & 3) << 3)) / 62.0;
    // The face keeps what the nearer edge leaves it, as in the terrain shader.
    float own = 1.0 - max(wx, wz);
    vec4 light = cubism_row(lightMap, coord, base, maps) * own
        + cubism_row(lightMap, coord, base + 1 + ((uv.y >> 11) & 1), maps) * wx
        + cubism_row(lightMap, coord, base + 3 + ((uv.y >> 12) & 1), maps) * wz;
    return light / (own + wx + wz);
}

#endif
