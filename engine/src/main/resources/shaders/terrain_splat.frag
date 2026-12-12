#version 330 core

// The built-in terrain splat shader (Terrain.Settings.splat): up to four layer textures, each tiled by the chunk uv
// (metres / Terrain.Settings.textureSize), blended by the weights of a SplatMap, lit like the standard material.
//
// It includes only lighting.glsl, not surface.glsl: the standard material's six textures are not sampled, so the
// program needs the lighting's 9 samplers (+ the vertex shader's joint buffer) and its own 5, 15 units in all.
// The material's colour (a tint), lighting model and parameters still apply; its texture and maps do not.
#include "lib/lighting.glsl"

uniform sampler2D uSplat;           // SplatMap: r, g, b, a = weights of layers 0..3 (data, clamped, no mipmaps)
uniform sampler2D uLayer0;          // layer textures (sRGB colour, repeating); unused layers are white, weight 0
uniform sampler2D uLayer1;
uniform sampler2D uLayer2;
uniform sampler2D uLayer3;
uniform float uTextureSize;         // metres one repeat of a layer covers (the chunk uv's unit)
uniform float uSpacing;             // metres between heightfield samples
uniform int uColumns;               // heightfield samples along x (splat map width)
uniform int uRows;                  // heightfield samples along z (splat map height)

// The material's lighting parameters (set by the renderer for every main-pass program, as in surface.glsl).
uniform vec4 uColor;                // linear tint
uniform vec3 uEmissive;
uniform float uSpecular;
uniform float uShininess;
uniform int uUnlit;
uniform int uPbr;
uniform float uMetallic;
uniform float uRoughness;
uniform float uReflectance;
uniform vec3 uMaterialAmbient;

// Chunk uv -> splat map uv: texel centres at the samples (see SplatMap).
vec2 splatUv(vec2 uv) {
  return (uv * uTextureSize / uSpacing + 0.5) / vec2(uColumns, uRows);
}

// sum(w[i] * layer[i]) over the four layers.
vec3 blendLayers(vec4 w, vec2 uv) {
  return w.r * texture(uLayer0, uv).rgb + w.g * texture(uLayer1, uv).rgb + w.b * texture(uLayer2, uv).rgb
      + w.a * texture(uLayer3, uv).rgb;
}

void main() {
  vec4 w = texture(uSplat, splatUv(vUv));
  Surface s = defaultSurface();
  s.albedo = blendLayers(w, vUv) * uColor.rgb;
  s.emissive = uEmissive;
  s.specular = uSpecular;
  s.shininess = uShininess;
  s.unlit = uUnlit == 1;
  s.pbr = uPbr == 1;
  s.metallic = uMetallic;
  s.roughness = uRoughness;
  s.reflectance = uReflectance;
  s.ambient = uMaterialAmbient;
  shade(s);
}
