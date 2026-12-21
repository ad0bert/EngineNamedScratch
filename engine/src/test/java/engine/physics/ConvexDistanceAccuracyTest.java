package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;

/**
 * GJK distances against tilted cylinders and arbitrarily rotated boxes and hulls match independent double-precision
 * references, and shapes that are apart are never reported as overlapping (#88). Two causes: the cylinder's support
 * function scaled rounding noise along the axis up to the radius for nearly axial directions (a support point off
 * the cylinder), and GJK's tetrahedron test trusted the side of a vertex lying in its face's plane (a flat
 * tetrahedron, as a segment and a box edge make), so every face could be skipped and the origin taken as inside.
 */
class ConvexDistanceAccuracyTest {
  private static final double MM = 1e-3;

  // ---- double-precision references -------------------------------------------------------------------------

  /** Columns of the rotation matrix of the quaternion (x, y, z, w), normalized in double. */
  private static double[][] axes(double qx, double qy, double qz, double qw) {
    final double len = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
    final double x = qx / len;
    final double y = qy / len;
    final double z = qz / len;
    final double w = qw / len;
    return new double[][] { { 1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w) },
        { 2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w) },
        { 2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y) } };
  }

  private static double dot(double[] a, double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  private static double[] lerp(double[] a, double[] b, double t) {
    return new double[] { a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]), a[2] + t * (b[2] - a[2]) };
  }

  private static double[] d3(Vector3f v) {
    return new double[] { v.x, v.y, v.z };
  }

  /** An oriented box: centre, unit axes, half extents. */
  private record RefBox(double[] c, double[][] axes, double[] half) {
    double distance(double[] p) {
      double s = 0;
      for (int i = 0; i < 3; i++) {
        final double along = (p[0] - this.c[0]) * this.axes[i][0] + (p[1] - this.c[1]) * this.axes[i][1]
            + (p[2] - this.c[2]) * this.axes[i][2];
        final double out = Math.abs(along) - this.half[i];
        if (out > 0) {
          s += out * out;
        }
      }
      return Math.sqrt(s);
    }

    /** The 8 corners. */
    double[][] corners() {
      final double[][] p = new double[8][];
      for (int k = 0; k < 8; k++) {
        p[k] = this.c.clone();
        for (int i = 0; i < 3; i++) {
          final double s = (k >> i & 1) == 0 ? -this.half[i] : this.half[i];
          for (int j = 0; j < 3; j++) {
            p[k][j] += s * this.axes[i][j];
          }
        }
      }
      return p;
    }
  }

  /** A solid cylinder: centre, unit axis, half length, radius. */
  private record RefCylinder(double[] c, double[] u, double h, double r) {
    double distance(double[] p) {
      final double[] q = { p[0] - this.c[0], p[1] - this.c[1], p[2] - this.c[2] };
      final double a = dot(q, this.u);
      final double radial = Math.sqrt(Math.max(0, dot(q, q) - a * a));
      final double dr = Math.max(radial - this.r, 0);
      final double da = Math.max(Math.abs(a) - this.h, 0);
      return Math.sqrt(dr * dr + da * da);
    }
  }

  private interface PointDistance {
    double at(double[] p);
  }

  /**
   * Minimum of the distance to a convex set over the segment a-b (golden-section search: the distance to a convex
   * set is convex along a line); also returns the minimizing parameter in {@code t[0]} if given.
   */
  private static double segment(double[] a, double[] b, PointDistance f, double[] t) {
    final double g = (Math.sqrt(5) - 1) / 2;
    double lo = 0;
    double hi = 1;
    double x1 = hi - g * (hi - lo);
    double x2 = lo + g * (hi - lo);
    double f1 = f.at(lerp(a, b, x1));
    double f2 = f.at(lerp(a, b, x2));
    for (int k = 0; k < 60; k++) {
      if (f1 < f2) {
        hi = x2;
        x2 = x1;
        f2 = f1;
        x1 = hi - g * (hi - lo);
        f1 = f.at(lerp(a, b, x1));
      } else {
        lo = x1;
        x1 = x2;
        f1 = f2;
        x2 = lo + g * (hi - lo);
        f2 = f.at(lerp(a, b, x2));
      }
    }
    double best = Math.min(f1, f2);
    double bestT = f1 < f2 ? x1 : x2;
    for (final double end : new double[] { 0, 1 }) {
      final double v = f.at(lerp(a, b, end));
      if (v < best) {
        best = v;
        bestT = end;
      }
    }
    if (t != null) {
      t[0] = bestT;
    }
    return best;
  }

  private static final int[][] EDGES = { { 0, 1 }, { 2, 3 }, { 4, 5 }, { 6, 7 }, { 0, 2 }, { 1, 3 }, { 4, 6 },
      { 5, 7 }, { 0, 4 }, { 1, 5 }, { 2, 6 }, { 3, 7 } };

  /** Distance between two boxes: the closest points of disjoint polytopes always lie on an edge of one of them. */
  private static double boxBox(RefBox a, RefBox b) {
    double best = Double.MAX_VALUE;
    for (int pass = 0; pass < 2; pass++) {
      final RefBox from = pass == 0 ? a : b;
      final RefBox to = pass == 0 ? b : a;
      final double[][] p = from.corners();
      for (final int[] e : EDGES) {
        best = Math.min(best, segment(p[e[0]], p[e[1]], to::distance, null));
        if (best == 0) {
          return 0;
        }
      }
    }
    return best;
  }

  // ---- random poses ------------------------------------------------------------------------------------------

  /** A uniformly random unit quaternion (x, y, z, w). */
  private static float[] randomRotation(Random rnd) {
    final double x = rnd.nextGaussian();
    final double y = rnd.nextGaussian();
    final double z = rnd.nextGaussian();
    final double w = rnd.nextGaussian();
    final double len = Math.sqrt(x * x + y * y + z * z + w * w);
    return new float[] { (float) (x / len), (float) (y / len), (float) (z / len), (float) (w / len) };
  }

  private static float range(Random rnd, float lo, float hi) {
    return lo + rnd.nextFloat() * (hi - lo);
  }

  /** Places the entity at a random position in [-2, 2]^3 with the rotation q; returns the reference axes. */
  private static double[][] pose(Entity e, Random rnd, float[] q) {
    e.transform().position().set(range(rnd, -2f, 2f), range(rnd, -2f, 2f), range(rnd, -2f, 2f));
    e.transform().rotation().set(q[0], q[1], q[2], q[3]);
    return axes(q[0], q[1], q[2], q[3]);
  }

  private static void randomSegment(Random rnd, ConvexTests.SegmentShape s, boolean sphere) {
    s.a.set(range(rnd, -2f, 2f), range(rnd, -2f, 2f), range(rnd, -2f, 2f));
    s.b.set(s.a);
    if (!sphere) {
      s.b.add(range(rnd, -1f, 1f), range(rnd, -1f, 1f), range(rnd, -1f, 1f));
    }
    s.r = range(rnd, 0.05f, 0.5f);
  }

  /** Statistics of one comparison against a reference. */
  private static final class Check {
    int pairs;
    int apart;
    double worst;
    String worstCase = "";
    int falseOverlaps;
    String firstFalseOverlap = "";

    /** {@code gap} from surfaceDistance, {@code ref} the true surface gap, {@code core} the true gap of the cores. */
    void add(float gap, double ref, double core, String what) {
      this.pairs++;
      if (ref >= MM) {
        this.apart++;
        if (gap == -Float.MAX_VALUE || gap < 0f) {
          if (this.falseOverlaps++ == 0) {
            this.firstFalseOverlap = what + ": " + gap + " for a gap of " + ref;
          }
        }
      }
      if (core > 1e-4) { // GJK gives a distance as long as the cores are apart
        final double err = gap == -Float.MAX_VALUE ? Double.MAX_VALUE : Math.abs(gap - ref);
        if (err > this.worst) {
          this.worst = err;
          this.worstCase = what + ": " + gap + " vs reference " + ref;
        }
      }
    }

    void verify(String name, int minApart) {
      assertTrue(this.apart >= minApart, name + ": only " + this.apart + " of " + this.pairs + " pairs apart");
      assertEquals(0, this.falseOverlaps, name + ": apart but reported overlapping, first " + this.firstFalseOverlap);
      assertTrue(this.worst <= MM, name + ": worst error " + this.worst + " m (" + this.worstCase + ")");
    }
  }

  // ---- criterion 1: cylinder support -------------------------------------------------------------------------

  @Test
  void cylinderSupportStaysOnTheCylinderAndIsFarthestForEveryDirection() {
    final var rnd = new Random(88);
    final var e = new Entity("cylinder");
    final var cyl = new CylinderCollider(1f, 1f);
    e.add(cyl);
    final var d = new Vector3f();
    final var p = new Vector3f();
    int checked = 0;
    int nearAxial = 0;
    double worstOutside = 0;
    double worstDot = 0;
    for (int i = 0; i < 12_000; i++) {
      cyl.radius = range(rnd, 0.05f, 2f);
      cyl.halfHeight = range(rnd, 0.05f, 2f);
      cyl.axis = rnd.nextInt(3);
      final float[] q = randomRotation(rnd);
      pose(e, rnd, q);
      final var s = cyl.world();
      // the reference cylinder from the entity's rotation in double; the shape's core is the cylinder shrunk by its
      // rounding (the rounding is added back as a radius), which is what its support function describes
      final double[] u = axes(q[0], q[1], q[2], q[3])[cyl.axis];
      final double[] c = d3(e.transform().position());
      final double h = cyl.halfHeight - s.round;
      final double r = cyl.radius - s.round;
      for (int k = 0; k < 4; k++) {
        final double[] dir;
        if (k < 2) {
          // within 1e-4 rad of the axis (k = 0: along it, k = 1: against it), down to exactly axial
          final double angle = rnd.nextInt(8) == 0 ? 0 : 1e-4 * Math.pow(10, -6 * rnd.nextDouble());
          final double[] across = { rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian() };
          final double along = dot(across, u);
          for (int j = 0; j < 3; j++) {
            across[j] -= along * u[j];
          }
          final double len = Math.sqrt(dot(across, across));
          dir = new double[3];
          for (int j = 0; j < 3; j++) {
            dir[j] = (k == 0 ? 1 : -1) * Math.cos(angle) * u[j] + Math.sin(angle) * across[j] / len;
          }
          nearAxial++;
        } else {
          final double[] g = { rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian() };
          final double len = Math.sqrt(dot(g, g));
          dir = new double[] { g[0] / len, g[1] / len, g[2] / len };
        }
        final float scale = rnd.nextBoolean() ? 1f : range(rnd, 0.01f, 100f); // directions need not be unit
        s.support(d.set((float) dir[0] * scale, (float) dir[1] * scale, (float) dir[2] * scale), p);
        final double[] pp = d3(p);
        worstOutside = Math.max(worstOutside, new RefCylinder(c, u, h, r).distance(pp));
        // the largest dot over the cylinder
        final double du = dot(dir, u);
        final double across = Math.sqrt(Math.max(0, 1 - du * du));
        final double best = dot(c, dir) + h * Math.abs(du) + r * across;
        worstDot = Math.max(worstDot, best - dot(pp, dir));
        checked++;
      }
    }
    assertTrue(checked >= 10_000 && nearAxial >= 10_000, checked + " directions, " + nearAxial + " near-axial");
    assertTrue(worstOutside <= 1e-4, "support point " + worstOutside + " m outside the cylinder");
    assertTrue(worstDot <= 1e-4, "support point " + worstDot + " m short of the farthest along d");
  }

  // ---- criterion 2: capsules and spheres against tilted cylinders --------------------------------------------

  @Test
  void capsuleAndSphereToTiltedCylinderDistancesMatchTheReference() {
    final var rnd = new Random(8801);
    final var e = new Entity("cylinder");
    final var cyl = new CylinderCollider(1f, 1f);
    e.add(cyl);
    final var seg = new ConvexTests.SegmentShape();
    final var n = new Vector3f();
    final var p = new Vector3f();
    final var check = new Check();
    for (int i = 0; i < 24_000; i++) {
      cyl.radius = range(rnd, 0.1f, 1.5f);
      cyl.halfHeight = range(rnd, 0.1f, 2f);
      cyl.axis = rnd.nextInt(3);
      final float[] q = randomRotation(rnd);
      final double[] u = pose(e, rnd, q)[cyl.axis];
      final var s = cyl.world();
      final boolean sphere = i % 3 == 0;
      randomSegment(rnd, seg, sphere);
      if (i % 4 == 1) {
        // over a cap, nearly along the axis: the directions GJK then uses are nearly axial
        final var c = e.transform().position();
        final float out = (float) (cyl.halfHeight + range(rnd, 0.001f, 1f)) * (rnd.nextBoolean() ? 1f : -1f);
        seg.a.set(c).add((float) u[0] * out, (float) u[1] * out, (float) u[2] * out)
            .add(range(rnd, -0.3f, 0.3f), range(rnd, -0.3f, 0.3f), range(rnd, -0.3f, 0.3f));
        final float more = out + Math.copySign(range(rnd, 0f, 1f), out);
        seg.b.set(c).add((float) u[0] * more, (float) u[1] * more, (float) u[2] * more);
        if (sphere) {
          seg.b.set(seg.a);
        }
        seg.r = range(rnd, 0.05f, 0.3f);
      }
      final float gap = ConvexTests.surfaceDistance(seg, s, n, p);
      // the shape is its core cylinder grown by its rounding
      final var core = new RefCylinder(d3(e.transform().position()), u, cyl.halfHeight - s.round,
          cyl.radius - s.round);
      final double coreGap = segment(d3(seg.a), d3(seg.b), core::distance, null);
      check.add(gap, coreGap - s.round - seg.r, coreGap, "pose " + i);
    }
    check.verify("capsule/sphere-cylinder", 8_000);
  }

  // ---- criterion 3: QA's capsule and rotated box -------------------------------------------------------------

  /**
   * QA's repro from #87 (within half a millimetre: the printed values, rounded, no longer fail): the capsule's
   * segment is 0.0248 m from the box. Master reported overlapping cores.
   */
  @Test
  void capsuleNextToARotatedBoxIsNotReportedOverlapping() {
    final var e = new Entity("box");
    e.transform().position().set(-0.9083655f, -0.75605863f, -0.79240143f);
    e.transform().rotation().set(0.4736032f, -0.14803556f, 0.58470947f, 0.6417946f);
    final var box = new BoxCollider(1.3983388f, 1.581179f, 0.1848105f);
    e.add(box);
    box.refresh();
    final var a = new Vector3f(-0.6003455f, -0.0041963905f, 0.39105085f);
    final var b = new Vector3f(-0.1202249f, 1.3878884f, 1.1583575f);

    final var q = e.transform().rotation();
    final var ref = new RefBox(d3(e.transform().position()), axes(q.x, q.y, q.z, q.w),
        new double[] { box.halfExtents.x, box.halfExtents.y, box.halfExtents.z });
    final double[] t = new double[1];
    final double core = segment(d3(a), d3(b), ref::distance, t);
    assertEquals(0.0248, core, MM);

    // the direction straight away from the box, at the closest point
    final double[] pa = lerp(d3(a), d3(b), t[0]);
    final double[] onBox = pa.clone();
    final double[] local = new double[3];
    for (int i = 0; i < 3; i++) {
      local[i] = Math.clamp((pa[0] - ref.c()[0]) * ref.axes()[i][0] + (pa[1] - ref.c()[1]) * ref.axes()[i][1]
          + (pa[2] - ref.c()[2]) * ref.axes()[i][2], -ref.half()[i], ref.half()[i]);
    }
    for (int j = 0; j < 3; j++) {
      onBox[j] = ref.c()[j] + local[0] * ref.axes()[0][j] + local[1] * ref.axes()[1][j] + local[2] * ref.axes()[2][j];
    }
    final var away = new Vector3f((float) (pa[0] - onBox[0]), (float) (pa[1] - onBox[1]), (float) (pa[2] - onBox[2]))
        .normalize();

    for (final float r : new float[] { 0f, 0.01f, 0.122f }) {
      final var seg = new ConvexTests.SegmentShape();
      seg.a.set(a);
      seg.b.set(b);
      seg.r = r;
      final float gap = ConvexTests.surfaceDistance(seg, ConvexTests.shapeOf(box, true), new Vector3f(),
          new Vector3f());
      assertEquals(0.0248 - r, gap, MM, "radius " + r);

      final var cast = new ShapeCast();
      cast.reset(a, b, r, 5f);
      cast.test(box, away);
      assertNull(cast.bestCollider, "radius " + r + ": hit at " + cast.best + " moving away from the box");
    }
  }

  // ---- criterion 4: capsules, boxes and hulls against arbitrarily rotated boxes ------------------------------

  @Test
  void capsuleBoxAndHullToRotatedBoxDistancesMatchTheReference() {
    final var rnd = new Random(8802);
    final var boxEntity = new Entity("box");
    final var box = new BoxCollider(1f, 1f, 1f);
    boxEntity.add(box);
    final var otherEntity = new Entity("other");
    final var other = new BoxCollider(1f, 1f, 1f);
    otherEntity.add(other);
    // box-shaped hulls (with points inside that are not vertices), re-posed for every probe
    final float[][] hullHalves = { { 0.5f, 0.5f, 0.5f }, { 1.2f, 0.3f, 0.7f }, { 0.05f, 1f, 1.4f },
        { 1.5f, 0.02f, 0.4f }, { 0.25f, 0.8f, 0.1f } };
    final var hulls = new Entity[hullHalves.length];
    for (int i = 0; i < hulls.length; i++) {
      hulls[i] = new Entity("hull");
      hulls[i].add(new ConvexHullCollider(boxPoints(hullHalves[i])));
    }
    final var seg = new ConvexTests.SegmentShape();
    final var n = new Vector3f();
    final var p = new Vector3f();
    final var capsules = new Check();
    final var boxes = new Check();
    final var hullChecks = new Check();
    for (int i = 0; i < 102_000; i++) {
      // thin boxes too: their faces make the flat tetrahedra
      box.halfExtents.set(range(rnd, 0.02f, 1.6f), range(rnd, 0.02f, 1.6f), range(rnd, 0.02f, 1.6f));
      final float[] q = randomRotation(rnd);
      final double[][] ax = pose(boxEntity, rnd, q);
      box.refresh();
      final var ref = new RefBox(d3(boxEntity.transform().position()), ax,
          new double[] { box.halfExtents.x, box.halfExtents.y, box.halfExtents.z });
      final var target = ConvexTests.shapeOf(box, true);
      switch (i % 3) {
        case 0 -> {
          randomSegment(rnd, seg, i % 9 == 0);
          final float gap = ConvexTests.surfaceDistance(seg, target, n, p);
          final double core = segment(d3(seg.a), d3(seg.b), ref::distance, null);
          capsules.add(gap, core - seg.r, core, "capsule pose " + i);
        }
        case 1 -> {
          other.halfExtents.set(range(rnd, 0.02f, 1.6f), range(rnd, 0.02f, 1.6f), range(rnd, 0.02f, 1.6f));
          final float[] q2 = randomRotation(rnd);
          final double[][] ax2 = pose(otherEntity, rnd, q2);
          other.refresh();
          final var ref2 = new RefBox(d3(otherEntity.transform().position()), ax2,
              new double[] { other.halfExtents.x, other.halfExtents.y, other.halfExtents.z });
          final float gap = ConvexTests.surfaceDistance(ConvexTests.shapeOf(other, false), target, n, p);
          final double d = boxBox(ref2, ref);
          boxes.add(gap, d, d, "box pose " + i);
        }
        default -> {
          final int k = rnd.nextInt(hulls.length);
          final var hull = hulls[k].get(ConvexHullCollider.class);
          final float[] q2 = randomRotation(rnd);
          final double[][] ax2 = pose(hulls[k], rnd, q2);
          hull.refresh();
          final var ref2 = new RefBox(d3(hulls[k].transform().position()), ax2,
              new double[] { hullHalves[k][0], hullHalves[k][1], hullHalves[k][2] });
          final float gap = ConvexTests.surfaceDistance(ConvexTests.shapeOf(hull, false), target, n, p);
          final double d = boxBox(ref2, ref);
          hullChecks.add(gap, d, d, "hull pose " + i);
        }
      }
    }
    assertTrue(capsules.pairs + boxes.pairs + hullChecks.pairs >= 100_000);
    capsules.verify("capsule-box", 10_000);
    boxes.verify("box-box", 10_000);
    hullChecks.verify("hull-box", 10_000);
  }

  /** The eight corners of a box with the given half sizes, plus points inside that must not become vertices. */
  private static float[] boxPoints(float[] h) {
    final float[] p = new float[(8 + 12) * 3];
    for (int i = 0; i < 8; i++) {
      p[i * 3] = (i & 1) == 0 ? -h[0] : h[0];
      p[i * 3 + 1] = (i & 2) == 0 ? -h[1] : h[1];
      p[i * 3 + 2] = (i & 4) == 0 ? -h[2] : h[2];
    }
    for (int i = 8; i < 20; i++) {
      p[i * 3] = h[0] * 0.9f * (float) Math.sin(i);
      p[i * 3 + 1] = h[1] * 0.9f * (float) Math.cos(i * 1.3);
      p[i * 3 + 2] = h[2] * 0.9f * (float) Math.sin(i * 0.7);
    }
    return p;
  }
}
