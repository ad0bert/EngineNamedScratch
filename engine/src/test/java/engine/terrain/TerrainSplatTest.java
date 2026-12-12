package engine.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import engine.ecs.Scene;
import engine.render.GpuMesh;
import engine.render.GpuTexture;
import engine.render.ImageData;
import engine.render.Material;
import engine.render.MeshData;
import engine.render.MeshRenderer;
import engine.render.RenderBackend;
import engine.render.TextureOptions;
import engine.resources.ResourceManager;

/** {@link Terrain.Settings#splat}: the material, the splat map texture and the shader's uv mapping, headless. */
class TerrainSplatTest {
  /** A texture created through the backend, with what was asked for. */
  record Created(GpuTexture texture, ImageData image, TextureOptions options) {
  }

  private final List<Created> created = new ArrayList<>();
  private final GpuTexture white = () -> {
  };

  /** Hands out mesh handles and records every texture created with options. */
  private ResourceManager resources() {
    final RenderBackend backend = (RenderBackend) java.lang.reflect.Proxy.newProxyInstance(
        TerrainSplatTest.class.getClassLoader(), new Class<?>[] { RenderBackend.class }, (proxy, m, args) -> switch (m
            .getName()) {
        case "createMesh" -> new GpuMesh() {
          @Override
          public MeshData data() {
            return (MeshData) args[0];
          }

          @Override
          public int id() {
            return System.identityHashCode(this);
          }

          @Override
          public void dispose() {
          }
        };
        case "createTexture" -> {
          final GpuTexture t = () -> {
          };
          final var options = args[1] instanceof TextureOptions o ? o
              : (Boolean) args[1] ? TextureOptions.COLOR : TextureOptions.DATA;
          this.created.add(new Created(t, (ImageData) args[0], options));
          yield t;
        }
        case "whiteTexture" -> this.white;
        case "hashCode" -> System.identityHashCode(proxy);
        case "equals" -> proxy == args[0];
        default -> null;
        });
    return new ResourceManager(backend);
  }

  private static GpuTexture texture() {
    return () -> {
    };
  }

  /** Hills with flat and steep parts, so both layers get weight. */
  private static Heightfield hills() {
    return Heightfield.generate(41, 25, 1f, (x, z) -> 6f * Heightfield.fbm(x, z, 0.08f, 3, 3L) + 0.4f * x);
  }

  private static final SplatRule GRASS = SplatRule.everywhere();
  private static final SplatRule ROCK = SplatRule.slope(25f, 90f, 10f);

  @Test
  void everyChunkUsesTheSplatShaderTheMapAndTheLayers() {
    final var res = resources();
    final var scene = new Scene();
    final var field = hills();
    final var grass = texture();
    final var rock = texture();
    final var settings = new Terrain.Settings();
    settings.chunkCells = 16;
    settings.textureSize = 5f;
    settings.splat = new Terrain.Splat().layer(grass, GRASS).layer(rock, ROCK);
    final var material = new Material().pbr(0f, 0.9f);
    Terrain.build(scene, res, field, material, settings, "hills");
    scene.flush();

    final var chunks = scene.components(MeshRenderer.class);
    assertEquals(6, chunks.size());
    for (final var chunk : chunks) {
      assertSame(material, chunk.material);
      assertEquals(Terrain.SPLAT_SHADER, chunk.material.fragmentShader);
      assertNull(chunk.material.vertexShader, "the engine's vertex shader");
    }
    // one texture made: the splat map, of these rules, as clamped data without mipmaps
    assertEquals(1, this.created.size());
    final var map = this.created.get(0);
    assertEquals(TextureOptions.DATA_CLAMPED, map.options());
    assertFalse(map.options().srgb());
    assertTrue(map.options().clamp());
    assertFalse(map.options().mipmaps());
    final var expected = SplatMap.build(field, GRASS, ROCK);
    assertEquals(field.columns(), map.image().width());
    assertEquals(field.rows(), map.image().height());
    assertArrayEquals(expected.rgba(), map.image().rgba());

    final var p = material.params;
    assertSame(map.texture(), p.get(Terrain.SPLAT_MAP_PARAM));
    assertSame(grass, p.get("uLayer0"));
    assertSame(rock, p.get("uLayer1"));
    assertSame(this.white, p.get("uLayer2"), "unused layers are white (weight 0)");
    assertSame(this.white, p.get("uLayer3"));
    assertEquals(5f, p.get("uTextureSize"), "each layer tiled by Settings.textureSize");
    assertEquals(1f, p.get("uSpacing"));
    assertEquals(41, p.get("uColumns"));
    assertEquals(25, p.get("uRows"));
  }

  @Test
  void withoutTheOptionNothingChanges() {
    final var res = resources();
    final var scene = new Scene();
    final var material = new Material();
    Terrain.build(scene, res, hills(), material, new Terrain.Settings(), "plain");
    assertNull(material.fragmentShader);
    assertTrue(material.params.isEmpty());
    assertTrue(this.created.isEmpty());
  }

  @Test
  void layersAreCheckedEarly() {
    final var splat = new Terrain.Splat();
    assertThrows(NullPointerException.class, () -> splat.layer(null, GRASS));
    assertThrows(NullPointerException.class, () -> splat.layer(texture(), null));
    for (int i = 0; i < SplatMap.MAX_LAYERS; i++) {
      splat.layer(texture(), GRASS);
    }
    assertThrows(IllegalStateException.class, () -> splat.layer(texture(), GRASS));
    assertEquals(4, splat.textures().size());
    assertThrows(UnsupportedOperationException.class, () -> splat.rules().clear());

    final var settings = new Terrain.Settings();
    settings.splat = new Terrain.Splat();
    final var scene = new Scene();
    assertThrows(IllegalArgumentException.class,
        () -> Terrain.build(scene, resources(), hills(), new Material(), settings, "empty"));
    assertTrue(scene.entities().isEmpty(), "nothing added on failure");
  }

  // --- criterion 4: the shader's formula, on the CPU ---

  /** {@code splatUv} of terrain_splat.frag: chunk uv -> splat map uv. */
  private static float[] splatUv(float u, float v, float textureSize, float spacing, int columns, int rows) {
    return new float[] { (u * textureSize / spacing + 0.5f) / columns, (v * textureSize / spacing + 0.5f) / rows };
  }

  /** GL's linear filter with clamp-to-edge, no mipmaps: the weights (0..1) at texture coordinate (s, t). */
  private static float[] sampleLinearClamped(ImageData image, float s, float t) {
    final float x = s * image.width() - 0.5f;
    final float y = t * image.height() - 0.5f;
    final int x0 = (int) Math.floor(x);
    final int y0 = (int) Math.floor(y);
    final float fx = x - x0;
    final float fy = y - y0;
    final float[] out = new float[4];
    for (int k = 0; k < 4; k++) {
      final float a = texel(image, x0, y0, k);
      final float b = texel(image, x0 + 1, y0, k);
      final float c = texel(image, x0, y0 + 1, k);
      final float d = texel(image, x0 + 1, y0 + 1, k);
      out[k] = (a + (b - a) * fx) * (1f - fy) + (c + (d - c) * fx) * fy;
    }
    return out;
  }

  private static float texel(ImageData image, int c, int r, int channel) {
    final int cc = Math.max(0, Math.min(image.width() - 1, c));
    final int rr = Math.max(0, Math.min(image.height() - 1, r));
    return (image.rgba()[(rr * image.width() + cc) * 4 + channel] & 0xFF) / 255f;
  }

  @Test
  void theShadersUvMappingHitsTheTexelOfEachSample() throws IOException {
    final String glsl;
    try (InputStream in = TerrainSplatTest.class.getClassLoader().getResourceAsStream(Terrain.SPLAT_SHADER)) {
      // a Windows checkout may give the shader CRLF line endings
      glsl = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
    // the reference below is the shader's formula
    assertTrue(glsl.contains("return (uv * uTextureSize / uSpacing + 0.5) / vec2(uColumns, uRows);"), glsl);
    assertTrue(glsl.contains("w.r * texture(uLayer0, uv).rgb + w.g * texture(uLayer1, uv).rgb + w.b * texture(uLayer2,"
        + " uv).rgb\n      + w.a * texture(uLayer3, uv).rgb"), glsl);

    final var field = Heightfield.generate(33, 21, 1.5f, (x, z) -> 4f * Heightfield.fbm(x, z, 0.1f, 3, 7L) + 0.3f * z);
    final var rules = List.of(SplatRule.height(Float.NEGATIVE_INFINITY, 2f, 1f), SplatRule.everywhere().withHeight(
        2f, Float.POSITIVE_INFINITY, 1f), SplatRule.slope(30f, 90f, 8f), SplatRule.height(6f, 100f, 2f));
    final var map = SplatMap.build(field, rules);
    final float textureSize = 3f;
    // the whole field as one chunk, so every sample is a vertex with the uv the terrain gives it
    final var mesh = Terrain.chunkMesh(field, 0, 0, field.columns() - 1, field.rows() - 1, 1, textureSize, 0f);
    final float[][] layers = { { 0.9f, 0.8f, 0.3f }, { 0.2f, 0.6f, 0.1f }, { 0.5f, 0.5f, 0.5f }, { 1f, 1f, 1f } };
    final int[][] samples = { { 16, 10 }, { 0, 10 }, { 32, 20 } }; // centre, edge, corner
    for (final int[] sample : samples) {
      final int c = sample[0];
      final int r = sample[1];
      final int vertex = r * field.columns() + c;
      final float u = mesh.vertices()[vertex * MeshData.FLOATS_PER_VERTEX + 6];
      final float v = mesh.vertices()[vertex * MeshData.FLOATS_PER_VERTEX + 7];
      final float[] st = splatUv(u, v, textureSize, field.spacing(), field.columns(), field.rows());
      final float[] w = sampleLinearClamped(map, st[0], st[1]);
      for (int k = 0; k < 4; k++) {
        assertEquals(texel(map, c, r, k), w[k], 1e-4f, "sample (" + c + ", " + r + ") channel " + k);
      }
      final float[] colour = new float[3];
      for (int k = 0; k < 4; k++) {
        for (int ch = 0; ch < 3; ch++) {
          colour[ch] += w[k] * layers[k][ch];
        }
      }
      final float[] weights = new float[4];
      SplatMap.weights(rules, field.sample(c, r), SplatMap.slope(field, c, r, new org.joml.Vector3f()), weights);
      for (int ch = 0; ch < 3; ch++) {
        float exact = 0f;
        for (int k = 0; k < 4; k++) {
          exact += weights[k] * layers[k][ch];
        }
        assertEquals(exact, colour[ch], 2.5f / 255f, "blend at sample (" + c + ", " + r + ")");
      }
    }
  }
}
