package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Random;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;

/** Convex hulls from nearly flat points: rejected with a clear message or finite everywhere, never NaN. */
class ConvexHullFlatPointsTest {
  /** QA's repro from #122: about 2.7 cm x 11 cm x 15.7 cm, but almost in one plane. */
  private static final float[] QA_POINTS = { 0.013386264f, 0.055052713f, 0.07853391f, -0.013243362f, 0.055052713f,
      -0.07853391f, 0.013416672f, -0.055052713f, 0.07853391f, -0.013202968f, -0.055052713f, -0.07853391f };

  private static ConvexHullCollider attach(ConvexHullCollider hull) {
    new Entity("hull").add(hull);
    return hull;
  }

  @Test
  void qaReproIsRejectedWithAClearMessage() {
    // #128: the repro is a real tetrahedron about 10 um thick, so it may also build, as a closed solid
    try {
      final var hull = attach(new ConvexHullCollider(QA_POINTS));
      assertTrue(Float.isFinite(hull.localVolume()) && hull.localVolume() > 0f, "volume " + hull.localVolume());
      assertTrue(hull.worldCenter(new Vector3f()).isFinite(), "centre");
      final var inertia = new Matrix3f().zero();
      hull.addCachedInertia(1f, inertia);
      assertTrue(inertia.isFinite() && inertia.m00 > 0f && inertia.m11 > 0f && inertia.m22 > 0f, "inertia " + inertia);
    } catch (IllegalArgumentException e) {
      assertTrue(e.getMessage().contains("flat"), e.getMessage());
      assertTrue(e.getMessage().contains("BoxCollider"), e.getMessage());
    }
    // the same points pressed exactly flat enclose no volume and must still be rejected as flat
    final float[] flat = QA_POINTS.clone();
    for (int i = 0; i < flat.length; i += 3) {
      flat[i] = 0.1f * flat[i + 2];
    }
    final var e = assertThrows(IllegalArgumentException.class, () -> new ConvexHullCollider(flat));
    assertTrue(e.getMessage().contains("flat"), e.getMessage());
  }

  @Test
  void wellFormedHullsKeepTheirCentreAndRadius() {
    final float[] cube = new float[24];
    int k = 0;
    for (int i = 0; i < 8; i++) {
      cube[k++] = 2f + ((i & 1) == 0 ? -0.5f : 0.5f);
      cube[k++] = -1f + ((i & 2) == 0 ? -0.5f : 0.5f);
      cube[k++] = 3f + ((i & 4) == 0 ? -0.5f : 0.5f);
    }
    final var hull = attach(new ConvexHullCollider(cube));
    final var c = hull.worldCenter(new Vector3f());
    assertEquals(2f, c.x, 1e-6f);
    assertEquals(-1f, c.y, 1e-6f);
    assertEquals(3f, c.z, 1e-6f);
    assertEquals((float) Math.sqrt(0.75), hull.boundingRadius(), 1e-6f);
    assertEquals(1f, hull.localVolume(), 1e-6f);

    // a thin but honest plank (1 m x 1 cm x 20 cm) still works
    final float[] plank = new float[24];
    k = 0;
    for (int i = 0; i < 8; i++) {
      plank[k++] = (i & 1) == 0 ? -0.5f : 0.5f;
      plank[k++] = (i & 2) == 0 ? -0.005f : 0.005f;
      plank[k++] = (i & 4) == 0 ? -0.1f : 0.1f;
    }
    final var thin = attach(new ConvexHullCollider(plank));
    assertEquals(0f, thin.worldCenter(new Vector3f()).length(), 1e-6f);
    assertEquals(0.002f, thin.localVolume(), 1e-7f);
    final var tc = thin.worldCenter(new Vector3f());
    final float tr = thin.boundingRadius();
    for (int i = 0; i < 8; i++) {
      assertTrue(new Vector3f(plank[i * 3], plank[i * 3 + 1], plank[i * 3 + 2]).distance(tc) <= tr + 1e-6f);
    }
  }

  @Test
  void nearlyFlatPointSetsAreFiniteOrRejected() {
    final var random = new Random(125);
    final var cast = new ShapeCast();
    final var n = new Vector3f();
    final var p = new Vector3f();
    final var out = new Vector3f();
    final var inertia = new Matrix3f();
    int accepted = 0;
    int rejected = 0;
    for (int set = 0; set < 10_000; set++) {
      final int count = 4 + random.nextInt(29);
      final float extent = (float) Math.pow(10, -3 + 6 * random.nextDouble());
      final double thickness = set % 10 == 0 ? 0 : random.nextDouble() * 1e-3 * extent;
      final float aspect = 0.05f + 0.95f * random.nextFloat();
      final var rotation = new Quaternionf().rotateAxis((float) (random.nextDouble() * 2 * Math.PI),
          new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f).normalize());
      final var shift = new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f)
          .mul(extent);
      final float[] points = new float[count * 3];
      final var v = new Vector3f();
      for (int i = 0; i < count; i++) {
        v.set((random.nextFloat() - 0.5f) * extent, (float) ((random.nextDouble() - 0.5) * thickness),
            (random.nextFloat() - 0.5f) * extent * aspect);
        rotation.transform(v).add(shift);
        points[i * 3] = v.x;
        points[i * 3 + 1] = v.y;
        points[i * 3 + 2] = v.z;
      }
      final ConvexHullCollider hull;
      try {
        hull = attach(new ConvexHullCollider(points));
      } catch (IllegalArgumentException expected) {
        rejected++;
        continue;
      } catch (RuntimeException other) {
        fail("set " + set + " threw " + other);
        return;
      }
      accepted++;
      final String where = "set " + set;
      final var c = hull.worldCenter(new Vector3f());
      final float radius = hull.boundingRadius();
      assertTrue(c.isFinite(), where + " centre " + c);
      assertTrue(Float.isFinite(radius), where + " radius " + radius);
      assertTrue(Float.isFinite(hull.localVolume()) && hull.localVolume() > 0f, where + " volume");
      assertTrue(hull.localCentroid(new Vector3f()).isFinite(), where + " centroid");
      final var shape = hull.world();
      for (final float x : shape.vertices) {
        assertTrue(Float.isFinite(x), where + " vertex");
      }
      for (final float x : shape.normals) {
        assertTrue(Float.isFinite(x), where + " normal");
      }
      assertTrue(Float.isFinite(hull.cachedVolume()), where + " world volume");
      assertTrue(Float.isFinite(hull.cachedInnerRadius()), where + " inner radius");
      hull.addCachedInertia(1f, inertia.zero());
      assertTrue(inertia.isFinite(), where + " inertia " + inertia);
      // the centre lies inside the points' bounding box
      final float slack = 1e-5f * extent;
      final var min = new Vector3f(Float.MAX_VALUE);
      final var max = new Vector3f(-Float.MAX_VALUE);
      for (int i = 0; i < count; i++) {
        v.set(points[i * 3], points[i * 3 + 1], points[i * 3 + 2]);
        min.min(v);
        max.max(v);
      }
      assertTrue(c.x >= min.x - slack && c.y >= min.y - slack && c.z >= min.z - slack, where + " centre below box");
      assertTrue(c.x <= max.x + slack && c.y <= max.y + slack && c.z <= max.z + slack, where + " centre above box");

      // a sphere and a capsule nearby: distance, cast and penetration are never NaN
      final var up = rotation.transform(new Vector3f(0f, 1f, 0f));
      final var side = rotation.transform(new Vector3f(1f, 0f, 0f));
      final float r = 0.1f * extent;
      final var a = new Vector3f(c).fma(0.4f * extent, up);
      final var b = new Vector3f(a).fma(0.3f * extent, side);
      for (final var end : new Vector3f[] { a, b }) { // sphere (b = a), then capsule
        final var seg = new ConvexTests.SegmentShape();
        seg.a.set(a);
        seg.b.set(end);
        seg.r = r;
        final float gap = ConvexTests.surfaceDistance(seg, shape, n, p);
        assertFalse(Float.isNaN(gap), where + " distance");
        cast.reset(a, end, r, 2f * extent);
        cast.test(hull, new Vector3f(up).negate());
        assertFalse(Float.isNaN(cast.best), where + " cast");
        if (cast.bestCollider != null) {
          assertTrue(cast.bestNormal.isFinite(), where + " cast normal");
        }
        final float depth = cast.penetration(hull, out);
        assertFalse(Float.isNaN(depth), where + " penetration");
        // and starting at the centre, overlapping the hull
        cast.reset(c, new Vector3f(c).fma(end == a ? 0f : 0.3f * extent, side), r, 2f * extent);
        final float inside = cast.penetration(hull, out);
        assertFalse(Float.isNaN(inside), where + " penetration inside");
        if (inside != -Float.MAX_VALUE) {
          assertTrue(out.isFinite(), where + " push direction " + out);
        }
      }
    }
    assertEquals(10_000, accepted + rejected);
    assertTrue(accepted > 0, "no set was accepted");
    assertTrue(rejected > 0, "no set was rejected");
  }
}
