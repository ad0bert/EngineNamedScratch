package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Predicate;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.spatial.SpatialGrid;
import engine.terrain.Heightfield;

/**
 * Rays and sphere casts with {@code Float.MAX_VALUE} or {@code +Infinity} as "no limit" report only colliders they
 * really cross, at the same distance as with a finite limit; capsules and cylinders used to report a phantom hit at
 * about 3.4e38 m when the ray only passed near them.
 */
class UnlimitedRayTest {
  private static final float[] LIMITS = { Float.MAX_VALUE, Float.POSITIVE_INFINITY, 1000f };

  private static Entity add(Scene scene, String name, float x, float y, float z, Collider c) {
    final var e = new Entity(name);
    e.transform().position().set(x, y, z);
    e.add(c);
    scene.add(e);
    return e;
  }

  @Test
  void rayPassingNearACapsuleOrCylinderHitsNothing() {
    for (int k = 0; k < 2; k++) {
      final var scene = new Scene();
      add(scene, "near", 6f, 0f, 0f, k == 0 ? new CapsuleCollider(0.5f, 2f) : new CylinderCollider(0.5f, 2f));
      scene.flush();
      final var physics = new PhysicsSystem(new MessageService());
      physics.syncQueries(scene);
      final var o = new Vector3f(-4.5f, 1.25f, -1.5f);
      final var d = new Vector3f(1f, 0f, 0f);
      for (final float max : new float[] { Float.MAX_VALUE, Float.POSITIVE_INFINITY, 100f }) {
        final String what = (k == 0 ? "capsule" : "cylinder") + " max " + max;
        assertEquals(Optional.empty(), physics.raycast(scene, o, d, max), "raycast " + what);
        assertEquals(Optional.empty(), physics.sphereCast(scene, o, 0.1f, d, max), "sphereCast " + what);
        assertEquals(Optional.empty(), physics.capsuleCast(scene, o, new Vector3f(o).add(0f, 0.2f, 0f), 0.1f, d, max,
            c -> true), "capsuleCast " + what);
      }
    }
  }

  @Test
  void rayCrossingACapsuleOrCylinderHitsAtTheFiniteDistance() {
    final var rnd = new Random(141L);
    final var scene = new Scene();
    final var cap = add(scene, "cap", 3f, 1f, -2f, new CapsuleCollider(0.6f, 1.5f));
    cap.transform().setEulerDegrees(30f, 45f, 10f);
    final var cyl = add(scene, "cyl", -4f, 0f, 5f, new CylinderCollider(0.8f, 1.2f));
    cyl.transform().setEulerDegrees(70f, 0f, 20f);
    scene.flush();
    final var physics = new PhysicsSystem(new MessageService());
    int hits = 0;
    for (final var e : List.of(cap, cyl)) {
      final List<Collider> only = List.of(e.get(Collider.class));
      final var center = e.transform().worldPosition(new Vector3f());
      for (int i = 0; i < 500; i++) {
        final var o = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f)
            .normalize(5f + 40f * rnd.nextFloat()).add(center);
        final var target = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f)
            .mul(0.6f).add(center); // inside the shape
        final var d = new Vector3f(target).sub(o);
        final var finite = physics.raycast(only, o, d, 1000f, c -> true);
        assertTrue(finite.isPresent(), "ray " + o + " " + d + " crosses " + e.name());
        hits++;
        for (final float max : new float[] { Float.MAX_VALUE, Float.POSITIVE_INFINITY }) {
          final var unlimited = physics.raycast(only, o, d, max, c -> true);
          assertTrue(unlimited.isPresent(), "ray " + o + " " + d + " max " + max);
          assertEquals(finite.get().distance(), unlimited.get().distance(), 1e-5f, "ray " + o + " " + d);
          final var sphere = physics.sphereCast(scene, o, 0.05f, d, max, c -> true);
          final var sphereFinite = physics.sphereCast(scene, o, 0.05f, d, 1000f, c -> true);
          assertEquals(sphereFinite.isPresent(), sphere.isPresent(), "sphere " + o + " " + d + " max " + max);
          if (sphere.isPresent()) {
            assertEquals(sphereFinite.get().distance(), sphere.get().distance(), 1e-5f, "sphere " + o + " " + d);
          }
        }
      }
    }
    assertEquals(1000, hits);
  }

  @Test
  void unlimitedRaysAgreeWithFiniteOnesInAMixedScene() {
    final var rnd = new Random(1410L);
    final var scene = new Scene();
    final List<Collider> colliders = new ArrayList<>();
    for (int i = 0; i < 160; i++) {
      final Collider c = switch (i % 4) {
        case 0 -> new CapsuleCollider(0.3f + rnd.nextFloat(), 0.5f + 2f * rnd.nextFloat());
        case 1 -> new CylinderCollider(0.3f + rnd.nextFloat(), 0.5f + 2f * rnd.nextFloat());
        case 2 -> new BoxCollider(0.3f + 2f * rnd.nextFloat(), 0.3f + 2f * rnd.nextFloat(), 0.3f + 2f * rnd.nextFloat());
        default -> new SphereCollider(0.3f + 1.5f * rnd.nextFloat());
      };
      final var e = add(scene, "c" + i, rnd.nextFloat() * 80f - 40f, rnd.nextFloat() * 16f - 6f,
          rnd.nextFloat() * 80f - 40f, c);
      e.transform().setEulerDegrees(rnd.nextFloat() * 360f, rnd.nextFloat() * 360f, rnd.nextFloat() * 360f);
      colliders.add(c);
    }
    final var ground = new Entity("ground");
    ground.transform().position().set(-40f, -10f, -40f);
    final HeightfieldCollider field = Heightfield.generate(21, 21, 4f,
        (x, z) -> 3f * Heightfield.fbm(x, z, 0.05f, 3, 7L)).collider();
    ground.add(field);
    scene.add(ground);
    colliders.add(field);
    // a mesh: a bumpy two-sided sheet, turned
    final int n = 8;
    final float[] positions = new float[n * n * 3];
    for (int z = 0; z < n; z++) {
      for (int x = 0; x < n; x++) {
        final int v = (z * n + x) * 3;
        positions[v] = x * 2f;
        positions[v + 1] = 1.5f * rnd.nextFloat();
        positions[v + 2] = z * 2f;
      }
    }
    final int[] indices = new int[(n - 1) * (n - 1) * 12];
    int k = 0;
    for (int z = 0; z < n - 1; z++) {
      for (int x = 0; x < n - 1; x++) {
        final int a = z * n + x;
        final int[] quad = { a, a + n, a + 1, a + 1, a + n, a + n + 1 };
        for (final int q : quad) {
          indices[k++] = q;
        }
        for (int j = quad.length - 1; j >= 0; j--) { // and the back faces
          indices[k++] = quad[j];
        }
      }
    }
    final MeshCollider mesh = new MeshCollider(positions, indices);
    final var sheet = add(scene, "mesh", -5f, 6f, -5f, mesh);
    sheet.transform().setEulerDegrees(20f, 30f, 0f);
    colliders.add(mesh);
    scene.flush();
    final var physics = new PhysicsSystem(new MessageService());
    physics.syncQueries(scene);

    int hits = 0;
    int capsuleOrCylinderHits = 0;
    final var surfaceHits = new int[6];
    for (int i = 0; i < 3000; i++) {
      final var o = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f)
          .mul(2f * 50f / (float) Math.sqrt(3.0)); // within 50 m of the origin
      final var d = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f);
      final var reference = physics.raycast(scene, o, d, 1000f);
      for (final float max : LIMITS) {
        final var hit = physics.raycast(scene, o, d, max);
        final String what = "ray " + o + " " + d + " max " + max;
        assertEquals(reference.isPresent(), hit.isPresent(), what);
        if (hit.isPresent()) {
          assertSame(reference.get().collider(), hit.get().collider(), what);
          assertEquals(reference.get().distance(), hit.get().distance(), 1e-5f, what);
          assertTrue(hit.get().distance() <= 1e6f, what + ": " + hit.get().distance());
          // a ray starting inside a collider hits it at distance 0, at its origin rather than on the surface
          final double gap = hit.get().distance() == 0f ? 0.0 : surfaceDistance(hit.get().collider(), hit.get().point());
          assertTrue(gap <= 1e-3, what + ": " + hit.get().point() + " is " + gap + " m off " + hit.get().collider());
        }
        // sphere casts do not use the ray functions fixed here; without the heightfield, whose shape-cast candidates
        // are not found for unlimited casts (a separate fault), they must agree as well
        final Predicate<Collider> noField = c -> !c.trigger && !(c instanceof HeightfieldCollider);
        final var sphere = physics.sphereCast(scene, o, 0.1f, d, max, noField);
        final var sphereFinite = physics.sphereCast(scene, o, 0.1f, d, 1000f, noField);
        assertEquals(sphereFinite.isPresent(), sphere.isPresent(), "sphere " + what);
        if (sphere.isPresent()) {
          assertSame(sphereFinite.get().collider(), sphere.get().collider(), "sphere " + what);
          assertEquals(sphereFinite.get().distance(), sphere.get().distance(), 1e-5f, "sphere " + what);
          assertTrue(sphere.get().distance() <= 1e6f, "sphere " + what);
        }
      }
      if (reference.isPresent()) {
        hits++;
        final var c = reference.get().collider();
        surfaceHits[kind(c)]++;
        if (c instanceof CapsuleCollider || c instanceof CylinderCollider) {
          capsuleOrCylinderHits++;
        }
      }
    }
    assertTrue(hits > 500 && capsuleOrCylinderHits > 50, hits + " hits, " + capsuleOrCylinderHits
        + " on capsules and cylinders");
    for (int s = 0; s < surfaceHits.length; s++) {
      assertTrue(surfaceHits[s] > 0, "no hit on collider kind " + s);
    }
  }

  private static int kind(Collider c) {
    return c instanceof CapsuleCollider ? 0 : c instanceof CylinderCollider ? 1 : c instanceof BoxCollider ? 2
        : c instanceof SphereCollider ? 3 : c instanceof HeightfieldCollider ? 4 : 5;
  }

  /** Distance of {@code p} from the collider's surface, in double precision from the world shape's parameters. */
  private static double surfaceDistance(Collider c, Vector3f p) {
    final double px = p.x;
    final double py = p.y;
    final double pz = p.z;
    if (c instanceof SphereCollider s) {
      final var w = s.world();
      return Math.abs(len(px - w.c().x, py - w.c().y, pz - w.c().z) - w.r());
    }
    if (c instanceof CapsuleCollider cap) {
      final var w = cap.world();
      final double bx = w.b.x - w.a.x;
      final double by = w.b.y - w.a.y;
      final double bz = w.b.z - w.a.z;
      final double t = Math.clamp(((px - w.a.x) * bx + (py - w.a.y) * by + (pz - w.a.z) * bz)
          / (bx * bx + by * by + bz * bz), 0.0, 1.0);
      return Math.abs(len(px - w.a.x - t * bx, py - w.a.y - t * by, pz - w.a.z - t * bz) - w.r);
    }
    if (c instanceof CylinderCollider cyl) {
      final var w = cyl.world();
      final double ox = px - w.c.x;
      final double oy = py - w.c.y;
      final double oz = pz - w.c.z;
      final double along = ox * w.u.x + oy * w.u.y + oz * w.u.z;
      final double across = len(ox - along * w.u.x, oy - along * w.u.y, oz - along * w.u.z);
      return Math.abs(Math.max(across - w.r, Math.abs(along) - w.h));
    }
    if (c instanceof BoxCollider b) {
      final var w = b.world();
      double outside = -Double.MAX_VALUE;
      for (int i = 0; i < 3; i++) {
        final var a = w.axes()[i];
        final double along = (px - w.c().x) * a.x + (py - w.c().y) * a.y + (pz - w.c().z) * a.z;
        outside = Math.max(outside, Math.abs(along) - w.half()[i]);
      }
      return Math.abs(outside);
    }
    final var m = (TriangleSurface) c;
    final var near = new SpatialGrid.IntList();
    m.candidates(p.x - 0.01f, p.y - 0.01f, p.z - 0.01f, p.x + 0.01f, p.y + 0.01f, p.z + 0.01f, near);
    double best = Double.MAX_VALUE;
    final var v0 = new Vector3f();
    final var v1 = new Vector3f();
    final var v2 = new Vector3f();
    for (int i = 0; i < near.size(); i++) {
      m.vertex(near.get(i), 0, v0);
      m.vertex(near.get(i), 1, v1);
      m.vertex(near.get(i), 2, v2);
      best = Math.min(best, triangleDistance(px, py, pz, v0, v1, v2));
    }
    return best;
  }

  private static double len(double x, double y, double z) {
    return Math.sqrt(x * x + y * y + z * z);
  }

  /** Distance from a point to a triangle (Ericson's closest point on a triangle), in double precision. */
  private static double triangleDistance(double px, double py, double pz, Vector3f a, Vector3f b, Vector3f c) {
    final double[] ab = { b.x - a.x, b.y - a.y, b.z - a.z };
    final double[] ac = { c.x - a.x, c.y - a.y, c.z - a.z };
    final double[] ap = { px - a.x, py - a.y, pz - a.z };
    final double d1 = dot(ab, ap);
    final double d2 = dot(ac, ap);
    if (d1 <= 0 && d2 <= 0) {
      return len(ap[0], ap[1], ap[2]);
    }
    final double[] bp = { px - b.x, py - b.y, pz - b.z };
    final double d3 = dot(ab, bp);
    final double d4 = dot(ac, bp);
    if (d3 >= 0 && d4 <= d3) {
      return len(bp[0], bp[1], bp[2]);
    }
    final double vc = d1 * d4 - d3 * d2;
    if (vc <= 0 && d1 >= 0 && d3 <= 0) {
      return pointAt(px, py, pz, a, ab, d1 / (d1 - d3), ac, 0);
    }
    final double[] cp = { px - c.x, py - c.y, pz - c.z };
    final double d5 = dot(ab, cp);
    final double d6 = dot(ac, cp);
    if (d6 >= 0 && d5 <= d6) {
      return len(cp[0], cp[1], cp[2]);
    }
    final double vb = d5 * d2 - d1 * d6;
    if (vb <= 0 && d2 >= 0 && d6 <= 0) {
      return pointAt(px, py, pz, a, ab, 0, ac, d2 / (d2 - d6));
    }
    final double va = d3 * d6 - d5 * d4;
    if (va <= 0 && d4 - d3 >= 0 && d5 - d6 >= 0) {
      final double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
      // on edge bc: b + w (c - b) = a + (1 - w) ab + w ac
      return pointAt(px, py, pz, a, ab, 1 - w, ac, w);
    }
    final double denom = 1 / (va + vb + vc);
    return pointAt(px, py, pz, a, ab, vb * denom, ac, vc * denom);
  }

  private static double pointAt(double px, double py, double pz, Vector3f a, double[] ab, double s, double[] ac,
      double t) {
    return len(px - (a.x + s * ab[0] + t * ac[0]), py - (a.y + s * ab[1] + t * ac[1]),
        pz - (a.z + s * ab[2] + t * ac[2]));
  }

  private static double dot(double[] u, double[] v) {
    return u[0] * v[0] + u[1] * v[1] + u[2] * v[2];
  }
}
