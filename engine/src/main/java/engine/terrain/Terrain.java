package engine.terrain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import org.joml.Matrix4fc;
import org.joml.Vector2fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4fc;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.physics.MeshCollider;
import engine.render.GpuTexture;
import engine.render.Material;
import engine.render.MeshData;
import engine.render.MeshRenderer;
import engine.render.TextureOptions;
import engine.resources.ResourceManager;

/**
 * Turns a {@link Heightfield} into entities: square chunks (children of one root) with a mesh each, coarser meshes for
 * the distance (every second, fourth... sample) and a {@link MeshCollider} at full detail, so bodies, casts,
 * character controllers and navigation grids treat it like any other ground. Chunks have skirts (a strip hanging
 * down from their edges) that hide the cracks where chunks of different detail meet. Normals are smooth (from the
 * heights around each sample); uvs are in metres divided by {@link Settings#textureSize}, so a tiling texture
 * repeats evenly.
 *
 * <p>
 * <b>Splatting.</b> With {@link Settings#splat} set, the terrain is drawn with the built-in splat shader
 * ({@value #SPLAT_SHADER}): up to four layer textures (grass, rock, sand, snow...), each tiled every
 * {@link Settings#textureSize} metres, blended by the weights a {@link SplatMap} computes from the layers' rules:
 *
 * <pre>{@code
 * var settings = new Terrain.Settings();
 * settings.splat = new Terrain.Splat()
 *     .layer(resources.texture("textures/grass.png"), SplatRule.everywhere())     // the base ground
 *     .layer(resources.texture("textures/rock.png"), SplatRule.slope(35f, 90f, 10f)); // over it on steep slopes
 * Terrain.build(scene, resources, field, new Material(), settings, "terrain");
 * }</pre>
 */
public final class Terrain {
  /** The resource path of the built-in splat fragment shader that {@link Settings#splat} draws with. */
  public static final String SPLAT_SHADER = "shaders/terrain_splat.frag";
  /** The splat shader's sampler of the splat map ({@link SplatMap}: R, G, B, A = weights of layers 1 to 4). */
  public static final String SPLAT_MAP_PARAM = "uSplat";
  /** The splat shader's samplers of the four layer textures, in layer order. */
  public static final List<String> SPLAT_LAYER_PARAMS = List.of("uLayer0", "uLayer1", "uLayer2", "uLayer3");

  private static final AtomicInteger SPLAT_MAPS = new AtomicInteger();

  /**
   * Up to {@value SplatMap#MAX_LAYERS} textured layers for {@link Settings#splat}: each layer's texture (a tiling
   * colour texture) and the {@link SplatRule} that says where it covers the ground. Layers are in order: later ones
   * are drawn over earlier ones, and the first one takes whatever no rule covers (see {@link SplatMap}).
   */
  public static final class Splat {
    private final List<GpuTexture> textures = new ArrayList<>();
    private final List<SplatRule> rules = new ArrayList<>();

    /**
     * Adds a layer.
     *
     * @throws NullPointerException if {@code texture} or {@code rule} is null
     * @throws IllegalStateException if there are already {@value SplatMap#MAX_LAYERS} layers
     */
    public Splat layer(GpuTexture texture, SplatRule rule) {
      Objects.requireNonNull(texture, "texture");
      Objects.requireNonNull(rule, "rule");
      if (this.textures.size() >= SplatMap.MAX_LAYERS) {
        throw new IllegalStateException("a terrain has at most " + SplatMap.MAX_LAYERS + " splat layers");
      }
      this.textures.add(texture);
      this.rules.add(rule);
      return this;
    }

    /** The layers' textures, in layer order (read-only). */
    public List<GpuTexture> textures() {
      return Collections.unmodifiableList(this.textures);
    }

    /** The layers' rules, in layer order (read-only). */
    public List<SplatRule> rules() {
      return Collections.unmodifiableList(this.rules);
    }
  }

  /** How the terrain is cut and detailed. */
  public static final class Settings {
    /** Cells along each side of a chunk; a multiple of {@code 2^(levels - 1)}. */
    public int chunkCells = 32;
    /** Levels of detail per chunk (1: full detail only). */
    public int levels = 3;
    /** Camera distance from which the first coarser level is drawn; each further level from twice the last. */
    public float lodDistance = 40f;
    /** Metres one repeat of the material's texture covers. */
    public float textureSize = 4f;
    /** How far the skirts hang below the edges, in metres. */
    public float skirtDepth = 2f;
    /** Give the chunks colliders. */
    public boolean colliders = true;
    /** Chunks are static geometry (culled through the grid). */
    public boolean staticGeometry = true;
    /**
     * Layers to blend with the built-in splat shader, or null (the default) to draw the material as it is. See
     * {@link Terrain#build}.
     */
    public Splat splat;
  }

  private Terrain() {
  }

  /**
   * Adds the terrain to the scene: a root entity named {@code name} (move it to place the terrain) with one child per
   * chunk. The meshes are uploaded through {@code resources}, which owns (and disposes) them.
   *
   * <p>
   * With {@link Settings#splat} set, the terrain draws with its own copy of {@code material}, set up for splatting;
   * {@code material} itself is not changed, so one material can be passed to several splat terrains and each keeps its
   * own splat map. The copy is a plain {@link Material} (also when {@code material} is a subclass) with every setting of it; its
   * {@link Material#fragmentShader} is {@link #SPLAT_SHADER}, and its {@link Material#params} are those of
   * {@code material} plus the splat map ({@link #SPLAT_MAP_PARAM}, computed by {@link SplatMap#build(Heightfield, List)}
   * from the layers' rules and uploaded through {@code resources} as {@link TextureOptions#DATA_CLAMPED}), the layer
   * textures ({@link #SPLAT_LAYER_PARAMS}; the white texture for unused ones) and {@code uTextureSize},
   * {@code uSpacing}, {@code uColumns}, {@code uRows}. The material's colour tints the layers and its lighting model
   * and parameters (specular, shininess, pbr, metallic, roughness, reflectance, ambient, emissive) apply; its texture
   * and maps are not used. Every chunk of the terrain shares the copy: to change it after the build, change the
   * {@link MeshRenderer#material} of any chunk (a child of the returned root); changes to {@code material} no longer
   * reach the terrain. Without a splat every chunk uses {@code material} itself.
   *
   * <p>
   * Each build uploads new chunk meshes and, with a splat, a new splat map; they stay in GPU memory until
   * {@link ResourceManager#dispose()} or until the {@link ResourceManager#openScope() scope} they were made in closes.
   *
   * @throws IllegalArgumentException if {@code chunkCells} does not fit {@code levels}, or {@code splat} has no layers
   * @throws NullPointerException     if {@code splat} is set and {@code material} is null
   */
  public static Entity build(Scene scene, ResourceManager resources, Heightfield field, Material material,
      Settings settings, String name) {
    final int step = 1 << Math.max(0, settings.levels - 1);
    if (settings.chunkCells <= 0 || settings.chunkCells % step != 0) {
      throw new IllegalArgumentException("chunkCells must be a positive multiple of " + step);
    }
    final Material drawn = settings.splat != null ? splatMaterial(resources, field, material, settings, name)
        : material;
    final var root = new Entity(name);
    scene.add(root);
    final int cellsX = field.columns() - 1;
    final int cellsZ = field.rows() - 1;
    for (int r0 = 0; r0 < cellsZ; r0 += settings.chunkCells) {
      for (int c0 = 0; c0 < cellsX; c0 += settings.chunkCells) {
        final int w = Math.min(settings.chunkCells, cellsX - c0);
        final int d = Math.min(settings.chunkCells, cellsZ - r0);
        final var chunk = new Entity(name + "-" + c0 / settings.chunkCells + "-" + r0 / settings.chunkCells);
        chunk.transform().setParent(root.transform());
        chunk.transform().position().set(c0 * field.spacing(), 0f, r0 * field.spacing());
        final var full = chunkMesh(field, c0, r0, w, d, 1, settings.textureSize, settings.skirtDepth);
        final var renderer = chunk.add(new MeshRenderer(resources.mesh(full), drawn));
        for (int level = 1; level < settings.levels; level++) {
          final int s = 1 << level;
          if (w % s != 0 || d % s != 0) {
            break; // a partial chunk at the edge keeps the levels that fit
          }
          renderer.addLod(settings.lodDistance * (1 << (level - 1)),
              resources.mesh(chunkMesh(field, c0, r0, w, d, s, settings.textureSize, settings.skirtDepth)));
        }
        renderer.setStaticGeometry(settings.staticGeometry);
        if (settings.colliders) {
          final var surface = chunkMesh(field, c0, r0, w, d, 1, settings.textureSize, 0f);
          chunk.add(new MeshCollider(positions(surface), surface.indices()));
        }
        scene.add(chunk);
      }
    }
    return root;
  }

  /** A copy of {@code source} set up for the splat shader with this terrain's splat map; {@code source} is unchanged. */
  private static Material splatMaterial(ResourceManager resources, Heightfield field, Material source,
      Settings settings, String name) {
    Objects.requireNonNull(source, "material");
    final var splat = settings.splat;
    if (splat.textures.isEmpty()) {
      throw new IllegalArgumentException("Terrain.Settings.splat has no layers");
    }
    final var material = copy(source);
    final var map = SplatMap.build(field, splat.rules);
    final var key = "gen:terrain-splat-" + SPLAT_MAPS.incrementAndGet() + "-" + name;
    material.fragmentShader = SPLAT_SHADER;
    material.params.set(SPLAT_MAP_PARAM, resources.texture(key, map, TextureOptions.DATA_CLAMPED));
    for (int i = 0; i < SplatMap.MAX_LAYERS; i++) {
      material.params.set(SPLAT_LAYER_PARAMS.get(i), i < splat.textures.size() ? splat.textures.get(i)
          : resources.white());
    }
    material.params.set("uTextureSize", settings.textureSize).set("uSpacing", field.spacing())
        .set("uColumns", field.columns()).set("uRows", field.rows());
    return material;
  }

  /** Every setting of {@code m} in a new {@link Material} (with its own {@link Material#sortKey}). */
  static Material copy(Material m) {
    final var c = new Material();
    c.texture = m.texture;
    c.normalMap = m.normalMap;
    c.normalScale = m.normalScale;
    c.normalMapFlipY = m.normalMapFlipY;
    c.specularMap = m.specularMap;
    c.heightMap = m.heightMap;
    c.heightScale = m.heightScale;
    c.color.set(m.color);
    c.specular = m.specular;
    c.shininess = m.shininess;
    c.pbr = m.pbr;
    c.metallic = m.metallic;
    c.roughness = m.roughness;
    c.metalRoughMap = m.metalRoughMap;
    c.reflectance = m.reflectance;
    c.ambient.set(m.ambient);
    c.uvScale.set(m.uvScale);
    c.uvOffset.set(m.uvOffset);
    c.clampUv = m.clampUv;
    c.emissive.set(m.emissive);
    c.emissiveMap = m.emissiveMap;
    c.alphaCutoff = m.alphaCutoff;
    c.unlit = m.unlit;
    c.transparent = m.transparent;
    c.glass = m.glass;
    c.pointSize = m.pointSize;
    c.fragmentShader = m.fragmentShader;
    c.vertexShader = m.vertexShader;
    m.params.forEach((key, value) -> { // vectors and matrices copied, so the two never share one
      switch (value) {
      case Float f -> c.params.set(key, f);
      case Integer i -> c.params.set(key, i);
      case Vector2fc v -> c.params.set(key, v);
      case Vector3fc v -> c.params.set(key, v);
      case Vector4fc v -> c.params.set(key, v);
      case Matrix4fc v -> c.params.set(key, v);
      case GpuTexture t -> c.params.set(key, t);
      default -> throw new IllegalStateException("unexpected shader param " + key + ": " + value);
      }
    });
    return c;
  }

  /**
   * The mesh of the chunk of {@code w x d} cells from sample (c0, r0), every {@code step}-th sample, in the chunk's
   * local space (its first sample at the origin); with skirts of {@code skirt} metres unless that is 0.
   */
  public static MeshData chunkMesh(Heightfield f, int c0, int r0, int w, int d, int step, float textureSize,
      float skirt) {
    final int nx = w / step + 1;
    final int nz = d / step + 1;
    final float sp = f.spacing();
    final List<float[]> verts = new ArrayList<>();
    final var n = new Vector3f();
    for (int j = 0; j < nz; j++) {
      for (int i = 0; i < nx; i++) {
        final int c = c0 + i * step;
        final int r = r0 + j * step;
        f.normal(c, r, n);
        verts.add(new float[] { i * step * sp, f.sample(c, r), j * step * sp, n.x, n.y, n.z, c * sp / textureSize,
            r * sp / textureSize });
      }
    }
    final List<Integer> idx = new ArrayList<>();
    for (int j = 0; j < nz - 1; j++) {
      for (int i = 0; i < nx - 1; i++) {
        final int a = j * nx + i;
        final int b = a + 1;
        final int c = a + nx;
        final int e = c + 1;
        // counter-clockwise from above, split along (a, e) like Heightfield.heightAt
        idx.add(a);
        idx.add(e);
        idx.add(b);
        idx.add(a);
        idx.add(c);
        idx.add(e);
      }
    }
    if (skirt > 0f) {
      // each edge, walked round the chunk: a quad per cell from the edge down to the skirt's foot
      addSkirt(verts, idx, nx, nz, skirt, 0, 0, 1, 0, nx); // z = 0 edge, along +x
      addSkirt(verts, idx, nx, nz, skirt, nx - 1, 0, 0, 1, nz); // x = max edge, along +z
      addSkirt(verts, idx, nx, nz, skirt, nx - 1, nz - 1, -1, 0, nx); // z = max edge, along -x
      addSkirt(verts, idx, nx, nz, skirt, 0, nz - 1, 0, -1, nz); // x = 0 edge, along -z
    }
    final float[] v = new float[verts.size() * MeshData.INPUT_FLOATS_PER_VERTEX];
    for (int k = 0; k < verts.size(); k++) {
      System.arraycopy(verts.get(k), 0, v, k * MeshData.INPUT_FLOATS_PER_VERTEX, MeshData.INPUT_FLOATS_PER_VERTEX);
    }
    return MeshData.triangles(v, idx.stream().mapToInt(Integer::intValue).toArray());
  }

  private static void addSkirt(List<float[]> verts, List<Integer> idx, int nx, int nz, float depth, int i0, int j0,
      int di, int dj, int count) {
    int prevTop = -1;
    int prevFoot = -1;
    for (int k = 0; k < count; k++) {
      final int top = (j0 + dj * k) * nx + (i0 + di * k);
      final float[] t = verts.get(top);
      final float[] foot = t.clone();
      foot[1] -= depth;
      final int footIndex = verts.size();
      verts.add(foot);
      if (prevTop >= 0) { // faces outwards (the edges are walked round the chunk in one direction)
        idx.add(prevTop);
        idx.add(top);
        idx.add(prevFoot);
        idx.add(top);
        idx.add(footIndex);
        idx.add(prevFoot);
      }
      prevTop = top;
      prevFoot = footIndex;
    }
  }

  private static float[] positions(MeshData data) {
    final int n = data.vertices().length / MeshData.FLOATS_PER_VERTEX;
    final float[] p = new float[n * 3];
    for (int v = 0; v < n; v++) {
      System.arraycopy(data.vertices(), v * MeshData.FLOATS_PER_VERTEX, p, v * 3, 3);
    }
    return p;
  }
}
