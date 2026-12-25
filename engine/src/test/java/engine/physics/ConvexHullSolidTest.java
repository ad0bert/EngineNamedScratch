package engine.physics;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.render.MeshData;
import engine.render.MeshFactory;

/**
 * Every convex hull the engine accepts is a closed solid with valid mass properties, also for thin point clouds (#128),
 * so that thin or scanned assets used as dynamic bodies land instead of filling the physics with NaN.
 */
class ConvexHullSolidTest {
  /** Input points may lie this far (times the point set's size) outside a face; see the class javadoc. */
  private static final double OUTSIDE_TOLERANCE = 2e-5;

  private static ConvexHullCollider attach(ConvexHullCollider hull) {
    new Entity("hull").add(hull);
    return hull;
  }

  /** A thin cloud and the box it was drawn from: {@code size} (full extents) turned by {@code rotation}. */
  private record ThinSet(float[] points, Vector3f size, Quaternionf rotation) {
  }

  /**
   * QA's thin point clouds from #127: 4 to 32 points, 0.1 to 10 m, thickness up to {@code maxThickness} of the extent
   * (or log-uniform 1e-9 to 1e-3 if {@code logThickness}), aspect 0.05 to 1, random rotation, no offset.
   */
  private static ThinSet thinSet(Random random, double maxThickness, boolean logThickness) {
    final int count = 4 + random.nextInt(29);
    final float extent = (float) Math.pow(10, -1 + 2 * random.nextDouble());
    final double thickness = logThickness ? Math.pow(10, -9 + 6 * random.nextDouble()) * extent
        : random.nextDouble() * maxThickness * extent;
    final float aspect = 0.05f + 0.95f * random.nextFloat();
    final var rotation = new Quaternionf().rotateAxis((float) (random.nextDouble() * 2 * Math.PI),
        new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f).normalize());
    final float[] points = new float[count * 3];
    final var v = new Vector3f();
    for (int i = 0; i < count; i++) {
      rotation.transform(v.set((random.nextFloat() - 0.5f) * extent,
          (float) ((random.nextDouble() - 0.5) * thickness), (random.nextFloat() - 0.5f) * extent * aspect));
      points[i * 3] = v.x;
      points[i * 3 + 1] = v.y;
      points[i * 3 + 2] = v.z;
    }
    return new ThinSet(points, new Vector3f(extent, (float) thickness, extent * aspect), rotation);
  }

  /** As {@link #thinSet}, thickness 0 / linear up to 1e-3 / log by {@code mode}, a quarter offset 1000 x extent. */
  private static float[] thinCloudSomewhere(Random random, int mode) {
    final int count = 4 + random.nextInt(29);
    final float extent = (float) Math.pow(10, -1 + 2 * random.nextDouble());
    final double thickness = switch (mode) {
      case 0 -> 0;
      case 1 -> random.nextDouble() * 1e-3 * extent;
      default -> Math.pow(10, -9 + 6 * random.nextDouble()) * extent;
    };
    final float aspect = 0.05f + 0.95f * random.nextFloat();
    final var rotation = new Quaternionf().rotateAxis((float) (random.nextDouble() * 2 * Math.PI),
        new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f).normalize());
    final var shift = new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f)
        .mul(random.nextInt(4) == 0 ? 1000f * extent : extent);
    final float[] points = new float[count * 3];
    final var v = new Vector3f();
    for (int i = 0; i < count; i++) {
      rotation.transform(v.set((random.nextFloat() - 0.5f) * extent,
          (float) ((random.nextDouble() - 0.5) * thickness), (random.nextFloat() - 0.5f) * extent * aspect)).add(shift);
      points[i * 3] = v.x;
      points[i * 3 + 1] = v.y;
      points[i * 3 + 2] = v.z;
    }
    return points;
  }

  /** Null if the faces close up (each edge in two faces, once each way, every vertex used, V - E + F = 2). */
  private static String topologyProblem(HullBuilder.Hull hull) {
    final Map<Long, Integer> edges = new HashMap<>();
    final boolean[] used = new boolean[hull.vertexCount()];
    for (int f = 0; f < hull.faceCount(); f++) {
      final int start = hull.faceStart()[f];
      final int end = hull.faceStart()[f + 1];
      if (end - start < 3) {
        return "face " + f + " has " + (end - start) + " corners";
      }
      for (int k = start; k < end; k++) {
        final int a = hull.faceIndices()[k];
        final int b = hull.faceIndices()[k + 1 < end ? k + 1 : start];
        used[a] = true;
        if (edges.merge((long) a << 32 | b, 1, Integer::sum) > 1) {
          return "edge " + a + "-" + b + " is in two faces the same way";
        }
      }
    }
    for (final long e : edges.keySet()) {
      if (!edges.containsKey(e << 32 | e >>> 32)) {
        return "edge " + (e >>> 32) + "-" + (int) e + " is in one face only";
      }
    }
    for (int i = 0; i < used.length; i++) {
      if (!used[i]) {
        return "vertex " + i + " is in no face";
      }
    }
    final int euler = hull.vertexCount() - edges.size() / 2 + hull.faceCount();
    return euler == 2 ? null : "V - E + F = " + euler;
  }

  /** The builder's size of a point set: the largest distance between two of its axis-extreme points. */
  private static double size(float[] p) {
    final int[] extremes = new int[6];
    for (int i = 0; i < p.length / 3; i++) {
      for (int k = 0; k < 3; k++) {
        if (p[i * 3 + k] < p[extremes[k * 2] * 3 + k]) {
          extremes[k * 2] = i;
        }
        if (p[i * 3 + k] > p[extremes[k * 2 + 1] * 3 + k]) {
          extremes[k * 2 + 1] = i;
        }
      }
    }
    double far = 0;
    for (int x = 0; x < 6; x++) {
      for (int y = x + 1; y < 6; y++) {
        double d = 0;
        for (int k = 0; k < 3; k++) {
          final double dk = (double) p[extremes[x] * 3 + k] - p[extremes[y] * 3 + k];
          d += dk * dk;
        }
        far = Math.max(far, d);
      }
    }
    return Math.sqrt(far);
  }

  /** How far the farthest input point lies outside a face plane of the hull, relative to the point set's size. */
  private static double outside(HullBuilder.Hull hull, float[] points) {
    final float[] v = hull.vertices();
    double worst = 0;
    for (int f = 0; f < hull.faceCount(); f++) {
      final double nx = hull.normals()[f * 3];
      final double ny = hull.normals()[f * 3 + 1];
      final double nz = hull.normals()[f * 3 + 2];
      final int i0 = hull.faceIndices()[hull.faceStart()[f]];
      final double d = nx * v[i0 * 3] + ny * v[i0 * 3 + 1] + nz * v[i0 * 3 + 2];
      for (int i = 0; i < points.length / 3; i++) {
        worst = Math.max(worst, nx * points[i * 3] + ny * points[i * 3 + 1] + nz * points[i * 3 + 2] - d);
      }
    }
    return worst / size(points);
  }

  /** Checks an accepted hull is a closed solid around its points with valid mass properties. */
  private static void assertSolid(ConvexHullCollider hull, float[] points, String where) {
    final var shape = hull.world();
    assertNull(topologyProblem(shape.hull), where);
    if (points.length / 3 <= ConvexHullCollider.DEFAULT_MAX_VERTICES) {
      final double out = outside(shape.hull, points);
      assertTrue(out <= OUTSIDE_TOLERANCE, where + " a point lies " + out + " x size outside");
    }
    assertTrue(Float.isFinite(hull.localVolume()) && hull.localVolume() > 0f, where + " volume");
    assertTrue(hull.worldCenter(new Vector3f()).isFinite(), where + " centre");
    assertTrue(Float.isFinite(hull.boundingRadius()), where + " radius");
    final var inertia = new Matrix3f().zero();
    hull.addCachedInertia(1f, inertia); // local frame: the entity sits at the origin, unrotated
    assertTrue(inertia.isFinite(), where + " inertia " + inertia);
    assertTrue(inertia.m00 > 0f && inertia.m11 > 0f && inertia.m22 > 0f, where + " inertia diagonal " + inertia);
    final float slack = 1e-5f * (inertia.m00 + inertia.m11 + inertia.m22);
    assertTrue(inertia.m00 + inertia.m11 >= inertia.m22 - slack && inertia.m11 + inertia.m22 >= inertia.m00 - slack
        && inertia.m22 + inertia.m00 >= inertia.m11 - slack, where + " triangle inequality " + inertia);
  }

  @Test
  void thinPointSetsGiveClosedSolidHullsOrAreRejected() {
    final var random = new Random(128);
    int accepted = 0;
    final int[] acceptedByMode = new int[3];
    for (int set = 0; set < 12_000; set++) {
      final int mode = set % 3; // thickness 0, linear up to 1e-3, log-uniform 1e-9 to 1e-3
      final float[] points = thinCloudSomewhere(random, mode);
      final ConvexHullCollider hull;
      try {
        hull = attach(new ConvexHullCollider(points));
      } catch (IllegalArgumentException rejected) {
        continue;
      } catch (RuntimeException other) {
        fail("set " + set + " threw " + other);
        return;
      }
      accepted++;
      acceptedByMode[mode]++;
      assertSolid(hull, points, "set " + set);
    }
    assertTrue(acceptedByMode[1] > 3_500, "linear thickness: " + acceptedByMode[1] + " accepted");
    assertTrue(acceptedByMode[2] > 500, "log thickness: " + acceptedByMode[2] + " accepted");
    assertTrue(accepted > 4_000, accepted + " accepted");
  }

  /**
   * QA's drop test from #127 ({@code Solo125}): with the old builder 1 of 1,464 hulls (linear thickness, seed 5) and
   * 2 of 446 (log thickness) spun up to 2e4 to 1e9 rad/s or went NaN. Now every drop stays finite and below 1e4 rad/s
   * at every step. A rigid thin plate that hits the floor on an edge at 15 m/s may still turn at a few hundred rad/s,
   * a {@link BoxCollider} too (the literal "below 100 rad/s" of #128 is out of reach for any collider). So, per seed,
   * the hull of each cloud's box (its 8 corners, same size and rotation) passes 100 rad/s about as often as that
   * {@link BoxCollider} does: the hull collider spins up no more than a box of the same shape. The clouds themselves
   * pass 100 rad/s more often than their boxes (smaller, with sharper corners), but at most twice as often.
   */
  @Test
  void thinHullsDroppedOnAFloorStayFiniteAndSpinLikeBoxes() {
    for (final long seed : new long[] { 5, 77, 11 }) {
      for (final boolean logThickness : new boolean[] { false, true }) {
        final var random = new Random(seed);
        int accepted = 0;
        int cloudsFast = 0;
        float cloudMax = 0f;
        int hullBoxesFast = 0;
        int boxesFast = 0;
        // the first 1,500 sets are QA's; more log sets so that enough hulls are accepted
        for (int set = 0; set < (logThickness ? 2_000 : 1_500); set++) {
          final ThinSet thin = thinSet(random, 1e-3, logThickness);
          final ConvexHullCollider hull;
          try {
            hull = new ConvexHullCollider(thin.points());
          } catch (IllegalArgumentException rejected) {
            continue;
          }
          accepted++;
          final String where = "seed " + seed + (logThickness ? " log" : " linear") + " set " + set;
          final float cloudSpeed = drop(hull, new Quaternionf(), where);
          cloudMax = Math.max(cloudMax, cloudSpeed);
          if (cloudSpeed > 100f) {
            cloudsFast++;
          }
          final var size = thin.size();
          final float[] corners = new float[24];
          for (int i = 0; i < 8; i++) {
            corners[i * 3] = ((i & 1) == 0 ? -0.5f : 0.5f) * size.x;
            corners[i * 3 + 1] = ((i & 2) == 0 ? -0.5f : 0.5f) * size.y;
            corners[i * 3 + 2] = ((i & 4) == 0 ? -0.5f : 0.5f) * size.z;
          }
          final ConvexHullCollider hullBox;
          try {
            hullBox = new ConvexHullCollider(corners);
          } catch (IllegalArgumentException rejected) {
            continue; // the box is relatively thinner than the cloud (its size is larger); rare
          }
          if (drop(hullBox, thin.rotation(), where + " hull box") > 100f) {
            hullBoxesFast++;
          }
          if (drop(new BoxCollider(size.x / 2, size.y / 2, size.z / 2), thin.rotation(), where + " box") > 100f) {
            boxesFast++;
          }
        }
        final String what = "seed " + seed + (logThickness ? " log" : " linear") + ": " + accepted
            + " accepted; above 100 rad/s: " + cloudsFast + " clouds, " + hullBoxesFast + " hull boxes, " + boxesFast
            + " boxes; fastest cloud " + cloudMax;
        assertTrue(accepted >= (logThickness ? 500 : 1_400), what);
        assertTrue(hullBoxesFast <= boxesFast + Math.max(5, boxesFast / 50), what);
        // the irregular clouds tip over sharper corners than their boxes: today 1.6 to 1.9 times as many pass 100 rad/s
        assertTrue(cloudsFast <= 2 * boxesFast, what);
      }
    }
  }

  /** Drops the collider from 12 m onto a floor for 5 s; checks it stays finite, returns its top angular speed. */
  private static float drop(Collider collider, Quaternionf rotation, String where) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(50f, 0.5f, 50f));
    scene.add(floor);
    final var body = new Entity("body");
    body.transform().position().set(0f, 12f, 0f);
    body.transform().rotation().set(rotation);
    body.add(collider);
    final var rb = body.add(new Rigidbody());
    scene.add(body);
    scene.flush();
    float fastest = 0f;
    for (int step = 0; step < 300; step++) {
      physics.update(scene, 1.0 / 60);
      final var t = body.transform();
      final String at = where + " step " + step;
      assertTrue(t.position().isFinite() && t.rotation().isFinite(), at + " transform " + t.position());
      assertTrue(rb.velocity.isFinite() && rb.angularVelocity.isFinite(), at + " velocity " + rb.angularVelocity);
      fastest = Math.max(fastest, rb.angularVelocity.length());
      assertTrue(fastest < 1e4f, at + " spins at " + fastest + " rad/s");
    }
    return fastest;
  }

  /**
   * QA's thin boxes from #128 round 1 (1 mm x 15 m plank, 1 mm x 20 m sheet, 1 cm x 200 m slab, 0.01 mm foil) build
   * on v0.15.0 and keep building, axis-aligned or rotated, with their real volume, and land on a floor (#127's 1e-5
   * flatness tolerance is the only limit).
   */
  @Test
  void thinRealBoxesAreAcceptedAtAnyRotationAndLand() {
    final float[][] sizes = { { 15f, 0.001f, 0.1f }, { 20f, 0.001f, 20f }, { 200f, 0.01f, 6f },
        { 0.3f, 0.00001f, 0.3f }, { 10f, 0.001f, 10f } };
    for (final float[] size : sizes) {
      final List<Vector3f> corners = new ArrayList<>();
      box(corners, size[0], size[1], size[2]);
      final float volume = size[0] * size[1] * size[2];
      for (final var rotation : new Quaternionf[] { new Quaternionf(), new Quaternionf().rotateXYZ(0.3f, 0.7f, 1.1f) }) {
        final float[] points = new float[24];
        final var w = new Vector3f();
        for (int i = 0; i < 8; i++) {
          rotation.transform(w.set(corners.get(i)));
          points[i * 3] = w.x;
          points[i * 3 + 1] = w.y;
          points[i * 3 + 2] = w.z;
        }
        final String where = size[0] + " x " + size[1] + " x " + size[2] + " turned " + rotation;
        final ConvexHullCollider hull;
        try {
          hull = new ConvexHullCollider(points);
        } catch (IllegalArgumentException e) {
          fail(where + " was rejected: " + e.getMessage());
          return;
        }
        assertSolid(attach(new ConvexHullCollider(points)), points, where);
        assertTrue(Math.abs(hull.localVolume() - volume) <= 1e-3f * volume, where + " volume " + hull.localVolume());
        drop(hull, new Quaternionf(), where);
        if (size[0] <= 50f) { // the 200 m slab is wider than the floor, and tips over its edge like a BoxCollider
          assertTrue(hull.entity().transform().position().y > -0.1f, where + " fell through the floor");
        }
      }
    }
  }

  /** QA's scene from #127: about 400 thin bodies; with the old builder 80 went NaN and the broadphase threw. */
  @Test
  void aSceneOfFourHundredThinHullsStaysFinite() {
    for (final float spacing : new float[] { 25f, 6f }) {
      final var random = new Random(spacing > 10f ? 3 : 2);
      final var physics = new PhysicsSystem(new MessageService());
      final var scene = new Scene();
      final var floor = new Entity("floor");
      floor.transform().position().set(0f, -0.5f, 0f);
      floor.add(new BoxCollider(500f, 0.5f, 500f));
      scene.add(floor);
      final List<Entity> bodies = new ArrayList<>();
      for (int set = 0; bodies.size() < 400; set++) {
        final float[] points = thinCloudSomewhere(random, 1 + set % 2);
        centre(points);
        final ConvexHullCollider hull;
        try {
          hull = new ConvexHullCollider(points);
        } catch (IllegalArgumentException rejected) {
          continue;
        }
        final int i = bodies.size();
        final var body = new Entity("body" + i);
        body.transform().position().set((i % 20 - 10) * spacing, 15f + i / 20 * 0.5f, (i / 20 - 10) * spacing);
        body.add(hull);
        body.add(new Rigidbody());
        scene.add(body);
        bodies.add(body);
      }
      scene.flush();
      for (int step = 0; step < 300; step++) {
        physics.update(scene, 1.0 / 60);
        for (final var body : bodies) {
          final var rb = body.get(Rigidbody.class);
          final var t = body.transform();
          assertTrue(t.position().isFinite() && t.rotation().isFinite() && rb.velocity.isFinite()
              && rb.angularVelocity.isFinite(), "spacing " + spacing + " step " + step + " " + body.name());
        }
      }
    }
  }

  private static void centre(float[] points) {
    final int n = points.length / 3;
    for (int k = 0; k < 3; k++) {
      float mean = 0f;
      for (int i = 0; i < n; i++) {
        mean += points[i * 3 + k];
      }
      mean /= n;
      for (int i = 0; i < n; i++) {
        points[i * 3 + k] -= mean;
      }
    }
  }

  @Test
  void wellFormedHullsAreAcceptedAndSolid() {
    // QA's random clouds from #127: 4 to 84 points, 1 cm to 100 m, offset by 3 m
    var random = new Random(31);
    for (int set = 0; set < 20_000; set++) {
      final int n = 4 + random.nextInt(80);
      final float s = (float) Math.pow(10, -2 + 4 * random.nextDouble());
      final float[] points = new float[n * 3];
      for (int i = 0; i < points.length; i++) {
        points[i] = (random.nextFloat() - 0.5f) * s * (i % 3 == 1 ? 0.01f + random.nextFloat() : 1f) + 3f;
      }
      assertSolid(attach(new ConvexHullCollider(points)), points, "cloud " + set);
    }
    // points on a sphere, 1 mm to 10 km, some far from the origin
    random = new Random(7);
    for (int set = 0; set < 2_000; set++) {
      final int count = 4 + random.nextInt(197);
      final float radius = (float) Math.pow(10, -3 + 7 * random.nextDouble());
      final float offset = random.nextBoolean() ? 0f : Math.min(1e5f, radius * 1000f);
      final var points = new float[count * 3];
      final var v = new Vector3f();
      for (int i = 0; i < count; i++) {
        v.set((float) random.nextGaussian(), (float) random.nextGaussian(), (float) random.nextGaussian())
            .normalize(radius).add(offset, -offset / 2f, offset / 3f);
        points[i * 3] = v.x;
        points[i * 3 + 1] = v.y;
        points[i * 3 + 2] = v.z;
      }
      try {
        assertSolid(attach(new ConvexHullCollider(points)), points, "sphere " + set);
      } catch (IllegalArgumentException e) {
        fail("sphere " + set + " was rejected: " + e.getMessage());
      }
    }
  }

  /** QA's game shapes from #127 are all accepted, and their hulls are closed solids. */
  @Test
  void gameShapesAreAcceptedAndSolid() {
    final var random = new Random(99);
    final List<Vector3f> v = new ArrayList<>();
    for (int set = 0; set < 10_000; set++) {
      final float length = 0.05f + random.nextFloat() * 10f;
      final float width = 0.05f + random.nextFloat() * 3f;
      final float thick = (float) Math.pow(10, -3 + 2 * random.nextDouble()); // 1 mm to 10 cm
      v.clear();
      final String kind;
      switch (set % 5) {
        case 0 -> { // plank
          box(v, length, thick, width);
          kind = "plank";
        }
        case 1 -> { // wedge
          final float h = thick + random.nextFloat() * length;
          for (final float z : new float[] { -width / 2, width / 2 }) {
            v.add(new Vector3f(0, 0, z));
            v.add(new Vector3f(length, 0, z));
            v.add(new Vector3f(0, h, z));
          }
          kind = "wedge";
        }
        case 2 -> { // ramp: rise thick over length
          for (final float z : new float[] { -width / 2, width / 2 }) {
            v.add(new Vector3f(0, 0, z));
            v.add(new Vector3f(length, 0, z));
            v.add(new Vector3f(length, thick, z));
          }
          kind = "ramp";
        }
        case 3 -> { // disc / coin
          final int segments = 8 + random.nextInt(57);
          final float r = 0.01f + random.nextFloat();
          for (int k = 0; k < segments; k++) {
            final double a = 2 * Math.PI * k / segments;
            for (final float y : new float[] { -thick / 2, thick / 2 }) {
              v.add(new Vector3f((float) (r * Math.cos(a)), y, (float) (r * Math.sin(a))));
            }
          }
          kind = "disc";
        }
        default -> { // subdivided sheet: extra points on the big faces
          box(v, length, thick, width);
          final int extra = 10 + random.nextInt(50);
          for (int k = 0; k < extra; k++) {
            v.add(new Vector3f((random.nextFloat() - 0.5f) * length, (random.nextBoolean() ? 0.5f : -0.5f) * thick,
                (random.nextFloat() - 0.5f) * width));
          }
          kind = "sheet";
        }
      }
      final var shift = new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f)
          .mul(200f);
      final var rotation = random.nextInt(3) == 0 ? new Quaternionf()
          : new Quaternionf().rotateAxis((float) (random.nextDouble() * 2 * Math.PI), new Vector3f(
              random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f).normalize());
      final float[] points = new float[v.size() * 3];
      final var w = new Vector3f();
      for (int i = 0; i < v.size(); i++) {
        rotation.transform(w.set(v.get(i))).add(shift);
        points[i * 3] = w.x;
        points[i * 3 + 1] = w.y;
        points[i * 3 + 2] = w.z;
      }
      try {
        assertSolid(attach(new ConvexHullCollider(points)), points, kind + " " + set);
      } catch (IllegalArgumentException e) {
        fail(kind + " " + set + " was rejected: " + e.getMessage());
      }
    }
    for (final float s : new float[] { 0.001f, 0.01f, 1f, 100f, 1000f }) {
      for (final MeshData mesh : new MeshData[] { MeshFactory.cube(s), MeshFactory.sphere(s, 16, 12) }) {
        final var points = new float[mesh.vertexCount() * 3];
        for (int i = 0; i < mesh.vertexCount(); i++) {
          System.arraycopy(mesh.vertices(), i * MeshData.FLOATS_PER_VERTEX, points, i * 3, 3);
        }
        assertSolid(attach(new ConvexHullCollider(mesh)), points, "mesh at " + s);
      }
    }
  }

  private static void box(List<Vector3f> dest, float x, float y, float z) {
    for (int i = 0; i < 8; i++) {
      dest.add(new Vector3f((i & 1) == 0 ? -x / 2 : x / 2, (i & 2) == 0 ? -y / 2 : y / 2,
          (i & 4) == 0 ? -z / 2 : z / 2));
    }
  }

  /**
   * The distinct points of the thin set whose old hull had I = (21.2, -491.7, -513.0) at volume 0.63 (QA on #127).
   */
  @Test
  void qaNegativeInertiaSetIsASolid() {
    final float[] points = { 11.943741f, -0.005126983f, -25.948874f, -25.26285f, 0.43256247f, -18.110775f, 22.535938f,
        -0.46752897f, 29.513182f, -28.115046f, 0.27819964f, 15.535763f, 21.272274f, -0.26218128f, -2.7986178f,
        14.148716f, -0.05336891f, -23.01216f, 1.5271559f, -0.006675842f, -2.4209316f, 24.508497f, -0.32797948f,
        1.0362333f };
    final ConvexHullCollider hull;
    try {
      hull = attach(new ConvexHullCollider(points));
    } catch (IllegalArgumentException rejected) {
      return; // rejecting it is fine too
    }
    assertSolid(hull, points, "QA set");
  }

}
