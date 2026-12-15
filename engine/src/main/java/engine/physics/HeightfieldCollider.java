package engine.physics;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import engine.spatial.SpatialGrid;

/**
 * A terrain surface stored as a grid of heights: {@code columns} samples along local X and {@code rows} along local Z,
 * {@code spacing} metres apart, the first at the entity's origin, heights along local Y. It collides, and answers
 * raycasts, overlaps and sphere and capsule casts (which {@link CharacterController} uses), exactly like a
 * {@link MeshCollider} over the same triangles, but keeps only the heights: no vertex copy, no index list and no
 * bounding tree. Each cell is two triangles split from sample (c, r) to (c + 1, r + 1), counter-clockwise seen from
 * above, the same split as {@code engine.terrain.Heightfield.heightAt} and the chunk meshes of
 * {@code engine.terrain.Terrain}; the triangles a query touches are found from the grid itself.
 *
 * <p>
 * The surface is one-sided: it pushes things up out of its front (+Y in the entity's space) and ignores anything
 * entirely below it. Use it on a static entity (no {@link Rigidbody}). The entity may be moved, turned about any axis
 * and scaled (also non-uniformly): the triangles go through its world matrix like a mesh collider's, and queries are
 * answered in its local space. {@link Collider#offset} is ignored, as for a mesh. A heightfield never collides with a
 * mesh or another heightfield.
 *
 * <p>
 * A ray that lies in the surface (within about 1e-5 m of it, such as a line of sight along flat ground that is
 * tilted) may or may not hit, and may hit at a different distance than a mesh collider of the same triangles; a ray
 * that crosses the surface always hits. Queries keep their working values in the collider (per-instance scratch, as a
 * {@link MeshCollider} does), so one collider must not be queried from several threads at once.
 *
 * <p>
 * {@code engine.terrain.Heightfield.collider()} makes one from a heightfield, and {@code engine.terrain.Terrain.build}
 * gives every chunk one. From plain heights:
 *
 * <pre>{@code
 * float[] heights = new float[129 * 129]; // row by row, the row index along Z
 * // ... fill in the heights
 * ground.add(new HeightfieldCollider(129, 129, 1.5f, heights));
 * }</pre>
 */
public class HeightfieldCollider extends TriangleSurface {
  private final int columns;
  private final int rows;
  private final float spacing;
  private final float[] heights;
  private final float minHeight;
  private final float maxHeight;

  private final Matrix4f matrix = new Matrix4f();
  private final Matrix4f builtFor = new Matrix4f();
  private final Matrix4f inverse = new Matrix4f();
  private boolean built;
  private boolean invertible;
  /** Largest absolute row sum of the inverse's 3 x 3 part: how much a world error can grow in local space. */
  private float inverseNorm;
  /** Largest absolute world coordinate of the entity's origin. */
  private float originSize;
  private float best;
  private int bestTriangle;
  private final Vector3f center = new Vector3f();
  private float radius;
  private final Vector3f tmp = new Vector3f();
  private final Vector3f a = new Vector3f();
  private final Vector3f b = new Vector3f();
  private final Vector3f c = new Vector3f();
  private final Vector3f localOrigin = new Vector3f();
  private final Vector3f localDir = new Vector3f();
  private final SpatialGrid.IntList cells = new SpatialGrid.IntList();

  /**
   * @param columns samples along local X, at least 2
   * @param rows    samples along local Z, at least 2
   * @param spacing distance between neighbouring samples in metres, positive
   * @param heights {@code columns * rows} heights, row by row (row index along Z) as in
   *                {@code engine.terrain.Heightfield}; copied
   * @throws IllegalArgumentException if a count is below 2, the spacing is not positive, the array has the wrong
   *                                  length or a height is NaN or infinite
   */
  public HeightfieldCollider(int columns, int rows, float spacing, float[] heights) {
    if (columns < 2) {
      throw new IllegalArgumentException("a heightfield collider needs at least 2 columns, got " + columns);
    }
    if (rows < 2) {
      throw new IllegalArgumentException("a heightfield collider needs at least 2 rows, got " + rows);
    }
    if (!(spacing > 0f) || Float.isInfinite(spacing)) {
      throw new IllegalArgumentException("a heightfield collider needs a positive spacing, got " + spacing);
    }
    if (2L * (columns - 1) * (rows - 1) > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("a heightfield collider of " + columns + " x " + rows + " is too large");
    }
    final long expected = (long) columns * rows;
    if (heights == null || heights.length != expected) {
      throw new IllegalArgumentException("a heightfield collider of " + columns + " x " + rows + " needs " + expected
          + " heights, got " + (heights == null ? "null" : String.valueOf(heights.length)));
    }
    float lo = Float.MAX_VALUE;
    float hi = -Float.MAX_VALUE;
    for (int i = 0; i < heights.length; i++) {
      final float h = heights[i];
      if (!Float.isFinite(h)) {
        throw new IllegalArgumentException("height at column " + i % columns + ", row " + i / columns + " is "
            + (Float.isNaN(h) ? "NaN" : "infinite"));
      }
      lo = Math.min(lo, h);
      hi = Math.max(hi, h);
    }
    this.columns = columns;
    this.rows = rows;
    this.spacing = spacing;
    this.heights = heights.clone();
    this.minHeight = lo;
    this.maxHeight = hi;
  }

  /** Samples along local X. */
  public int columns() {
    return this.columns;
  }

  /** Samples along local Z. */
  public int rows() {
    return this.rows;
  }

  /** Distance between neighbouring samples in local metres. */
  public float spacing() {
    return this.spacing;
  }

  /** Extent along local X in metres: {@code (columns - 1) * spacing}. */
  public float width() {
    return (this.columns - 1) * this.spacing;
  }

  /** Extent along local Z in metres: {@code (rows - 1) * spacing}. */
  public float depth() {
    return (this.rows - 1) * this.spacing;
  }

  /**
   * The local height of sample (column, row).
   *
   * @throws IndexOutOfBoundsException outside the grid
   */
  public float height(int column, int row) {
    if (column < 0 || column >= this.columns || row < 0 || row >= this.rows) {
      throw new IndexOutOfBoundsException("sample (" + column + ", " + row + ") is outside the " + this.columns + " x "
          + this.rows + " grid");
    }
    return this.heights[row * this.columns + column];
  }

  /** Number of triangles of the surface: two per cell. */
  public int triangleCount() {
    return 2 * (this.columns - 1) * (this.rows - 1);
  }

  @Override
  void refresh() {
    final var m = entity().transform().worldMatrix(this.matrix);
    if (this.built && m.equals(this.builtFor)) {
      return;
    }
    this.builtFor.set(m);
    this.built = true;
    this.invertible = Math.abs(m.determinant3x3()) > 1e-20f;
    if (this.invertible) {
      m.invert(this.inverse);
      final var inv = this.inverse;
      this.inverseNorm = Math.max(Math.abs(inv.m00()) + Math.abs(inv.m10()) + Math.abs(inv.m20()),
          Math.max(Math.abs(inv.m01()) + Math.abs(inv.m11()) + Math.abs(inv.m21()),
              Math.abs(inv.m02()) + Math.abs(inv.m12()) + Math.abs(inv.m22())));
    }
    this.originSize = Math.max(Math.abs(m.m30()), Math.max(Math.abs(m.m31()), Math.abs(m.m32())));
    // world box of the local box (grid by height range)
    float minX = Float.MAX_VALUE;
    float minY = Float.MAX_VALUE;
    float minZ = Float.MAX_VALUE;
    float maxX = -Float.MAX_VALUE;
    float maxY = -Float.MAX_VALUE;
    float maxZ = -Float.MAX_VALUE;
    for (int k = 0; k < 8; k++) {
      m.transformPosition(this.tmp.set((k & 1) == 0 ? 0f : width(), (k & 2) == 0 ? this.minHeight : this.maxHeight,
          (k & 4) == 0 ? 0f : depth()));
      minX = Math.min(minX, this.tmp.x);
      minY = Math.min(minY, this.tmp.y);
      minZ = Math.min(minZ, this.tmp.z);
      maxX = Math.max(maxX, this.tmp.x);
      maxY = Math.max(maxY, this.tmp.y);
      maxZ = Math.max(maxZ, this.tmp.z);
    }
    this.center.set(minX + maxX, minY + maxY, minZ + maxZ).mul(0.5f);
    this.radius = 0.5f * (float) Math.sqrt((maxX - minX) * (maxX - minX) + (maxY - minY) * (maxY - minY)
        + (maxZ - minZ) * (maxZ - minZ));
  }

  @Override
  boolean isTwoSided() {
    return false;
  }

  /** Local position of sample (column, row) through the cached world matrix. */
  private void sample(int column, int row, Vector3f dest) {
    this.matrix.transformPosition(dest.set(column * this.spacing, this.heights[row * this.columns + column],
        row * this.spacing));
  }

  @Override
  void vertex(int triangle, int corner, Vector3f dest) {
    final int cell = triangle >> 1;
    final int col = cell % (this.columns - 1);
    final int row = cell / (this.columns - 1);
    // the corners in the order of Terrain.chunkMesh: (c, r), (c + 1, r + 1), (c + 1, r) and (c, r), (c, r + 1),
    // (c + 1, r + 1)
    if (corner == 0) {
      sample(col, row, dest);
    } else if ((triangle & 1) == 0) {
      if (corner == 1) {
        sample(col + 1, row + 1, dest);
      } else {
        sample(col + 1, row, dest);
      }
    } else if (corner == 1) {
      sample(col, row + 1, dest);
    } else {
      sample(col + 1, row + 1, dest);
    }
  }

  @Override
  void normal(int triangle, Vector3f dest) {
    vertex(triangle, 0, this.a);
    vertex(triangle, 1, this.b);
    vertex(triangle, 2, this.c);
    final float e1x = this.b.x - this.a.x;
    final float e1y = this.b.y - this.a.y;
    final float e1z = this.b.z - this.a.z;
    final float e2x = this.c.x - this.a.x;
    final float e2y = this.c.y - this.a.y;
    final float e2z = this.c.z - this.a.z;
    dest.set(e1y * e2z - e1z * e2y, e1z * e2x - e1x * e2z, e1x * e2y - e1y * e2x);
    if (dest.lengthSquared() > 0f) {
      dest.normalize();
    }
  }

  @Override
  void candidates(float minX, float minY, float minZ, float maxX, float maxY, float maxZ, SpatialGrid.IntList out) {
    if (!this.invertible) {
      return;
    }
    // the local box around the world box
    final var inv = this.inverse;
    final float cx = 0.5f * (minX + maxX);
    final float cy = 0.5f * (minY + maxY);
    final float cz = 0.5f * (minZ + maxZ);
    final float ex = 0.5f * (maxX - minX);
    final float ey = 0.5f * (maxY - minY);
    final float ez = 0.5f * (maxZ - minZ);
    inv.transformPosition(this.tmp.set(cx, cy, cz));
    final float lx = Math.abs(inv.m00()) * ex + Math.abs(inv.m10()) * ey + Math.abs(inv.m20()) * ez;
    final float ly = Math.abs(inv.m01()) * ex + Math.abs(inv.m11()) * ey + Math.abs(inv.m21()) * ez;
    final float lz = Math.abs(inv.m02()) * ex + Math.abs(inv.m12()) * ey + Math.abs(inv.m22()) * ez;
    localCandidates(this.tmp.x - lx, this.tmp.y - ly, this.tmp.z - lz, this.tmp.x + lx, this.tmp.y + ly,
        this.tmp.z + lz, out);
  }

  /** Triangles whose local boxes overlap the given local box (touching counts). */
  private void localCandidates(float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
      SpatialGrid.IntList out) {
    if (maxX < 0f || maxZ < 0f || minX > width() || minZ > depth() || minY > this.maxHeight
        || maxY < this.minHeight) {
      return;
    }
    // a little slack, so that a box touching a cell's edge also gets the cell (as the mesh's closed boxes do)
    final int c0 = cellIndex(minX / this.spacing - 1e-4f, this.columns);
    final int c1 = cellIndex(maxX / this.spacing + 1e-4f, this.columns);
    final int r0 = cellIndex(minZ / this.spacing - 1e-4f, this.rows);
    final int r1 = cellIndex(maxZ / this.spacing + 1e-4f, this.rows);
    final int cellsPerRow = this.columns - 1;
    for (int r = r0; r <= r1; r++) {
      for (int col = c0; col <= c1; col++) {
        final int i = r * this.columns + col;
        final float h00 = this.heights[i];
        final float h10 = this.heights[i + 1];
        final float h01 = this.heights[i + this.columns];
        final float h11 = this.heights[i + this.columns + 1];
        final int t = 2 * (r * cellsPerRow + col);
        // triangle 0: (c, r), (c + 1, r + 1), (c + 1, r); triangle 1: (c, r), (c, r + 1), (c + 1, r + 1)
        final float lo0 = Math.min(h00, Math.min(h11, h10));
        final float hi0 = Math.max(h00, Math.max(h11, h10));
        if (lo0 <= maxY && hi0 >= minY) {
          out.add(t);
        }
        final float lo1 = Math.min(h00, Math.min(h01, h11));
        final float hi1 = Math.max(h00, Math.max(h01, h11));
        if (lo1 <= maxY && hi1 >= minY) {
          out.add(t + 1);
        }
      }
    }
  }

  /** The cell containing grid coordinate {@code g} along an axis of {@code samples} samples, clamped to the grid. */
  private static int cellIndex(float g, int samples) {
    return Math.max(0, Math.min(samples - 2, (int) Math.floor(g)));
  }

  @Override
  float[] ray(Vector3f o, Vector3f d, float maxDistance) {
    if (!this.invertible) {
      return null;
    }
    // the ray in local space: same parameter, the local direction is not unit length
    final var lo = this.inverse.transformPosition(this.localOrigin.set(o));
    final var ld = this.inverse.transformDirection(this.localDir.set(d));
    // How far the local ray may be off: rounding in the world coordinates (which grow with the distance from the
    // world origin) magnified by the inverse transform, plus rounding in the local coordinates. A ray closer than
    // this to a cell's side also tests the cell on the other side, so a ray along an edge tests both of its triangles
    // like the mesh's tree does.
    final float worldSize = Math.max(this.originSize, Math.max(Math.abs(o.x), Math.max(Math.abs(o.y), Math.abs(o.z))));
    final float localSize = Math.max(Math.max(width(), depth()), Math.max(Math.max(Math.abs(this.minHeight),
        Math.abs(this.maxHeight)), Math.max(Math.abs(lo.x), Math.max(Math.abs(lo.y), Math.abs(lo.z)))));
    final float slack = 1e-4f * Math.max(1f, this.spacing)
        + 16f * (Math.ulp(worldSize) * this.inverseNorm + Math.ulp(localSize));
    float t0 = 0f;
    float t1 = maxDistance;
    for (int axis = 0; axis < 3; axis++) {
      final float p = lo.get(axis);
      final float v = ld.get(axis);
      final float min = (axis == 0 ? 0f : axis == 1 ? this.minHeight : 0f) - slack;
      final float max = (axis == 0 ? width() : axis == 1 ? this.maxHeight : depth()) + slack;
      if (v == 0f) {
        if (p < min || p > max) {
          return null;
        }
        continue;
      }
      final float ta = (min - p) / v;
      final float tb = (max - p) / v;
      t0 = Math.max(t0, Math.min(ta, tb));
      t1 = Math.min(t1, Math.max(ta, tb));
    }
    if (!(t0 <= t1)) {
      return null;
    }
    this.best = maxDistance;
    this.bestTriangle = -1;
    final float horizontal = Math.abs(ld.x) + Math.abs(ld.z);
    if (horizontal <= 1e-6f * ld.length()) {
      // straight down (or up) in the grid: the cells around the point, so that an edge between cells is not missed
      final float px = lo.x + ld.x * t0;
      final float pz = lo.z + ld.z * t0;
      this.cells.clear();
      localCandidates(px - slack, this.minHeight, pz - slack, px + slack, this.maxHeight, pz + slack, this.cells);
      for (int k = 0; k < this.cells.size(); k++) {
        testTriangle(this.cells.get(k), o, d);
      }
      return this.bestTriangle < 0 ? null : new float[] { this.best, this.bestTriangle };
    }
    // walk the cells the ray crosses (Amanatides and Woo), nearest first; the walk may step one cell outside the grid
    // while the ray runs along the grid's border
    final float sp = this.spacing;
    int col = cellIndex((lo.x + ld.x * t0) / sp, this.columns);
    int row = cellIndex((lo.z + ld.z * t0) / sp, this.rows);
    final int stepX = ld.x > 0f ? 1 : ld.x < 0f ? -1 : 0;
    final int stepZ = ld.z > 0f ? 1 : ld.z < 0f ? -1 : 0;
    float nextX = stepX == 0 ? Float.POSITIVE_INFINITY : ((stepX > 0 ? col + 1 : col) * sp - lo.x) / ld.x;
    float nextZ = stepZ == 0 ? Float.POSITIVE_INFINITY : ((stepZ > 0 ? row + 1 : row) * sp - lo.z) / ld.z;
    final float deltaX = stepX == 0 ? Float.POSITIVE_INFINITY : sp / Math.abs(ld.x);
    final float deltaZ = stepZ == 0 ? Float.POSITIVE_INFINITY : sp / Math.abs(ld.z);
    float enter = t0;
    final float ySlack = slack + 1e-5f * Math.abs(ld.y) * t1; // for rounding in the cell's entry and exit
    final boolean rising = ld.y > 0f;
    // how long the ray stays within the slack of a side it crosses, clamped so that it stays finite
    final float span = t1 - t0 + 1f;
    final float nearX = stepX == 0 ? 0f : Math.min(span, slack / Math.abs(ld.x));
    final float nearZ = stepZ == 0 ? 0f : Math.min(span, slack / Math.abs(ld.z));
    final float pullX = 2f * slack * stepX;
    final float pullZ = 2f * slack * stepZ;
    // what the side the ray came in through adds: nothing for the first cell
    float early = 0f;
    float enterPullX = 0f;
    float enterPullZ = 0f;
    for (int guard = this.columns + this.rows + 4; guard >= 0; guard--) {
      final float exit = Math.min(nextX, nextZ);
      final boolean last = exit >= t1;
      final boolean leavesX = nextX < nextZ;
      final float leave = last ? t1 : exit;
      final float late = last ? 0f : leavesX ? nearX : nearZ;
      final float exitPullX = !last && leavesX ? pullX : 0f;
      final float exitPullZ = !last && !leavesX ? pullZ : 0f;
      // The cell's heights are tested against the ray from a little before it enters to a little after it leaves:
      // while the ray is within the slack of the side it crosses, it may still be in the cell on the other side.
      final float y0 = lo.y + ld.y * (enter - early);
      final float y1 = lo.y + ld.y * (leave + late);
      final float yLo = (rising ? y0 : y1) - ySlack; // the ray's heights are monotonic along it
      final float yHi = (rising ? y1 : y0) + ySlack;
      // This cell, and the cells across the sides it does not cross that the ray passes within the slack of. The
      // cells across the sides it does cross are the previous and the next cell of the walk, which test themselves,
      // so the ends of the ray on those sides are pulled into the cell.
      final float xa = lo.x + ld.x * enter + enterPullX;
      final float xb = lo.x + ld.x * leave - exitPullX;
      final float za = lo.z + ld.z * enter + enterPullZ;
      final float zb = lo.z + ld.z * leave - exitPullZ;
      final float west = col * sp + slack;
      final float east = west + sp - 2f * slack;
      final float south = row * sp + slack;
      final float north = south + sp - 2f * slack;
      final boolean nearWest = xa < west | xb < west;
      final boolean nearEast = xa > east | xb > east;
      final boolean nearSouth = za < south | zb < south;
      final boolean nearNorth = za > north | zb > north;
      if (!(nearWest | nearEast | nearSouth | nearNorth)) {
        if (col >= 0 && row >= 0 && col < this.columns - 1 && row < this.rows - 1) {
          testCell(col, row, yLo, yHi, o, d);
        }
      } else {
        testCells(nearWest ? col - 1 : col, nearEast ? col + 1 : col, nearSouth ? row - 1 : row,
            nearNorth ? row + 1 : row, yLo, yHi, o, d);
      }
      if (last || this.bestTriangle >= 0 && this.best <= exit - late) {
        break;
      }
      enter = exit;
      early = late;
      enterPullX = exitPullX;
      enterPullZ = exitPullZ;
      if (leavesX) {
        col += stepX;
        nextX += deltaX;
        if (col < -1 || col > this.columns - 1) {
          break;
        }
      } else {
        row += stepZ;
        nextZ += deltaZ;
        if (row < -1 || row > this.rows - 1) {
          break;
        }
      }
    }
    return this.bestTriangle < 0 ? null : new float[] { this.best, this.bestTriangle };
  }

  /** {@link #testCell} on the cells from column c0 to c1 and row r0 to r1 that are in the grid. */
  private void testCells(int c0, int c1, int r0, int r1, float yLo, float yHi, Vector3f o, Vector3f d) {
    for (int r = Math.max(r0, 0), rEnd = Math.min(r1, this.rows - 2); r <= rEnd; r++) {
      for (int cc = Math.max(c0, 0), cEnd = Math.min(c1, this.columns - 2); cc <= cEnd; cc++) {
        testCell(cc, r, yLo, yHi, o, d);
      }
    }
  }

  /** Tests both triangles of a cell, unless the ray's local heights there lie entirely above or below the cell. */
  private void testCell(int col, int row, float yLo, float yHi, Vector3f o, Vector3f d) {
    final int i = row * this.columns + col;
    final float h00 = this.heights[i];
    final float h10 = this.heights[i + 1];
    final float h01 = this.heights[i + this.columns];
    final float h11 = this.heights[i + this.columns + 1];
    if (yLo <= Math.max(Math.max(h00, h10), Math.max(h01, h11))
        && yHi >= Math.min(Math.min(h00, h10), Math.min(h01, h11))) {
      final int t = 2 * (row * (this.columns - 1) + col);
      testTriangle(t, o, d);
      testTriangle(t + 1, o, d);
    }
  }

  private void testTriangle(int t, Vector3f o, Vector3f d) {
    final float dist = ShapeTests.rayTriangle(this, t, o, d, this.best);
    if (dist >= 0f && dist <= this.best) {
      this.best = dist;
      this.bestTriangle = t;
    }
  }

  @Override
  public Vector3f worldCenter(Vector3f dest) {
    refresh();
    return dest.set(this.center);
  }

  @Override
  public float boundingRadius() {
    refresh();
    return this.radius;
  }

  @Override
  void cachedCenter(Vector3f dest) {
    dest.set(this.center);
  }

  @Override
  float cachedRadius() {
    return this.radius;
  }

  @Override
  Matrix4f cachedMatrix() {
    return this.matrix;
  }
}
