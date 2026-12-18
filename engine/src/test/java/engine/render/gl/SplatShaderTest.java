package engine.render.gl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.jogamp.opengl.GL3;

import engine.ecs.Scene;
import engine.render.Material;
import engine.render.MeshRenderer;
import engine.render.NullRenderBackend;
import engine.render.TextureOptions;
import engine.resources.ResourceManager;
import engine.terrain.Heightfield;
import engine.terrain.SplatRule;
import engine.terrain.Terrain;

/** The built-in terrain splat shader: resolves, declares what the engine sets, fits in GL 3.3's sampler limits. */
class SplatShaderTest {
  /** GL 3.3's guaranteed GL_MAX_TEXTURE_IMAGE_UNITS (per stage). */
  private static final int GL33_UNITS_PER_STAGE = 16;
  private static final Pattern UNIFORM = Pattern.compile("(?m)^\\s*uniform\\s+(\\w+)\\s+(\\w+)");

  /** Uniform name -> GLSL type, of an expanded source. */
  private static Map<String, String> uniforms(String text) {
    final var out = new LinkedHashMap<String, String>();
    UNIFORM.matcher(text).results().forEach(m -> out.put(m.group(2), m.group(1)));
    return out;
  }

  private static TreeSet<String> samplers(Map<String, String> uniforms) {
    final var out = new TreeSet<String>();
    uniforms.forEach((name, type) -> {
      if (type.startsWith("sampler")) {
        out.add(name);
      }
    });
    return out;
  }

  @Test
  void resolvesAndDeclaresEveryUniformTheEngineSets() {
    final var e = ShaderIncludes.expand(Terrain.SPLAT_SHADER, ShaderProgram::read);
    assertTrue(e.text().startsWith("#version 330 core"));
    assertFalse(Pattern.compile("(?m)^\\s*#\\s*include").matcher(e.text()).find());
    assertTrue(e.files().contains("shaders/lib/lighting.glsl"));
    assertFalse(e.files().contains("shaders/lib/surface.glsl"), "the standard material's textures are left out");
    final var declared = uniforms(e.text());

    // what Terrain puts in the material's params
    final var settings = new Terrain.Settings();
    final var res = new ResourceManager(new NullRenderBackend());
    settings.splat = new Terrain.Splat().layer(res.white(), SplatRule.everywhere());
    final var scene = new Scene();
    Terrain.build(scene, res, Heightfield.generate(9, 9, 1f, (x, z) -> 0f), new Material(), settings, "t");
    scene.flush();
    final var material = scene.components(MeshRenderer.class).get(0).material; // the terrain's copy
    assertEquals(9, material.params.size());
    for (final String name : material.params.values().keySet()) {
      assertTrue(declared.containsKey(name), "declares " + name);
    }
    assertEquals("sampler2D", declared.get(Terrain.SPLAT_MAP_PARAM));
    for (final String layer : Terrain.SPLAT_LAYER_PARAMS) {
      assertEquals("sampler2D", declared.get(layer));
    }
    assertEquals("float", declared.get("uTextureSize"));
    assertEquals("float", declared.get("uSpacing"));
    assertEquals("int", declared.get("uColumns"));
    assertEquals("int", declared.get("uRows"));
    // the material uniforms it reads are the ones the renderer sets on every main-pass program (surface.glsl's)
    final var surface = uniforms(ShaderIncludes.expand("shaders/basic.frag", ShaderProgram::read).text());
    for (final var u : declared.entrySet()) {
      if (!material.params.values().containsKey(u.getKey())) {
        assertEquals(surface.get(u.getKey()), u.getValue(), "set by the renderer: " + u.getKey());
      }
    }
  }

  @Test
  void theSplatMaterialNeedsAtMostSixteenSamplerUnits() {
    final var fragment = samplers(uniforms(ShaderIncludes.expand(Terrain.SPLAT_SHADER, ShaderProgram::read).text()));
    final var vertex = samplers(uniforms(ShaderIncludes.expand("shaders/basic.vert", ShaderProgram::read).text()));
    final var all = new TreeSet<String>(fragment);
    all.addAll(vertex);
    // lighting: 2 shadow maps, irradiance, prefiltered, BRDF, 4 probes; vertex: joints; own: splat map, 4 layers
    assertEquals(9 + 5, fragment.size(), fragment.toString());
    assertTrue(all.size() <= GL33_UNITS_PER_STAGE, "distinct sampler units " + all.size() + ": " + all);
    assertTrue(fragment.size() <= GL33_UNITS_PER_STAGE);
    assertTrue(vertex.size() <= GL33_UNITS_PER_STAGE);
  }

  @Test
  void textureOptionsBecomeTheseGlSettings() {
    assertEquals(GL3.GL_LINEAR, GlTexture.minFilter(TextureOptions.DATA_CLAMPED), "no mipmap blur");
    assertEquals(GL3.GL_CLAMP_TO_EDGE, GlTexture.wrap(TextureOptions.DATA_CLAMPED), "no bleeding over the edges");
    assertEquals(GL3.GL_RGBA8, GlTexture.internalFormat(TextureOptions.DATA_CLAMPED));
    assertEquals(GL3.GL_LINEAR_MIPMAP_LINEAR, GlTexture.minFilter(TextureOptions.COLOR));
    assertEquals(GL3.GL_REPEAT, GlTexture.wrap(TextureOptions.COLOR));
    assertEquals(GL3.GL_SRGB8_ALPHA8, GlTexture.internalFormat(TextureOptions.COLOR));
    assertEquals(GL3.GL_LINEAR_MIPMAP_LINEAR, GlTexture.minFilter(TextureOptions.DATA));
    assertEquals(GL3.GL_REPEAT, GlTexture.wrap(TextureOptions.DATA));
    assertEquals(GL3.GL_RGBA8, GlTexture.internalFormat(TextureOptions.DATA));
  }
}
