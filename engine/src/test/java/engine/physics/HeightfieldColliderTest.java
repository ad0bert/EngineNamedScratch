package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Consumer;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.spatial.SpatialGrid;
import engine.terrain.Heightfield;
import engine.terrain.Terrain;

/**
 * {@link HeightfieldCollider} against a {@link MeshCollider} over the same surface (a {@link Terrain#chunkMesh} without
 * skirts): raycasts, shape casts, resting bodies and a walking character agree; transforms; memory.
 */
class HeightfieldColliderTest {
  private static final double DT = 1.0 / 60.0;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();

  // ---- helpers -------------------------------------------------------------------------------------------------

  private static float[] heights(Heightfield f) {
    final float[] h = new float[f.columns() * f.rows()];
    for (int r = 0; r < f.rows(); r++) {
      for (int c = 0; c < f.columns(); c++) {
        h[r * f.columns() + c] = f.sample(c, r);
      }
    }
    return h;
  }

  private static HeightfieldCollider heightfield(Heightfield f) {
    return new HeightfieldCollider(f.columns(), f.rows(), f.spacing(), heights(f));
  }

  private static MeshCollider mesh(Heightfield f) {
    return new MeshCollider(Terrain.chunkMesh(f, 0, 0, f.columns() - 1, f.rows() - 1, 1, 10f, 0f));
  }

  /** The 33 x 33 fractal field of the cast tests. */
  private static Heightfield fbmField() {
    return Heightfield.generate(33, 33, 1.5f, (x, z) -> 6f * Heightfield.fbm(x, z, 0.06f, 4, 42L));
  }

  /**
   * A 33 x 33 field (48 m) with a cone (flat top of radius 3 at (16, 16), 40 degree flanks down to y = 0), a crater at
   * (12, 36) (flat bottom of radius 3 at y = -4, 40 degree walls up to y = 0) and a 65 degree cliff up to 6 m from
   * x = 30 (for z below 24).
   */
  private static Heightfield shapedField() {
    final float tan40 = (float) Math.tan(Math.toRadians(40));
    final float tan65 = (float) Math.tan(Math.toRadians(65));
    return Heightfield.generate(33, 33, 1.5f, (x, z) -> {
      final float dc = (float) Math.hypot(x - 16f, z - 16f);
      float h = Math.max(0f, 8f - tan40 * Math.max(0f, dc - 3f));
      final float db = (float) Math.hypot(x - 12f, z - 36f);
      h += Math.min(0f, -4f + tan40 * Math.max(0f, db - 3f));
      if (z < 24f) {
        h = Math.max(h, Math.min(6f, Math.max(0f, tan65 * (x - 30f))));
      }
      return h;
    });
  }

  private Entity add(String name, Collider c) {
    final var e = new Entity(name);
    e.add(c);
    this.scene.add(e);
    return e;
  }

  private static void assertVec(Vector3f expected, Vector3f actual, float tolerance, String what) {
    assertTrue(expected.distance(actual) <= tolerance * 1.7321f, what + ": expected " + expected + " got " + actual);
  }

  private void compareRays(Collider hf, Collider mesh, List<float[]> rays) {
    int hits = 0;
    for (final float[] ray : rays) {
      final var o = new Vector3f(ray[0], ray[1], ray[2]);
      final var d = new Vector3f(ray[3], ray[4], ray[5]);
      final var a = this.physics.raycast(List.of(hf), o, d, 200f, c -> true);
      final var b = this.physics.raycast(List.of(mesh), o, d, 200f, c -> true);
      final String what = "ray " + o + " " + d;
      assertEquals(b.isPresent(), a.isPresent(), what);
      if (a.isPresent()) {
        hits++;
        assertEquals(b.get().distance(), a.get().distance(), 1e-4f, what);
        assertVec(b.get().point(), a.get().point(), 1e-4f, what);
        assertVec(b.get().normal(), a.get().normal(), 1e-4f, what);
      }
    }
    assertTrue(hits > rays.size() / 4, "most rays hit: " + hits + " of " + rays.size());
  }

  /** 1,000 downward and 1,000 slanted rays, plus rays along and just outside the edges, around the field. */
  private static List<float[]> rays(Heightfield f, long seed) {
    final var rnd = new Random(seed);
    final float w = f.width();
    final float dpt = f.depth();
    final List<float[]> out = new ArrayList<>();
    for (int i = 0; i < 1000; i++) {
      out.add(new float[] { -3f + rnd.nextFloat() * (w + 6f), 20f, -3f + rnd.nextFloat() * (dpt + 6f), 0f, -1f, 0f });
    }
    for (int i = 0; i < 1000; i++) {
      out.add(new float[] { -6f + rnd.nextFloat() * (w + 12f), 8f + 12f * rnd.nextFloat(),
          -6f + rnd.nextFloat() * (dpt + 12f), rnd.nextFloat() * 2f - 1f, -0.1f - rnd.nextFloat(),
          rnd.nextFloat() * 2f - 1f });
    }
    for (int i = 0; i < 50; i++) { // on and just outside the edges, straight down
      final float t = rnd.nextFloat();
      out.add(new float[] { 0f, 20f, t * dpt, 0f, -1f, 0f });
      out.add(new float[] { w, 20f, t * dpt, 0f, -1f, 0f });
      out.add(new float[] { t * w, 20f, 0f, 0f, -1f, 0f });
      out.add(new float[] { t * w, 20f, dpt, 0f, -1f, 0f });
      out.add(new float[] { -0.01f, 20f, t * dpt, 0f, -1f, 0f });
      out.add(new float[] { w + 0.01f, 20f, t * dpt, 0f, -1f, 0f });
      out.add(new float[] { t * w, 20f, -0.01f, 0f, -1f, 0f });
      out.add(new float[] { t * w, 20f, dpt + 0.01f, 0f, -1f, 0f });
      // nearly horizontal, from outside the field at the height of the hills
      out.add(new float[] { -2f, -6f + 12f * rnd.nextFloat(), t * dpt, 1f, -0.05f, rnd.nextFloat() - 0.5f });
      // from below: one-sided triangles are not hit from behind
      out.add(new float[] { t * w, -20f, rnd.nextFloat() * dpt, 0f, 1f, 0f });
    }
    return out;
  }

  /** A box swept along {@code dir} against a triangle surface (no box cast in the public API): {distance} or -1. */
  private static float boxCast(TriangleSurface s, Vector3f c0, Quaternionf rot, Vector3f half, Vector3f dir,
      float max, Vector3f normalOut) {
    s.refresh();
    final var axes = new Vector3f[] { rot.transform(new Vector3f(1, 0, 0)), rot.transform(new Vector3f(0, 1, 0)),
        rot.transform(new Vector3f(0, 0, 1)) };
    final var c = new Vector3f(c0);
    final var shape = new ConvexTests.BoxShape();
    shape.box = new Narrowphase.Box(c, axes, new float[] { half.x, half.y, half.z });
    final float r = half.length() + ShapeCast.TOLERANCE;
    final var tris = new SpatialGrid.IntList();
    s.candidates(c0.x + Math.min(0f, dir.x * max) - r, c0.y + Math.min(0f, dir.y * max) - r,
        c0.z + Math.min(0f, dir.z * max) - r, c0.x + Math.max(0f, dir.x * max) + r,
        c0.y + Math.max(0f, dir.y * max) + r, c0.z + Math.max(0f, dir.z * max) + r, tris);
    final var tri = new ConvexTests.TriangleShape();
    final var n = new Vector3f();
    final var p = new Vector3f();
    float best = max;
    boolean hit = false;
    for (int k = 0; k < tris.size(); k++) {
      final int t = tris.get(k);
      s.normal(t, tri.n);
      if (tri.n.dot(dir) > 0f) {
        continue;
      }
      s.vertex(t, 0, tri.v0);
      s.vertex(t, 1, tri.v1);
      s.vertex(t, 2, tri.v2);
      // conservative advancement, as ShapeCast does for spheres and capsules
      float d = 0f;
      for (int it = 0; it < 32; it++) {
        c.set(c0).fma(d, dir);
        final float gap = ConvexTests.surfaceDistance(shape, tri, n, p);
        if (gap == -Float.MAX_VALUE) {
          d = d > 0f ? d : -1f;
          break;
        }
        final float approach = dir.dot(n);
        if (gap <= ShapeCast.TOLERANCE) {
          d = d > 0f || approach > 0f ? d : -1f;
          break;
        }
        if (approach <= 1e-6f) {
          d = -1f;
          break;
        }
        d += gap / approach;
        if (d > best) {
          d = -1f;
          break;
        }
      }
      if (d >= 0f && d <= best) {
        best = d;
        hit = true;
        normalOut.set(n).negate();
      }
    }
    return hit ? best : -1f;
  }

  // ---- criterion 1 ---------------------------------------------------------------------------------------------

  @Test
  void refusesBadInput() {
    final float[] four = { 0f, 0f, 0f, 0f };
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(1, 2, 1f, new float[2]))
        .getMessage().contains("columns"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(2, 1, 1f, new float[2]))
        .getMessage().contains("rows"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(2, 2, 0f, four))
        .getMessage().contains("spacing"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(2, 2, -1f, four))
        .getMessage().contains("spacing"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(2, 2, Float.NaN, four))
        .getMessage().contains("spacing"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(2, 2, 1f, new float[5]))
        .getMessage().contains("heights"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> new HeightfieldCollider(2, 2, 1f, null))
        .getMessage().contains("heights"));
    final var e = assertThrows(IllegalArgumentException.class,
        () -> new HeightfieldCollider(2, 2, 1f, new float[] { 0f, 0f, Float.NaN, 0f }));
    assertTrue(e.getMessage().contains("NaN") && e.getMessage().contains("column 0, row 1"), e.getMessage());
  }

  @Test
  void describesItsGrid() {
    final var f = fbmField();
    final var hf = heightfield(f);
    assertEquals(33, hf.columns());
    assertEquals(33, hf.rows());
    assertEquals(1.5f, hf.spacing());
    assertEquals(48f, hf.width());
    assertEquals(48f, hf.depth());
    assertEquals(2 * 32 * 32, hf.triangleCount());
    assertEquals(f.sample(5, 7), hf.height(5, 7));
    assertThrows(IndexOutOfBoundsException.class, () -> hf.height(33, 0));
    assertEquals(mesh(f).triangleCount(), hf.triangleCount());
  }

  @Test
  void hasTheTrianglesOfTheTerrainMesh() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    for (final var e : List.of(add("hf", hf), add("mesh", mesh))) {
      e.transform().position().set(3f, -1f, 2f);
      e.transform().setEulerDegrees(0f, 30f, 0f);
    }
    this.scene.flush();
    hf.refresh();
    mesh.refresh();
    final var a = new Vector3f();
    final var b = new Vector3f();
    for (int t = 0; t < hf.triangleCount(); t++) {
      for (int k = 0; k < 3; k++) {
        hf.vertex(t, k, a);
        mesh.vertex(t, k, b);
        assertEquals(b, a, "triangle " + t + " corner " + k);
      }
      hf.normal(t, a);
      mesh.normal(t, b);
      assertEquals(b, a, "normal of triangle " + t);
      assertTrue(a.y > 0f, "faces up");
    }
    // unturned, a query box gets at least the triangles whose boxes it overlaps (turned: see the cast tests)
    hf.entity().transform().rotation().identity();
    mesh.entity().transform().rotation().identity();
    hf.refresh();
    mesh.refresh();
    final var rnd = new Random(5L);
    final var got = new SpatialGrid.IntList();
    final var all = new SpatialGrid.IntList();
    for (int i = 0; i < 200; i++) {
      final float x = -5f + 60f * rnd.nextFloat();
      final float y = -8f + 16f * rnd.nextFloat();
      final float z = -5f + 60f * rnd.nextFloat();
      final float s = 0.1f + 3f * rnd.nextFloat();
      got.clear();
      hf.candidates(x - s, y - s, z - s, x + s, y + s, z + s, got);
      final var set = new java.util.HashSet<Integer>();
      for (int k = 0; k < got.size(); k++) {
        set.add(got.get(k));
      }
      all.clear();
      mesh.candidates(x - s, y - s, z - s, x + s, y + s, z + s, all);
      for (int k = 0; k < all.size(); k++) {
        final int t = all.get(k);
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        float maxZ = -Float.MAX_VALUE;
        for (int c = 0; c < 3; c++) {
          mesh.vertex(t, c, b);
          minX = Math.min(minX, b.x);
          minY = Math.min(minY, b.y);
          minZ = Math.min(minZ, b.z);
          maxX = Math.max(maxX, b.x);
          maxY = Math.max(maxY, b.y);
          maxZ = Math.max(maxZ, b.z);
        }
        if (minX <= x + s && maxX >= x - s && minY <= y + s && maxY >= y - s && minZ <= z + s && maxZ >= z - s) {
          assertTrue(set.contains(t), "box " + i + " misses triangle " + t);
        }
      }
    }
  }

  // ---- criteria 2 and 6: raycasts ------------------------------------------------------------------------------

  @Test
  void raycastsMatchTheMesh() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    add("hf", hf);
    add("mesh", mesh);
    this.scene.flush();
    compareRays(hf, mesh, rays(f, 1L));
  }

  @Test
  void raycastsMatchTheMeshWhenMovedAndTurned() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    final Consumer<Entity> place = e -> {
      e.transform().position().set(-30f, 4f, 12f);
      e.transform().setEulerDegrees(0f, 37f, 0f);
    };
    place.accept(add("hf", hf));
    place.accept(add("mesh", mesh));
    this.scene.flush();
    // the rays of the local test, taken into world space
    final var m = hf.entity().transform().worldMatrix(new org.joml.Matrix4f());
    final List<float[]> world = new ArrayList<>();
    for (final float[] r : rays(f, 2L)) {
      final var o = m.transformPosition(new Vector3f(r[0], r[1], r[2]));
      final var d = m.transformDirection(new Vector3f(r[3], r[4], r[5]));
      world.add(new float[] { o.x, o.y, o.z, d.x, d.y, d.z });
    }
    compareRays(hf, mesh, world);
  }

  @Test
  void scaledAndTiltedFieldsStillMatchTheMesh() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    final Consumer<Entity> place = e -> {
      e.transform().position().set(5f, -2f, 3f);
      e.transform().setEulerDegrees(12f, -50f, 8f);
      e.transform().scale().set(0.5f, 2f, 1.5f);
    };
    place.accept(add("hf", hf));
    place.accept(add("mesh", mesh));
    this.scene.flush();
    final var m = hf.entity().transform().worldMatrix(new org.joml.Matrix4f());
    final List<float[]> world = new ArrayList<>();
    for (final float[] r : rays(f, 3L)) {
      final var o = m.transformPosition(new Vector3f(r[0], r[1], r[2]));
      final var d = m.transformDirection(new Vector3f(r[3], r[4], r[5]));
      world.add(new float[] { o.x, o.y, o.z, d.x, d.y, d.z });
    }
    compareRays(hf, mesh, world);
  }

  /** The 65 x 65 field (spacing 1) of the grid-line ray tests. */
  private static Heightfield gridLineField() {
    return Heightfield.generate(65, 65, 1f, (x, z) -> 6f * Heightfield.fbm(x, z, 0.08f, 4, 3L));
  }

  /**
   * Casts every ray (world origin and direction) at both colliders of field {@code f}. Returns {heightfield misses,
   * mesh misses, rays the mesh hits and the heightfield misses, rays the heightfield hits and the mesh misses at a
   * point more than 1e-4 m (local) off the surface}; fails if a ray hits both at different distances.
   */
  private int[] countMisses(HeightfieldCollider hf, Collider mesh, Heightfield f, List<float[]> rays,
      float maxDistance) {
    final var toLocal = hf.entity().transform().worldMatrix(new org.joml.Matrix4f()).invert();
    int hfMisses = 0;
    int meshMisses = 0;
    int lost = 0;
    int extra = 0;
    int extraOnSurface = 0;
    for (final float[] ray : rays) {
      final var o = new Vector3f(ray[0], ray[1], ray[2]);
      final var d = new Vector3f(ray[3], ray[4], ray[5]).normalize();
      final var a = this.physics.raycast(List.of(hf), o, d, maxDistance, c -> true);
      final var b = this.physics.raycast(List.of(mesh), o, d, maxDistance, c -> true);
      hfMisses += a.isPresent() ? 0 : 1;
      meshMisses += b.isPresent() ? 0 : 1;
      lost += b.isPresent() && a.isEmpty() ? 1 : 0;
      if (a.isPresent() && b.isEmpty()) {
        final var p = toLocal.transformPosition(new Vector3f(a.get().point()));
        if (Math.abs(p.y - f.heightAt(p.x, p.z)) <= 1e-4f) {
          extraOnSurface++;
        } else {
          extra++;
        }
      }
      if (a.isPresent() && b.isPresent()) {
        assertEquals(b.get().distance(), a.get().distance(), 1e-3f * Math.max(1f, b.get().distance()),
            "ray " + o + " " + d);
      }
    }
    System.out.printf("%d rays: heightfield misses %d, mesh misses %d, mesh hits that the heightfield misses %d,"
        + " heightfield hits that the mesh misses %d (%d of them on the surface)%n", rays.size(), hfMisses, meshMisses,
        lost, extra + extraOnSurface, extraOnSurface);
    assertTrue(meshMisses < rays.size() / 2, "most rays hit the mesh: " + meshMisses + " misses");
    return new int[] { hfMisses, meshMisses, lost, extra };
  }

  /** Local rays in the vertical planes of the grid lines (x = column, z = row, x - z = k), going down across. */
  private static List<float[]> gridLineRays(int columns, int rows, float spacing, long seed) {
    final var rnd = new Random(seed);
    final List<float[]> out = new ArrayList<>();
    for (int c = 0; c < columns; c += 2) {
      for (int k = 0; k < 6; k++) {
        final float down = 0.1f + 0.8f * rnd.nextFloat();
        final float along = rnd.nextBoolean() ? 1f : -1f;
        final float start = along > 0f ? -2f : (rows - 1) * spacing + 2f;
        out.add(new float[] { c * spacing, 12f, start, 0f, -down, along }); // x = column
        out.add(new float[] { start, 12f, c * spacing, along, -down, 0f }); // z = row
        out.add(new float[] { c * spacing - 2f, 12f, -2f, 1f, -down, 1f }); // the cell diagonals
      }
    }
    return out;
  }

  /** Straight down onto local cell edges: points on x = column, z = row and the diagonals. */
  private static List<float[]> edgePoints(int columns, int rows, float spacing, int count, long seed) {
    final var rnd = new Random(seed);
    final List<float[]> out = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      final int c = rnd.nextInt(columns - 1);
      final int r = rnd.nextInt(rows - 1);
      final float t = rnd.nextFloat();
      switch (i % 3) {
        case 0 -> out.add(new float[] { c * spacing, r * spacing + t * spacing });
        case 1 -> out.add(new float[] { c * spacing + t * spacing, r * spacing });
        default -> out.add(new float[] { (c + t) * spacing, (r + t) * spacing });
      }
    }
    return out;
  }

  /** Rays in local space taken into world space through the entity's matrix. */
  private static List<float[]> toWorld(Entity e, List<float[]> local) {
    final var m = e.transform().worldMatrix(new org.joml.Matrix4f());
    final List<float[]> world = new ArrayList<>();
    for (final float[] r : local) {
      final var o = m.transformPosition(new Vector3f(r[0], r[1], r[2]));
      final var d = m.transformDirection(new Vector3f(r[3], r[4], r[5]));
      world.add(new float[] { o.x, o.y, o.z, d.x, d.y, d.z });
    }
    return world;
  }

  @Test
  void raysAlongGridLinesHitATurnedField() {
    final var f = gridLineField();
    final float[][] eulers = { { 0f, 0f, 0f }, { 0f, 30f, 0f }, { 10f, 30f, -5f }, { 10f, 30f, -5f } };
    for (int k = 0; k < eulers.length; k++) {
      final var hf = heightfield(f);
      final var mesh = mesh(f);
      final float[] euler = eulers[k];
      final boolean scaled = k == 3;
      final Consumer<Entity> place = e -> {
        e.transform().position().set(3f, -1f, 2f);
        e.transform().setEulerDegrees(euler[0], euler[1], euler[2]);
        if (scaled) {
          e.transform().scale().set(2f, 0.5f, 3f);
        }
      };
      final var he = add("hf" + k, hf);
      place.accept(he);
      place.accept(add("mesh" + k, mesh));
      this.scene.flush();
      final var rays = toWorld(he, gridLineRays(f.columns(), f.rows(), f.spacing(), 10L + k));
      // the example ray of the QA report
      rays.add(new float[] { 3.3660254f, 11.8f, 0.63397455f, 0.48087183f, -0.27395123f, 0.83289444f });
      final int[] n = countMisses(hf, mesh, f, rays, 400f);
      assertEquals(0, n[2], "case " + k + ": rays the mesh hits and the heightfield misses (heightfield misses "
          + n[0] + ", mesh " + n[1] + " of " + rays.size() + ")");
      assertEquals(0, n[3], "case " + k + ": rays the heightfield hits off the surface and the mesh misses");
    }
  }

  @Test
  void downwardRaysOnCellEdgesHitAFieldFarFromTheOrigin() {
    final var f = gridLineField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    final Consumer<Entity> place = e -> {
      e.transform().position().set(2000f, 0f, -2000f);
      e.transform().setEulerDegrees(0f, 123f, 0f);
    };
    final var he = add("hf", hf);
    place.accept(he);
    place.accept(add("mesh", mesh));
    this.scene.flush();
    final List<float[]> local = new ArrayList<>();
    for (final float[] p : edgePoints(f.columns(), f.rows(), f.spacing(), 4000, 7L)) {
      local.add(new float[] { p[0], 20f, p[1], 0f, -1f, 0f });
    }
    final var rays = toWorld(he, local);
    final int[] n = countMisses(hf, mesh, f, rays, 100f);
    assertEquals(0, n[2], "rays the mesh hits and the heightfield misses (heightfield misses " + n[0] + ", mesh "
        + n[1] + " of " + rays.size() + ")");
    assertEquals(0, n[3], "rays the heightfield hits off the surface and the mesh misses");
  }

  @Test
  void nearlyVerticalRaysOnCellEdgesHitALargeTurnedField() {
    final var f = Heightfield.generate(513, 513, 4f, (x, z) -> 30f * Heightfield.fbm(x, z, 0.005f, 4, 9L));
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    final Consumer<Entity> place = e -> {
      e.transform().position().set(-1024f, 0f, -1024f);
      e.transform().setEulerDegrees(0f, 90f, 0f);
    };
    final var he = add("hf", hf);
    place.accept(he);
    place.accept(add("mesh", mesh));
    this.scene.flush();
    final var rnd = new Random(11L);
    final List<float[]> local = new ArrayList<>();
    for (final float[] p : edgePoints(f.columns(), f.rows(), f.spacing(), 30000, 8L)) {
      final double a = rnd.nextDouble() * 2.0 * Math.PI;
      local.add(new float[] { p[0], 60f, p[1], (float) (1e-4 * Math.cos(a)), -1f, (float) (1e-4 * Math.sin(a)) });
    }
    final var rays = toWorld(he, local);
    final int[] n = countMisses(hf, mesh, f, rays, 200f);
    assertEquals(0, n[2], "rays the mesh hits and the heightfield misses (heightfield misses " + n[0] + ", mesh "
        + n[1] + " of " + rays.size() + ")");
    assertEquals(0, n[3], "rays the heightfield hits off the surface and the mesh misses");
  }

  @Test
  void boundsContainTheSurface() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var e = add("hf", hf);
    e.transform().position().set(3f, 1f, -2f);
    e.transform().setEulerDegrees(0f, 70f, 0f);
    this.scene.flush();
    final var center = hf.worldCenter(new Vector3f());
    final float radius = hf.boundingRadius();
    final var v = new Vector3f();
    for (int t = 0; t < hf.triangleCount(); t++) {
      for (int k = 0; k < 3; k++) {
        hf.vertex(t, k, v);
        assertTrue(v.distance(center) <= radius + 1e-3f);
      }
    }
  }

  // ---- criterion 3: shape casts --------------------------------------------------------------------------------

  @Test
  void shapeCastsMatchTheMesh() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    final var he = add("hf", hf);
    final var me = add("mesh", mesh);
    for (final var e : List.of(he, me)) {
      e.transform().position().set(2f, 0.5f, -1f);
      e.transform().setEulerDegrees(0f, 20f, 0f);
    }
    this.scene.flush();
    final var m = he.transform().worldMatrix(new org.joml.Matrix4f());
    final var rnd = new Random(7L);
    final float max = 40f;
    int hits = 0;
    for (int i = 0; i < 600; i++) {
      final var o = m.transformPosition(new Vector3f(-4f + rnd.nextFloat() * 56f, 9f + 6f * rnd.nextFloat(),
          -4f + rnd.nextFloat() * 56f));
      final var dir = new Vector3f(rnd.nextFloat() * 2f - 1f, -0.2f - rnd.nextFloat(), rnd.nextFloat() * 2f - 1f)
          .normalize();
      final float radius = 0.2f + 0.8f * rnd.nextFloat();
      final String what = "cast " + i + " from " + o + " along " + dir;
      final float hitA;
      final float hitB;
      final Vector3f na = new Vector3f();
      final Vector3f nb = new Vector3f();
      if (i < 400) {
        final Optional<RayHit> a;
        final Optional<RayHit> b;
        if (i < 200) {
          a = this.physics.sphereCast(this.scene, o, radius, dir, max, c -> c == hf);
          b = this.physics.sphereCast(this.scene, o, radius, dir, max, c -> c == mesh);
        } else {
          final var axis = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f)
              .normalize(rnd.nextFloat());
          final var p0 = new Vector3f(o).sub(axis);
          final var p1 = new Vector3f(o).add(axis);
          a = this.physics.capsuleCast(this.scene, p0, p1, radius, dir, max, c -> c == hf);
          b = this.physics.capsuleCast(this.scene, p0, p1, radius, dir, max, c -> c == mesh);
        }
        hitA = a.map(RayHit::distance).orElse(-1f);
        hitB = b.map(RayHit::distance).orElse(-1f);
        a.ifPresent(h -> na.set(h.normal()));
        b.ifPresent(h -> nb.set(h.normal()));
      } else {
        final var rot = new Quaternionf().rotateXYZ(rnd.nextFloat() * 3f, rnd.nextFloat() * 3f, rnd.nextFloat() * 3f);
        final var half = new Vector3f(0.2f + 0.6f * rnd.nextFloat(), 0.2f + 0.6f * rnd.nextFloat(),
            0.2f + 0.6f * rnd.nextFloat());
        hitA = boxCast(hf, o, rot, half, dir, max, na);
        hitB = boxCast(mesh, o, rot, half, dir, max, nb);
      }
      assertEquals(hitB >= 0f, hitA >= 0f, what);
      if (hitA >= 0f) {
        hits++;
        assertEquals(hitB / max, hitA / max, 1e-4f, what);
        assertVec(nb, na, 1e-3f, what);
      }
    }
    assertTrue(hits > 300, "most casts hit: " + hits);
  }

  @Test
  void overlapsMatchTheMesh() {
    final var f = fbmField();
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    add("hf", hf);
    add("mesh", mesh);
    this.scene.flush();
    this.physics.update(this.scene, DT);
    final var rnd = new Random(11L);
    int touching = 0;
    for (int i = 0; i < 300; i++) {
      final var c = new Vector3f(-2f + rnd.nextFloat() * 52f, -6f + 12f * rnd.nextFloat(), -2f + rnd.nextFloat() * 52f);
      final float r = 0.3f + rnd.nextFloat();
      final boolean a = this.physics.overlapSphere(this.scene, c, r, x -> x == hf).contains(hf);
      final boolean b = this.physics.overlapSphere(this.scene, c, r, x -> x == mesh).contains(mesh);
      assertEquals(b, a, "overlap at " + c + " r " + r);
      touching += a ? 1 : 0;
    }
    assertTrue(touching > 10, "some spheres touch: " + touching);
  }

  // ---- criterion 4: resting bodies -----------------------------------------------------------------------------

  private static final float[][] PLACES = { { 16f, 16f }, { 17f, 15.5f }, // the peak's flat top
      { 17.5f, 36f }, { 12f, 30.5f }, { 8.1f, 39.9f }, // the crater's 40 degree walls
      { 12f, 36f }, { 13f, 35.5f }, // its bottom
      { 0.4f, 30f }, { 47.6f, 40f }, { 0.5f, 47.5f } }; // edge cells

  private static Collider body(int kind) {
    return switch (kind) {
      case 0 -> new SphereCollider(0.5f);
      case 1 -> {
        final var c = new CapsuleCollider(0.3f, 0.5f);
        c.axis = 0;
        yield c;
      }
      case 2 -> new BoxCollider(0.4f, 0.3f, 0.5f);
      default -> new ConvexHullCollider(new float[] { -0.5f, -0.3f, -0.4f, 0.5f, -0.3f, -0.4f, 0.4f, -0.3f, 0.5f,
          -0.4f, -0.3f, 0.4f, 0f, 0.5f, 0f, 0.2f, 0.3f, 0.3f });
    };
  }

  /** Lowest vertical gap between the body and the surface under it (negative: below it), sampled on a grid. */
  private float clearance(Collider body, Heightfield field, int samples) {
    final var c = body.worldCenter(new Vector3f());
    final float r = body.boundingRadius();
    float lowest = Float.MAX_VALUE;
    final var up = new Vector3f(0f, 1f, 0f);
    final var o = new Vector3f();
    for (int i = 0; i <= samples; i++) {
      for (int j = 0; j <= samples; j++) {
        final float x = c.x - r + 2f * r * i / samples;
        final float z = c.z - r + 2f * r * j / samples;
        lowest = Math.min(lowest, gapAt(body, field, x, z, up, o));
      }
    }
    // the surface's own vertices under the body (a corner of the terrain poking into a flat side)
    final float sp = field.spacing();
    for (int col = (int) Math.floor((c.x - r) / sp); col <= Math.ceil((c.x + r) / sp); col++) {
      for (int row = (int) Math.floor((c.z - r) / sp); row <= Math.ceil((c.z + r) / sp); row++) {
        if (col >= 0 && row >= 0 && col < field.columns() && row < field.rows()) {
          lowest = Math.min(lowest, gapAt(body, field, col * sp, row * sp, up, o));
        }
      }
    }
    return lowest;
  }

  private float gapAt(Collider body, Heightfield field, float x, float z, Vector3f up, Vector3f o) {
    if (x < 0f || z < 0f || x > field.width() || z > field.depth()) {
      return Float.MAX_VALUE;
    }
    final var hit = this.physics.raycast(List.of(body), o.set(x, -50f, z), up, 100f, k -> true);
    return hit.isEmpty() ? Float.MAX_VALUE : hit.get().point().y - field.heightAt(x, z);
  }

  /** Drops a body on the surface and runs 5 s; returns its final position. */
  private static Vector3f drop(Heightfield field, Collider ground, int kind, float[] place, float[] worst,
      float[] rest) {
    final var test = new HeightfieldColliderTest();
    test.add("ground", ground);
    final var e = new Entity("body");
    e.transform().position().set(place[0], field.heightAt(place[0], place[1]) + 1.2f, place[1]);
    e.transform().setEulerDegrees(10f, 25f, 5f);
    final var collider = e.add(body(kind));
    final var rb = e.add(new Rigidbody());
    rb.friction = 2f; // 1 with the ground's 0.5: boxes and hulls stay on 40 degrees
    rb.angularDamping = 2f; // balls and capsules roll to the crater's bottom and settle there within the 5 s
    rb.linearDamping = 1f;
    test.scene.add(e);
    test.scene.flush();
    for (int i = 0; i < 300; i++) {
      test.physics.update(test.scene, DT);
      worst[0] = Math.min(worst[0], test.clearance(collider, field, 12));
    }
    rest[0] = test.clearance(collider, field, 60);
    return new Vector3f(e.transform().position());
  }

  @Test
  void bodiesComeToRestLikeOnTheMesh() {
    final var field = shapedField();
    final String[] names = { "sphere", "capsule", "box", "hull" };
    for (int kind = 0; kind < 4; kind++) {
      for (final float[] place : PLACES) {
        final String what = names[kind] + " at (" + place[0] + ", " + place[1] + ")";
        final float[] worst = { Float.MAX_VALUE };
        final float[] rest = { 0f };
        final var a = drop(field, heightfield(field), kind, place, worst, rest);
        final var b = drop(field, mesh(field), kind, place, new float[] { Float.MAX_VALUE }, new float[1]);
        assertTrue(worst[0] >= -0.05f, what + " sank to " + worst[0]);
        assertEquals(0f, rest[0], 0.02f, what + " rests on the surface");
        assertTrue(a.distance(b) <= 0.05f, what + ": " + a + " on the heightfield, " + b + " on the mesh");
      }
    }
  }

  // ---- criterion 5: a walking character ------------------------------------------------------------------------

  private static final float FEET = 0.9f; // capsule radius 0.3, half height 0.6

  /** Walks over the cone and then into the cliff for 10 s; returns the final position. */
  private static Vector3f walk(Heightfield field, Collider ground, float[] worst) {
    final var test = new HeightfieldColliderTest();
    test.add("ground", ground);
    final var e = new Entity("player");
    e.transform().position().set(3f, field.heightAt(3f, 16f) + FEET + 0.02f, 16f);
    e.add(new CapsuleCollider(0.3f, 0.6f));
    final var c = e.add(new CharacterController());
    test.scene.add(e);
    test.scene.flush();
    final var p = e.transform().position();
    for (int i = 0; i < 600; i++) {
      c.walk(4f, 0f); // over the cone (up and down 40 degrees), then on into the 65 degree cliff
      test.physics.update(test.scene, DT);
      worst[0] = Math.max(worst[0], Math.abs(p.y - FEET - field.heightAt(p.x, p.z)));
      if (i == 150) {
        worst[1] = p.y - FEET; // well up the cone by now
      }
    }
    return new Vector3f(p);
  }

  @Test
  void characterWalksLikeOnTheMesh() {
    final var field = shapedField();
    final float[] worst = { 0f, 0f };
    final var a = walk(field, heightfield(field), worst);
    final var stepHeight = new CharacterController().stepHeight;
    assertTrue(worst[0] <= stepHeight, "feet left the surface by " + worst[0]);
    assertTrue(worst[1] > 4f, "climbed the 40 degree cone: " + worst[1]);
    assertTrue(a.x < 30.3f && a.y - FEET < 0.5f, "did not climb the cliff: " + a);
    assertTrue(a.x > 29f, "walked up to the cliff: " + a);
    final var b = walk(field, mesh(field), new float[2]);
    assertTrue(a.distance(b) <= 0.1f, a + " on the heightfield, " + b + " on the mesh");
  }

  // ---- criterion 7: memory -------------------------------------------------------------------------------------

  /** Bytes in the primitive arrays a collider keeps (directly or in its engine helpers such as the triangle tree). */
  private static long arrayBytes(Object o, Class<?> type) {
    long sum = 0;
    for (Class<?> k = type; k != null && k != Object.class; k = k.getSuperclass()) {
      for (final Field field : k.getDeclaredFields()) {
        if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
          continue;
        }
        field.setAccessible(true);
        final Object v;
        try {
          v = field.get(o);
        } catch (IllegalAccessException ex) {
          throw new AssertionError(ex);
        }
        if (v == null) {
          continue;
        }
        if (v.getClass().isArray() && v.getClass().getComponentType().isPrimitive()) {
          final int size = v instanceof float[] || v instanceof int[] ? 4 : v instanceof long[] ? 8 : 1;
          sum += (long) Array.getLength(v) * size;
        } else if (v.getClass().getPackageName().equals("engine.physics")
            || v.getClass().getPackageName().equals("engine.spatial")) {
          sum += arrayBytes(v, v.getClass());
        }
      }
    }
    return sum;
  }

  @Test
  void storesLittleMoreThanTheHeights() {
    final var f = Heightfield.generate(513, 513, 1f, (x, z) -> 10f * Heightfield.fbm(x, z, 0.01f, 3, 5L));
    final var hf = heightfield(f);
    final var mesh = mesh(f);
    add("hf", hf);
    add("mesh", mesh);
    this.scene.flush();
    hf.refresh();
    mesh.refresh();
    final long heightBytes = 513L * 513L * 4L;
    final long hfBytes = arrayBytes(hf, HeightfieldCollider.class);
    final long meshBytes = arrayBytes(mesh, MeshCollider.class);
    System.out.printf("513 x 513 field: heights %d bytes, HeightfieldCollider %d bytes, MeshCollider %d bytes%n",
        heightBytes, hfBytes, meshBytes);
    assertTrue(hfBytes <= 2 * heightBytes, "heightfield keeps " + hfBytes + " bytes");
    assertTrue(meshBytes > 10 * hfBytes, "the mesh keeps " + meshBytes + " bytes");
    // and the big field still answers queries
    final var hit = this.physics.raycast(List.of(hf), new Vector3f(256.3f, 50f, 300.7f), new Vector3f(0f, -1f, 0f),
        200f, c -> true);
    assertNotNull(hit.orElse(null));
    assertEquals(f.heightAt(256.3f, 300.7f), hit.get().point().y, 1e-3f);
    assertFalse(this.physics.raycast(List.of(hf), new Vector3f(-1f, 50f, 3f), new Vector3f(0f, -1f, 0f), 200f,
        c -> true).isPresent());
  }
}
