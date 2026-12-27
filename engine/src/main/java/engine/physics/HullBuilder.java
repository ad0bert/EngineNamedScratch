package engine.physics;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the convex hull of a point cloud the quickhull way: start from the largest tetrahedron of extreme points,
 * then keep adding the point farthest outside the hull (removing the faces it sees and closing the hole with faces
 * to it) until no point is more than a small tolerance outside. Stopping after {@code maxVertices} gives an inner
 * approximation made of the most significant points. Coplanar neighbouring triangles are merged into polygons
 * afterwards, so a box comes out with six quads. Runs once when a collider is made (it allocates; the physics step
 * does not use it).
 * <p>
 * Thin point sets are the hard case: there almost every point is nearly in the plane of almost every face. So which
 * faces a new point sees is decided with an exact orientation test and grown from the face it sees most, the hole is
 * always one disk, and merging only joins neighbours while the polygon stays a disk. The result is a closed surface
 * (every edge shared by exactly two faces, V - E + F = 2) around the points: each input point is inside it or at most
 * about {@code 2e-5} of the point set's size outside a face (the tolerance below which a point does not change the
 * hull, plus the flatness allowed in a merged face), unless {@code maxVertices} cut the hull short.
 */
final class HullBuilder {
  private HullBuilder() {
  }

  /**
   * The hull: {@code vertices} xyz, face f has the vertex indices {@code faceIndices[faceStart[f]..faceStart[f+1])}
   * counter-clockwise seen from outside, and the unit outward normal {@code normals[3f..3f+2]}. {@code triangles}
   * holds the corners (9 floats each, counter-clockwise from outside) of the exact triangulated hull before coplanar
   * triangles were merged into faces: a closed convex surface for the mass properties.
   */
  record Hull(float[] vertices, int[] faceStart, int[] faceIndices, float[] normals, float[] triangles) {
    int vertexCount() {
      return this.vertices.length / 3;
    }

    int faceCount() {
      return this.faceStart.length - 1;
    }
  }

  private static final class Face {
    final int a;
    final int b;
    final int c;
    final double nx;
    final double ny;
    final double nz;
    final double d;
    boolean alive = true;

    Face(double[] p, int a, int b, int c) {
      this.a = a;
      this.b = b;
      this.c = c;
      final double ux = p[b * 3] - p[a * 3];
      final double uy = p[b * 3 + 1] - p[a * 3 + 1];
      final double uz = p[b * 3 + 2] - p[a * 3 + 2];
      final double vx = p[c * 3] - p[a * 3];
      final double vy = p[c * 3 + 1] - p[a * 3 + 1];
      final double vz = p[c * 3 + 2] - p[a * 3 + 2];
      double nx = uy * vz - uz * vy;
      double ny = uz * vx - ux * vz;
      double nz = ux * vy - uy * vx;
      final double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
      if (len > 0) {
        nx /= len;
        ny /= len;
        nz /= len;
      }
      this.nx = nx;
      this.ny = ny;
      this.nz = nz;
      this.d = nx * p[a * 3] + ny * p[a * 3 + 1] + nz * p[a * 3 + 2];
    }

    double distance(double[] p, int i) {
      return this.nx * p[i * 3] + this.ny * p[i * 3 + 1] + this.nz * p[i * 3 + 2] - this.d;
    }

    /** Corner {@code k} (0 to 2, wrapping) in counter-clockwise order. */
    int vertex(int k) {
      final int m = k % 3;
      return m == 0 ? this.a : m == 1 ? this.b : this.c;
    }
  }

  static Hull build(float[] points, int maxVertices) {
    final int n = points.length / 3;
    if (n < 4) {
      throw new IllegalArgumentException("a convex hull needs at least 4 points");
    }
    if (maxVertices < 4) {
      throw new IllegalArgumentException("a convex hull needs at least 4 vertices");
    }
    final double[] p = new double[n * 3];
    for (int i = 0; i < p.length; i++) {
      p[i] = points[i];
    }
    // the extreme points along the axes; the farthest pair of them starts the hull
    final int[] extremes = new int[6];
    for (int i = 0; i < n; i++) {
      for (int k = 0; k < 3; k++) {
        if (p[i * 3 + k] < p[extremes[k * 2] * 3 + k]) {
          extremes[k * 2] = i;
        }
        if (p[i * 3 + k] > p[extremes[k * 2 + 1] * 3 + k]) {
          extremes[k * 2 + 1] = i;
        }
      }
    }
    int i0 = 0;
    int i1 = 0;
    double far = -1;
    for (int x = 0; x < 6; x++) {
      for (int y = x + 1; y < 6; y++) {
        final double dist = dist2(p, extremes[x], extremes[y]);
        if (dist > far) {
          far = dist;
          i0 = extremes[x];
          i1 = extremes[y];
        }
      }
    }
    final double size = Math.sqrt(far);
    final double eps = Math.max(1e-9, 1e-5 * size);
    if (size < 1e-9) {
      throw new IllegalArgumentException("the points of a convex hull are all in one place");
    }
    int i2 = -1;
    far = -1;
    for (int i = 0; i < n; i++) {
      final double dist = lineDistance2(p, i0, i1, i);
      if (dist > far) {
        far = dist;
        i2 = i;
      }
    }
    if (Math.sqrt(far) < eps) {
      throw new IllegalArgumentException("the points of a convex hull lie on a line");
    }
    final var base = new Face(p, i0, i1, i2);
    int i3 = -1;
    far = -1;
    for (int i = 0; i < n; i++) {
      final double dist = Math.abs(base.distance(p, i));
      if (dist > far) {
        far = dist;
        i3 = i;
      }
    }
    if (far < eps) {
      throw new IllegalArgumentException("the points of a convex hull are flat");
    }
    final List<Face> faces = new ArrayList<>();
    faces.add(oriented(p, i0, i1, i2, i3));
    faces.add(oriented(p, i0, i1, i3, i2));
    faces.add(oriented(p, i1, i2, i3, i0));
    faces.add(oriented(p, i2, i0, i3, i1));
    final boolean[] inHull = new boolean[n];
    inHull[i0] = inHull[i1] = inHull[i2] = inHull[i3] = true;
    int vertices = 4;
    int[] outside = new int[n];
    int outsideCount = 0;
    for (int i = 0; i < n; i++) {
      if (!inHull[i]) {
        outside[outsideCount++] = i;
      }
    }
    final Map<Long, Face> edges = new HashMap<>();
    for (final var f : faces) {
      link(edges, f);
    }
    final List<int[]> horizon = new ArrayList<>();
    final List<Face> visible = new ArrayList<>();
    while (vertices < maxVertices) {
      int best = -1;
      double bestDist = eps;
      for (int k = 0; k < outsideCount; k++) {
        final int i = outside[k];
        double dist = -Double.MAX_VALUE;
        for (final var f : faces) {
          dist = Math.max(dist, f.distance(p, i));
        }
        if (dist <= 0) { // inside for good: the hull only grows
          outside[k--] = outside[--outsideCount];
          continue;
        }
        if (dist > bestDist) {
          bestDist = dist;
          best = i;
        }
      }
      if (best < 0) {
        break;
      }
      // the faces the point sees go: only those connected to the face it sees most, so that the hole stays one
      // piece even when rounding makes a face elsewhere look visible
      Face first = null;
      double firstDist = eps;
      for (final var f : faces) {
        final double dist = f.distance(p, best);
        if (dist > firstDist) {
          firstDist = dist;
          first = f;
        }
      }
      visible.clear();
      visible.add(first);
      first.alive = false;
      for (int v = 0; v < visible.size(); v++) {
        final var f = visible.get(v);
        for (int e = 0; e < 3; e++) {
          final var g = edges.get(key(f.vertex(e + 1), f.vertex(e)));
          if (g != null && g.alive && side(p, g.a, g.b, g.c, best) > 0) {
            g.alive = false;
            visible.add(g);
          }
        }
      }
      // the edges between them and the rest are the horizon
      horizon.clear();
      for (final var f : faces) {
        if (!f.alive) {
          toggle(horizon, f.a, f.b);
          toggle(horizon, f.b, f.c);
          toggle(horizon, f.c, f.a);
        }
      }
      if (!simpleLoop(horizon)) { // never seen; skip the point rather than break the surface
        for (final var f : visible) {
          f.alive = true;
        }
        outside[indexOf(outside, outsideCount, best)] = outside[--outsideCount];
        continue;
      }
      for (final var f : visible) {
        unlink(edges, f);
      }
      for (final int[] e : horizon) {
        final var f = new Face(p, e[0], e[1], best);
        faces.add(f);
        link(edges, f);
      }
      faces.removeIf(f -> !f.alive);
      inHull[best] = true;
      outside[indexOf(outside, outsideCount, best)] = outside[--outsideCount];
      vertices++;
    }
    return merge(p, faces, eps);
  }

  /** Face abc turned so that {@code opposite} is behind it. */
  private static Face oriented(double[] p, int a, int b, int c, int opposite) {
    final var f = new Face(p, a, b, c);
    return side(p, a, b, c, opposite) > 0 ? new Face(p, a, c, b) : f;
  }

  /** 7 + 56 units of rounding of the determinant below (Shewchuk's bound for orient3d). */
  private static final double SIDE_ERROR = (7.0 + 56.0 * 0x1p-53) * 0x1p-53;

  /**
   * The exact sign of (b - a) x (c - a) . (q - a): positive if q lies in front of triangle abc (counter-clockwise),
   * negative behind it, zero in its plane. Decided in double when the result is clearly away from zero, else in exact
   * decimal arithmetic, so that the hull's decisions never contradict each other.
   */
  private static int side(double[] p, int a, int b, int c, int q) {
    final double ux = p[b * 3] - p[a * 3];
    final double uy = p[b * 3 + 1] - p[a * 3 + 1];
    final double uz = p[b * 3 + 2] - p[a * 3 + 2];
    final double vx = p[c * 3] - p[a * 3];
    final double vy = p[c * 3 + 1] - p[a * 3 + 1];
    final double vz = p[c * 3 + 2] - p[a * 3 + 2];
    final double wx = p[q * 3] - p[a * 3];
    final double wy = p[q * 3 + 1] - p[a * 3 + 1];
    final double wz = p[q * 3 + 2] - p[a * 3 + 2];
    final double uyvz = uy * vz;
    final double uzvy = uz * vy;
    final double uzvx = uz * vx;
    final double uxvz = ux * vz;
    final double uxvy = ux * vy;
    final double uyvx = uy * vx;
    final double det = wx * (uyvz - uzvy) + wy * (uzvx - uxvz) + wz * (uxvy - uyvx);
    final double permanent = Math.abs(wx) * (Math.abs(uyvz) + Math.abs(uzvy))
        + Math.abs(wy) * (Math.abs(uzvx) + Math.abs(uxvz)) + Math.abs(wz) * (Math.abs(uxvy) + Math.abs(uyvx));
    if (Math.abs(det) > SIDE_ERROR * permanent) {
      return det > 0 ? 1 : -1;
    }
    final var ax = new BigDecimal(p[a * 3]);
    final var ay = new BigDecimal(p[a * 3 + 1]);
    final var az = new BigDecimal(p[a * 3 + 2]);
    final var eux = new BigDecimal(p[b * 3]).subtract(ax);
    final var euy = new BigDecimal(p[b * 3 + 1]).subtract(ay);
    final var euz = new BigDecimal(p[b * 3 + 2]).subtract(az);
    final var evx = new BigDecimal(p[c * 3]).subtract(ax);
    final var evy = new BigDecimal(p[c * 3 + 1]).subtract(ay);
    final var evz = new BigDecimal(p[c * 3 + 2]).subtract(az);
    final var ewx = new BigDecimal(p[q * 3]).subtract(ax);
    final var ewy = new BigDecimal(p[q * 3 + 1]).subtract(ay);
    final var ewz = new BigDecimal(p[q * 3 + 2]).subtract(az);
    return ewx.multiply(euy.multiply(evz).subtract(euz.multiply(evy)))
        .add(ewy.multiply(euz.multiply(evx).subtract(eux.multiply(evz))))
        .add(ewz.multiply(eux.multiply(evy).subtract(euy.multiply(evx)))).signum();
  }

  /** The directed edge from {@code a} to {@code b}. */
  private static long key(int a, int b) {
    return (long) a << 32 | b & 0xffffffffL;
  }

  /** Registers the face as the owner of its three directed edges. */
  private static void link(Map<Long, Face> edges, Face f) {
    for (int e = 0; e < 3; e++) {
      edges.put(key(f.vertex(e), f.vertex(e + 1)), f);
    }
  }

  private static void unlink(Map<Long, Face> edges, Face f) {
    for (int e = 0; e < 3; e++) {
      edges.remove(key(f.vertex(e), f.vertex(e + 1)), f);
    }
  }

  /** Whether the edges form one closed loop that passes each vertex once (always, with exact side tests). */
  private static boolean simpleLoop(List<int[]> edges) {
    if (edges.size() < 3) {
      return false;
    }
    final Map<Integer, Integer> next = new HashMap<>();
    for (final int[] e : edges) {
      if (next.put(e[0], e[1]) != null) {
        return false;
      }
    }
    final int start = edges.get(0)[0];
    int v = start;
    for (int k = 0; k < edges.size(); k++) {
      final Integer w = next.get(v);
      if (w == null || w == start && k + 1 < edges.size()) {
        return false;
      }
      v = w;
    }
    return v == start;
  }

  private static int indexOf(int[] values, int count, int value) {
    for (int k = 0; k < count; k++) {
      if (values[k] == value) {
        return k;
      }
    }
    throw new IllegalStateException();
  }

  private static void toggle(List<int[]> edges, int a, int b) {
    for (int i = 0; i < edges.size(); i++) {
      final int[] e = edges.get(i);
      if (e[0] == b && e[1] == a) {
        edges.remove(i);
        return;
      }
    }
    edges.add(new int[] { a, b });
  }

  /**
   * Groups coplanar triangles into polygons and keeps only the vertices the faces use. A group grows from a triangle
   * across shared edges to neighbours whose corners lie within {@code eps} of the first triangle's plane, and only
   * while it stays one disk-shaped piece, so the polygons still close up edge to edge.
   */
  private static Hull merge(double[] p, List<Face> faces, double eps) {
    final int n = p.length / 3;
    final int count = faces.size();
    final Map<Long, Integer> owner = new HashMap<>();
    for (int f = 0; f < count; f++) {
      final var face = faces.get(f);
      for (int e = 0; e < 3; e++) {
        owner.put(key(face.vertex(e), face.vertex(e + 1)), f);
      }
    }
    final int[] group = new int[count];
    Arrays.fill(group, -1);
    final int[] remap = new int[n];
    Arrays.fill(remap, -1);
    final List<Integer> used = new ArrayList<>();
    final List<int[]> polygons = new ArrayList<>();
    final List<double[]> normals = new ArrayList<>();
    final List<Integer> members = new ArrayList<>();
    final Set<Integer> corners = new HashSet<>();
    for (int f = 0; f < count; f++) {
      if (group[f] >= 0) {
        continue;
      }
      final int id = polygons.size();
      final var face = faces.get(f);
      group[f] = id;
      members.clear();
      members.add(f);
      corners.clear();
      corners.add(face.a);
      corners.add(face.b);
      corners.add(face.c);
      for (int m = 0; m < members.size(); m++) {
        final var member = faces.get(members.get(m));
        for (int e = 0; e < 3; e++) {
          final int g = owner.get(key(member.vertex(e + 1), member.vertex(e)));
          if (group[g] < 0 && fits(p, faces.get(g), face, eps) && keepsDisk(faces.get(g), owner, group, id, corners)) {
            group[g] = id;
            members.add(g);
            final var other = faces.get(g);
            corners.add(other.a);
            corners.add(other.b);
            corners.add(other.c);
          }
        }
      }
      final int[] polygon = boundary(p, faces, members, owner, group, id, face);
      for (int k = 0; k < polygon.length; k++) {
        if (remap[polygon[k]] < 0) {
          remap[polygon[k]] = used.size();
          used.add(polygon[k]);
        }
        polygon[k] = remap[polygon[k]];
      }
      polygons.add(polygon);
      normals.add(new double[] { face.nx, face.ny, face.nz });
    }
    final float[] vertices = new float[used.size() * 3];
    for (int i = 0; i < used.size(); i++) {
      for (int k = 0; k < 3; k++) {
        vertices[i * 3 + k] = (float) p[used.get(i) * 3 + k];
      }
    }
    final int[] faceStart = new int[polygons.size() + 1];
    int total = 0;
    for (int f = 0; f < polygons.size(); f++) {
      faceStart[f] = total;
      total += polygons.get(f).length;
    }
    faceStart[polygons.size()] = total;
    final int[] faceIndices = new int[total];
    final float[] faceNormals = new float[polygons.size() * 3];
    for (int f = 0; f < polygons.size(); f++) {
      System.arraycopy(polygons.get(f), 0, faceIndices, faceStart[f], polygons.get(f).length);
      for (int k = 0; k < 3; k++) {
        faceNormals[f * 3 + k] = (float) normals.get(f)[k];
      }
    }
    final float[] triangles = new float[count * 9];
    for (int f = 0; f < count; f++) {
      final var face = faces.get(f);
      for (int e = 0; e < 3; e++) {
        for (int k = 0; k < 3; k++) {
          triangles[f * 9 + e * 3 + k] = (float) p[face.vertex(e) * 3 + k];
        }
      }
    }
    return new Hull(vertices, faceStart, faceIndices, faceNormals, triangles);
  }

  /** Whether the triangle's corners all lie within {@code eps} of the plane of {@code seed}, on its outer side. */
  private static boolean fits(double[] p, Face triangle, Face seed, double eps) {
    return triangle.nx * seed.nx + triangle.ny * seed.ny + triangle.nz * seed.nz > 0
        && Math.abs(seed.distance(p, triangle.a)) < eps && Math.abs(seed.distance(p, triangle.b)) < eps
        && Math.abs(seed.distance(p, triangle.c)) < eps;
  }

  /**
   * Whether adding the triangle keeps group {@code id} one disk: it shares one edge and brings a new corner, or it
   * shares two edges and fills a notch.
   */
  private static boolean keepsDisk(Face triangle, Map<Long, Integer> owner, int[] group, int id, Set<Integer> corners) {
    int shared = 0;
    int opposite = -1;
    for (int e = 0; e < 3; e++) {
      if (group[owner.get(key(triangle.vertex(e + 1), triangle.vertex(e)))] == id) {
        shared++;
        opposite = triangle.vertex(e + 2);
      }
    }
    return shared == 2 || shared == 1 && !corners.contains(opposite);
  }

  /**
   * The outline of a group of triangles, counter-clockwise about the seed's normal, starting at the corner that is
   * first in the plane's (u, v) order.
   */
  private static int[] boundary(double[] p, List<Face> faces, List<Integer> members, Map<Long, Integer> owner,
      int[] group, int id, Face seed) {
    final Map<Integer, Integer> next = new HashMap<>();
    for (final int m : members) {
      final var f = faces.get(m);
      for (int e = 0; e < 3; e++) {
        final int a = f.vertex(e);
        final int b = f.vertex(e + 1);
        if (group[owner.get(key(b, a))] != id) {
          next.put(a, b);
        }
      }
    }
    final double[] u = new double[3];
    final double[] v = new double[3];
    basis(seed, u, v);
    int start = -1;
    double startU = 0;
    double startV = 0;
    for (final int i : next.keySet()) {
      final double su = p[i * 3] * u[0] + p[i * 3 + 1] * u[1] + p[i * 3 + 2] * u[2];
      final double sv = p[i * 3] * v[0] + p[i * 3 + 1] * v[1] + p[i * 3 + 2] * v[2];
      if (start < 0 || su < startU || su == startU && sv < startV) {
        start = i;
        startU = su;
        startV = sv;
      }
    }
    final int[] polygon = new int[next.size()];
    int i = start;
    for (int k = 0; k < polygon.length; k++) {
      polygon[k] = i;
      i = next.get(i);
    }
    return polygon;
  }

  /** A basis of the face's plane with u x v = normal. */
  private static void basis(Face face, double[] u, double[] v) {
    double ux;
    double uy;
    double uz;
    if (Math.abs(face.nx) > 0.57735) {
      ux = face.ny;
      uy = -face.nx;
      uz = 0;
    } else {
      ux = 0;
      uy = face.nz;
      uz = -face.ny;
    }
    final double len = Math.sqrt(ux * ux + uy * uy + uz * uz);
    u[0] = ux / len;
    u[1] = uy / len;
    u[2] = uz / len;
    v[0] = face.ny * u[2] - face.nz * u[1];
    v[1] = face.nz * u[0] - face.nx * u[2];
    v[2] = face.nx * u[1] - face.ny * u[0];
  }

  private static double dist2(double[] p, int a, int b) {
    final double dx = p[a * 3] - p[b * 3];
    final double dy = p[a * 3 + 1] - p[b * 3 + 1];
    final double dz = p[a * 3 + 2] - p[b * 3 + 2];
    return dx * dx + dy * dy + dz * dz;
  }

  private static double lineDistance2(double[] p, int a, int b, int i) {
    final double dx = p[b * 3] - p[a * 3];
    final double dy = p[b * 3 + 1] - p[a * 3 + 1];
    final double dz = p[b * 3 + 2] - p[a * 3 + 2];
    final double px = p[i * 3] - p[a * 3];
    final double py = p[i * 3 + 1] - p[a * 3 + 1];
    final double pz = p[i * 3 + 2] - p[a * 3 + 2];
    final double cx = dy * pz - dz * py;
    final double cy = dz * px - dx * pz;
    final double cz = dx * py - dy * px;
    return (cx * cx + cy * cy + cz * cz) / (dx * dx + dy * dy + dz * dz);
  }
}
