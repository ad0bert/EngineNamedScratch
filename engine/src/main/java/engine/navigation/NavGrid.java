package engine.navigation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import org.joml.Vector3f;

import engine.ecs.Scene;
import engine.physics.CharacterController;
import engine.physics.Collider;
import engine.physics.HeightfieldCollider;
import engine.physics.MeshCollider;
import engine.physics.PhysicsSystem;
import engine.physics.Rigidbody;

/**
 * Where an agent can walk, as a grid of cells over the XZ plane, each holding up to {@link #MAX_FLOORS} walkable
 * heights (a floor under a bridge and the bridge itself, the storeys of a building). Baked from the colliders: rays
 * go down every column and stop at each surface; a surface is walkable if it is flat enough and an upright capsule of
 * the agent's size fits on it. A floor is linked to every floor of the cells next to it (diagonals too) that is at
 * most the step height higher or lower; a diagonal link also needs, in each of the two cells it passes by, a floor
 * within a step of either end (no cutting corners). Links work both ways: an agent that can step from one floor to
 * another can step back. {@link #findPath} runs A* over these links and straightens the result.
 *
 * <p>
 * Walkable floors that are connected this way form regions, labelled in one pass over the grid when first needed after
 * a change ({@link #rebake}, {@link #setBlocked}). A goal in another region than the start is known to be unreachable
 * at once: {@link #findPath} returns empty without searching, and {@link #isReachable} answers without A*.
 *
 * <p>
 * Only static colliders count by default (no rigidbody, or a kinematic one, and no character), so crates and the
 * agents themselves do not punch holes into the grid. Regions can be baked again when the level changes
 * ({@link #rebake}), and cells blocked or freed by game code ({@link #setBlocked}), for doors and the like.
 */
public class NavGrid {
  /** Walkable floors kept per cell; lower ones beyond this are dropped. */
  public static final int MAX_FLOORS = 4;

  /** How an agent's walkable space is measured when baking. */
  public static final class Settings {
    public float cellSize = 0.5f;
    public float agentRadius = 0.3f;
    public float agentHeight = 1.8f;
    public float stepHeight = 0.35f;
    public float maxSlopeDegrees = 50f;
    /** Layers that are ground or obstacles ({@link Collider#layer}). */
    public int layerMask = ~0;
    /**
     * Which colliders shape the grid; by default the static ones (no rigidbody, or a kinematic one) that are not
     * characters.
     */
    public Predicate<Collider> include = c -> {
      final var body = c.entity().findOrNull(Rigidbody.class);
      return (body == null || body.kinematic) && !c.entity().has(CharacterController.class);
    };
  }

  private final Settings settings;
  private final float minX;
  private final float minY;
  private final float minZ;
  private final float maxY;
  private final int width;
  private final int depth;
  /** Floor height per (cell, floor), NaN where there is none; floors of a cell are sorted from the top down. */
  private final float[] heights;
  private final boolean[] blocked;

  // A* state, reused between searches
  private float[] g;
  private int[] parent;
  private int[] visited;
  private int search;
  private final NodeHeap open = new NodeHeap();
  /** Nodes A* closed in the last search (0 if the last {@link #findPath} did not search); for tests. */
  int lastExpanded;

  // connected regions: a label per node (-1 where not walkable), worked out again when dirty
  private int[] region;
  private boolean regionsDirty = true;
  /** How often the regions were labelled; for tests. */
  int relabelCount;
  /** The agents walking on this grid, for {@link NavAgent#avoidOthers}. */
  final AgentIndex agents = new AgentIndex();

  /**
   * An empty grid over the box from ({@code minX}, {@code minY}, {@code minZ}) to ({@code maxX}, {@code maxY},
   * {@code maxZ}); call {@link #bake} to fill it.
   */
  public NavGrid(Settings settings, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
    if (settings.cellSize <= 0f || maxX <= minX || maxZ <= minZ || maxY <= minY) {
      throw new IllegalArgumentException("empty navigation grid");
    }
    this.settings = settings;
    this.minX = minX;
    this.minY = minY;
    this.minZ = minZ;
    this.maxY = maxY;
    this.width = Math.max(1, (int) Math.ceil((maxX - minX) / settings.cellSize));
    this.depth = Math.max(1, (int) Math.ceil((maxZ - minZ) / settings.cellSize));
    final int nodes = this.width * this.depth * MAX_FLOORS;
    this.heights = new float[nodes];
    Arrays.fill(this.heights, Float.NaN);
    this.blocked = new boolean[nodes];
  }

  /** Bakes a grid over the box (see the constructor) from the scene's colliders. */
  public static NavGrid bake(PhysicsSystem physics, Scene scene, Settings settings, float minX, float minY,
      float minZ, float maxX, float maxY, float maxZ) {
    final var grid = new NavGrid(settings, minX, minY, minZ, maxX, maxY, maxZ);
    grid.rebake(physics, scene, minX, minZ, maxX, maxZ);
    return grid;
  }

  public Settings settings() {
    return this.settings;
  }

  public int width() {
    return this.width;
  }

  public int depth() {
    return this.depth;
  }

  /** Number of walkable floors over all cells. */
  public int walkableCount() {
    int n = 0;
    for (int i = 0; i < this.heights.length; i++) {
      if (walkable(i)) {
        n++;
      }
    }
    return n;
  }

  /**
   * Measures the cells whose centres lie in the XZ rectangle again (after the level changed there). Blocked marks of
   * those cells are cleared.
   */
  public void rebake(PhysicsSystem physics, Scene scene, float x0, float z0, float x1, float z1) {
    physics.syncQueries(scene);
    this.regionsDirty = true;
    final var s = this.settings;
    final float cos = (float) Math.cos(Math.toRadians(s.maxSlopeDegrees)) - 1e-4f;
    final Predicate<Collider> solid = c -> !c.trigger && (s.layerMask & c.layerBit()) != 0 && s.include.test(c);
    final List<Collider> passed = new ArrayList<>();
    final Predicate<Collider> ray = c -> solid.test(c) && !passed.contains(c);
    final var origin = new Vector3f();
    final var down = new Vector3f(0f, -1f, 0f);
    final var a = new Vector3f();
    final var b = new Vector3f();
    final float r = s.agentRadius;
    final float bottom = Math.max(s.stepHeight, 0.05f) + r; // capsule ends above the bumps it may step over
    final float top = Math.max(bottom, s.agentHeight - r);
    final int cx0 = Math.max(0, (int) Math.ceil((x0 - this.minX) / s.cellSize - 0.5f));
    final int cz0 = Math.max(0, (int) Math.ceil((z0 - this.minZ) / s.cellSize - 0.5f));
    final int cx1 = Math.min(this.width - 1, (int) Math.floor((x1 - this.minX) / s.cellSize - 0.5f));
    final int cz1 = Math.min(this.depth - 1, (int) Math.floor((z1 - this.minZ) / s.cellSize - 0.5f));
    for (int cz = cz0; cz <= cz1; cz++) {
      for (int cx = cx0; cx <= cx1; cx++) {
        final int base = (cz * this.width + cx) * MAX_FLOORS;
        Arrays.fill(this.heights, base, base + MAX_FLOORS, Float.NaN);
        Arrays.fill(this.blocked, base, base + MAX_FLOORS, false);
        final float x = this.minX + (cx + 0.5f) * s.cellSize;
        final float z = this.minZ + (cz + 0.5f) * s.cellSize;
        passed.clear();
        float y = this.maxY;
        int floors = 0;
        while (floors < MAX_FLOORS && y > this.minY) {
          final var hit = physics.raycast(scene, origin.set(x, y, z), down, y - this.minY, ray);
          if (hit.isEmpty()) {
            break;
          }
          final var h = hit.get();
          final float surface = h.point().y;
          // a convex solid has one top along a vertical line: look below it next; a triangle surface (a mesh, a
          // heightfield such as a terrain chunk) may have more of itself below
          if (!(h.collider() instanceof MeshCollider || h.collider() instanceof HeightfieldCollider)) {
            passed.add(h.collider());
          }
          y = surface - 1e-3f;
          if (h.distance() <= 0f || h.normal().y < cos) {
            continue; // started inside something, or too steep
          }
          a.set(x, surface + bottom, z);
          b.set(x, surface + top, z);
          // the surface must be open above (not the floor inside a box seen through its top) and the agent fit
          if (physics.overlapSphere(scene, origin.set(x, surface + 0.03f, z), 0.01f, solid).isEmpty()
              && physics.overlapCapsule(scene, a, b, r, solid).isEmpty()) {
            this.heights[base + floors++] = surface;
          }
        }
      }
    }
  }

  /**
   * Blocks or frees the floor nearest to {@code position} in its cell (a door, a fire). The nearest floor is picked
   * whether it is blocked or not, so the call is idempotent: blocking (or freeing) the same position twice changes the
   * same floor once and never reaches another floor of the cell, such as the storey above. Returns true if the cell
   * of the position has a floor (also when it already had {@code value}), false only when there is no floor in the
   * cell of the position; a position with an infinite or NaN coordinate, or outside the grid, has none: false, nothing
   * changes.
   *
   * @throws NullPointerException if {@code position} is null
   */
  public boolean setBlocked(Vector3f position, boolean value) {
    // blocked floors count too: else a repeated block skips the blocked floor and blocks the next one of the cell
    final int node = nearestNode(position, 0, true);
    if (node < 0) {
      return false;
    }
    if (this.blocked[node] != value) {
      this.blocked[node] = value;
      this.regionsDirty = true;
    }
    return true;
  }

  /**
   * Blocks or frees every floor in the XZ rectangle. An infinite bound reaches the edge of the grid on its side; a NaN
   * bound changes nothing. The bounds are plain numbers, so there is no null case here; a null position given to
   * {@link #setBlocked(Vector3f, boolean)} throws {@code NullPointerException}.
   */
  public void setBlocked(float x0, float z0, float x1, float z1, boolean value) {
    if (Float.isNaN(x0) || Float.isNaN(z0) || Float.isNaN(x1) || Float.isNaN(z1)) {
      return;
    }
    for (int cz = Math.max(0, cellZ(z0)); cz <= Math.min(this.depth - 1, cellZ(z1)); cz++) {
      for (int cx = Math.max(0, cellX(x0)); cx <= Math.min(this.width - 1, cellX(x1)); cx++) {
        final int base = (cz * this.width + cx) * MAX_FLOORS;
        for (int f = 0; f < MAX_FLOORS; f++) {
          final boolean b = value && !Float.isNaN(this.heights[base + f]);
          if (this.blocked[base + f] != b) {
            this.blocked[base + f] = b;
            this.regionsDirty = true;
          }
        }
      }
    }
  }

  /**
   * True if an agent can stand at {@code position} (on a floor of its cell within the step height below or above);
   * false for a position with an infinite or NaN coordinate.
   */
  public boolean isWalkable(Vector3f position) {
    return nodeAt(position, this.settings.stepHeight) >= 0;
  }

  /**
   * Height of the floor under {@code position} within a step of its height, or NaN if there is none (also for a
   * position with an infinite or NaN coordinate).
   */
  public float floorHeight(Vector3f position) {
    final int node = nodeAt(position, this.settings.stepHeight);
    return node < 0 ? Float.NaN : this.heights[node];
  }

  /**
   * The walkable point nearest to {@code position} within {@code searchRadius} metres (on the XZ plane), or null.
   * A radius larger than the grid searches the whole grid (an infinite one too); a NaN radius only looks at
   * {@code position}'s own cell. Null for a position with an infinite or NaN coordinate.
   */
  public Vector3f nearestWalkable(Vector3f position, float searchRadius) {
    final float rings = (float) Math.ceil(searchRadius / this.settings.cellSize); // NaN casts to 0: the own cell
    final int node = nearestNode(position, (int) Math.min(rings, Math.max(this.width, this.depth)));
    return node < 0 ? null : point(node, new Vector3f());
  }

  /**
   * True if an agent could walk from {@code from} to {@code to}: both are moved to the nearest walkable cell within two
   * cells (as in {@link #findPath}) and lie in the same connected region of walkable floors. It is true exactly when
   * {@code findPath(from, to)} returns a path. The links between floors work both ways, so the answer is the same for
   * both directions: {@code isReachable(from, to) == isReachable(to, from)}. Cheap: it never runs A*;
   * after {@link #rebake} or {@link #setBlocked} the regions are labelled again once (linear in the grid size), on the
   * first query that needs them. Use it to skip goals that cannot be reached, such as a target on a roof without
   * stairs, before handing them to a {@link NavAgent}. False if either point has no walkable floor near it, which
   * includes a point with an infinite or NaN coordinate and one far outside the grid.
   */
  public boolean isReachable(Vector3f from, Vector3f to) {
    final int start = nearestNode(from, 2);
    final int goal = nearestNode(to, 2);
    return start >= 0 && goal >= 0 && sameRegion(start, goal);
  }

  /**
   * A path from {@code from} to {@code to} as points on the floors (the first is where {@code from} stands, the last
   * where {@code to} does), straightened so it turns only where it must; empty if there is none. Both ends are moved
   * to the nearest walkable cell within two cells. If they are in different regions (see {@link #isReachable}), it
   * returns empty at once, without a search. Also empty at once if either point has an infinite or NaN coordinate
   * or lies far outside the grid.
   */
  public List<Vector3f> findPath(Vector3f from, Vector3f to) {
    final List<Vector3f> out = new ArrayList<>();
    this.lastExpanded = 0;
    final int start = nearestNode(from, 2);
    final int goal = nearestNode(to, 2);
    if (start < 0 || goal < 0 || !sameRegion(start, goal)) {
      return out; // no floor there, or no way between them: known without searching
    }
    final int[] nodes = search(start, goal);
    if (nodes == null) {
      return out;
    }
    // straighten: from each kept point, skip ahead as far as a straight walk reaches
    int i = 0;
    out.add(point(nodes[0], new Vector3f()));
    while (i < nodes.length - 1) {
      int j = nodes.length - 1;
      while (j > i + 1 && !straight(nodes[i], nodes[j])) {
        j--;
      }
      out.add(point(nodes[j], new Vector3f()));
      i = j;
    }
    if (out.size() == 1) {
      out.add(point(goal, new Vector3f())); // start and goal in the same cell
    }
    return out;
  }

  /**
   * True if walking straight from {@code a} to {@code b} on the XZ plane stays on walkable cells: {@code a} stands on
   * a floor (within a step of its height) and every cell the segment passes over, in order, has a floor within a step
   * of the last one. Exact, not sampled: a segment that cuts the corner of a cell by a hair passes over it, and one
   * that goes through a cell corner needs the two cells beside the corner too. An end exactly on a cell corner or
   * edge counts as a point of the cell it lies in, like any other point (the cell above it in x and z), and an end
   * exactly on the grid's far edge (x or z = the minimum + cells * cell size) as a point of the last cell. False if
   * either point is not finite.
   */
  boolean walkableLine(Vector3f a, Vector3f b) {
    if (!finite(a) || !finite(b)) {
      return false;
    }
    final float step = this.settings.stepHeight;
    final float cs = this.settings.cellSize;
    int cx = endCellX(a.x);
    int cz = endCellZ(a.z);
    int node = nodeAt(cx, cz, a.y, step);
    if (node < 0) {
      return false;
    }
    final int ex = endCellX(b.x);
    final int ez = endCellZ(b.z);
    final float dx = b.x - a.x;
    final float dz = b.z - a.z;
    final int sx = dx > 0f ? 1 : -1;
    final int sz = dz > 0f ? 1 : -1;
    final float inf = Float.POSITIVE_INFINITY;
    final float deltaX = dx != 0f ? cs / Math.abs(dx) : inf;
    final float deltaZ = dz != 0f ? cs / Math.abs(dz) : inf;
    float maxX = dx != 0f ? (this.minX + (cx + (dx > 0f ? 1 : 0)) * cs - a.x) / dx : inf;
    float maxZ = dz != 0f ? (this.minZ + (cz + (dz > 0f ? 1 : 0)) * cs - a.z) / dz : inf;
    // one cell per crossing, and the segment ends in b's cell: more crossings mean rounding went astray
    for (int left = Math.abs(ex - cx) + Math.abs(ez - cz); cx != ex || cz != ez; left--) {
      if (left <= 0 || Math.min(maxX, maxZ) > 1f + 1e-4f) {
        return false;
      }
      final float y = this.heights[node];
      if (cx == ex || cz == ez) {
        // in b's column or row already: b lies on (or a hair from) the cell edge the segment reaches last, so the
        // only crossing left is the other one, even where both fall on b's cell corner
        if (cx == ex) {
          cz += sz;
          maxZ += deltaZ;
        } else {
          cx += sx;
          maxX += deltaX;
        }
      } else if (Math.abs(maxX - maxZ) <= 1e-6f) {
        // through a cell corner: the cells on both sides of it count too
        if (nodeAt(cx + sx, cz, y, step) < 0 || nodeAt(cx, cz + sz, y, step) < 0) {
          return false;
        }
        cx += sx;
        cz += sz;
        maxX += deltaX;
        maxZ += deltaZ;
        left--;
      } else if (maxX < maxZ) {
        cx += sx;
        maxX += deltaX;
      } else {
        cz += sz;
        maxZ += deltaZ;
      }
      node = nodeAt(cx, cz, y, step);
      if (node < 0) {
        return false;
      }
    }
    return true;
  }

  // ---- cells and nodes -----------------------------------------------------------------------------------------

  private int cellX(float x) {
    return (int) Math.floor((x - this.minX) / this.settings.cellSize);
  }

  private int cellZ(float z) {
    return (int) Math.floor((z - this.minZ) / this.settings.cellSize);
  }

  /** {@link #cellX}, but x exactly on the grid's far edge is in the last column (for {@link #walkableLine}). */
  private int endCellX(float x) {
    final int cx = cellX(x);
    return cx == this.width && (x - this.minX) / this.settings.cellSize == this.width ? cx - 1 : cx;
  }

  /** {@link #cellZ}, but z exactly on the grid's far edge is in the last row (for {@link #walkableLine}). */
  private int endCellZ(float z) {
    final int cz = cellZ(z);
    return cz == this.depth && (z - this.minZ) / this.settings.cellSize == this.depth ? cz - 1 : cz;
  }

  private boolean walkable(int node) {
    return !Float.isNaN(this.heights[node]) && !this.blocked[node];
  }

  private Vector3f point(int node, Vector3f dest) {
    final int cell = node / MAX_FLOORS;
    final float cs = this.settings.cellSize;
    return dest.set(this.minX + (cell % this.width + 0.5f) * cs, this.heights[node],
        this.minZ + (cell / this.width + 0.5f) * cs);
  }

  private static boolean finite(Vector3f p) {
    return Float.isFinite(p.x) && Float.isFinite(p.y) && Float.isFinite(p.z);
  }

  /** The floor of {@code p}'s cell closest to its height within {@code tolerance}, or -1 (also if p is not finite). */
  private int nodeAt(Vector3f p, float tolerance) {
    return finite(p) ? nodeAt(cellX(p.x), cellZ(p.z), p.y, tolerance) : -1;
  }

  /** The floor of cell (cx, cz) closest to {@code y} within {@code tolerance}, or -1. */
  private int nodeAt(int cx, int cz, float y, float tolerance) {
    if (cx < 0 || cz < 0 || cx >= this.width || cz >= this.depth) {
      return -1;
    }
    final int base = (cz * this.width + cx) * MAX_FLOORS;
    int best = -1;
    float bestDy = tolerance;
    for (int f = 0; f < MAX_FLOORS; f++) {
      if (walkable(base + f)) {
        final float dy = Math.abs(this.heights[base + f] - y);
        if (dy <= bestDy) {
          bestDy = dy;
          best = base + f;
        }
      }
    }
    return best;
  }

  /**
   * The floor under (or a little above) {@code p}, searching rings of cells up to {@code rings} away: the nearest
   * on the XZ plane, preferring floors at or below {@code p}'s height.
   */
  private int nearestNode(Vector3f p, int rings) {
    return nearestNode(p, rings, false);
  }

  /**
   * As {@link #nearestNode(Vector3f, int)}; {@code withBlocked} also considers blocked floors. Returns -1 for a
   * non-finite {@code p}; only the cells of each ring that lie inside the grid are visited, and the search ends once
   * a ring lies wholly outside it, so a far-away {@code p} or a huge {@code rings} costs at most one pass over the grid.
   */
  private int nearestNode(Vector3f p, int rings, boolean withBlocked) {
    if (!finite(p)) {
      return -1;
    }
    // long: a far-away p saturates its cell index at the int range, and ring arithmetic must not overflow
    final long cx = cellX(p.x);
    final long cz = cellZ(p.z);
    final float cs = this.settings.cellSize;
    final long maxRing = Math.max(Math.max(cx, this.width - 1L - cx), Math.max(cz, this.depth - 1L - cz));
    final long last = Math.min(rings, maxRing); // beyond it a ring has no cell inside the grid
    int best = -1;
    float bestCost = Float.MAX_VALUE;
    for (long ring = 0; ring <= last && best < 0; ring++) {
      final long z0 = Math.max(0L, cz - ring);
      final long z1 = Math.min(this.depth - 1L, cz + ring);
      for (long z = z0; z <= z1; z++) {
        final boolean edgeRow = z == cz - ring || z == cz + ring;
        // a row on the ring's top or bottom edge is walked whole (clipped to the grid), the others only at both ends
        final long x0 = edgeRow ? Math.max(0L, cx - ring) : cx - ring;
        final long x1 = edgeRow ? Math.min(this.width - 1L, cx + ring) : cx + ring;
        final long step = edgeRow ? 1L : 2L * ring;
        for (long x = x0; x <= x1; x += step) {
          if (x < 0L || x >= this.width) {
            continue;
          }
          final int base = ((int) z * this.width + (int) x) * MAX_FLOORS;
          for (int f = 0; f < MAX_FLOORS; f++) {
            if (Float.isNaN(this.heights[base + f]) || !withBlocked && this.blocked[base + f]) {
              continue;
            }
            final float dy = p.y - this.heights[base + f];
            // above the agent's head is far away, below it is where it would stand
            final float vertical = dy >= -this.settings.stepHeight ? Math.abs(dy) * 0.1f : -dy * 10f;
            final float px = this.minX + (x + 0.5f) * cs - p.x;
            final float pz = this.minZ + (z + 0.5f) * cs - p.z;
            final float cost = px * px + pz * pz + vertical * vertical;
            if (cost < bestCost) {
              bestCost = cost;
              best = base + f;
            }
          }
        }
      }
    }
    return best;
  }

  /**
   * The cell next to {@code node}'s in direction {@code d} (index into {@link #DX} / {@link #DZ}), as the node index
   * of its first floor, or -1 if it lies outside the grid.
   */
  private int nextCell(int node, int d) {
    final int cell = node / MAX_FLOORS;
    final int cx = cell % this.width + DX[d];
    final int cz = cell / this.width + DZ[d];
    return cx < 0 || cz < 0 || cx >= this.width || cz >= this.depth ? -1 : (cz * this.width + cx) * MAX_FLOORS;
  }

  /**
   * True if an agent can step from node {@code a} to {@code next}, a floor of the cell next to a's in direction
   * {@code d}: both walkable, their heights at most a step apart and, for a diagonal, both cells it passes by have a
   * walkable floor within a step of either end (no cutting corners). Either end, not both: a corner one end can step
   * onto is enough, so no diagonal that a one-sided check from either end allowed is lost. The rule is symmetric: a
   * step from a to b is allowed exactly when the step back is, so A* and the regions see the same links whichever way
   * they are taken.
   */
  private boolean linked(int a, int next, int d) {
    if (!walkable(next)) {
      return false;
    }
    final float ha = this.heights[a];
    final float hb = this.heights[next];
    final float step = this.settings.stepHeight;
    if (Math.abs(ha - hb) > step) {
      return false;
    }
    if (d < 4) {
      return true;
    }
    final int cell = a / MAX_FLOORS;
    final int cx = cell % this.width;
    final int cz = cell / this.width;
    return besideEither(cx + DX[d], cz, ha, hb) && besideEither(cx, cz + DZ[d], ha, hb);
  }

  /** True if cell (cx, cz) has a walkable floor within a step of at least one of the two heights. */
  private boolean besideEither(int cx, int cz, float ha, float hb) {
    final int base = (cz * this.width + cx) * MAX_FLOORS; // a diagonal's corner cells are inside the grid
    final float step = this.settings.stepHeight;
    for (int f = 0; f < MAX_FLOORS; f++) {
      final float h = this.heights[base + f];
      if (walkable(base + f) && (Math.abs(h - ha) <= step || Math.abs(h - hb) <= step)) {
        return true;
      }
    }
    return false;
  }

  private static final int[] DX = { 1, -1, 0, 0, 1, 1, -1, -1 };
  private static final int[] DZ = { 0, 0, 1, -1, 1, -1, 1, -1 };
  /** One direction of each opposite pair (+x, +z, +x+z, +x-z): enough to see every symmetric link once. */
  private static final int[] FORWARD = { 0, 2, 4, 5 };

  // ---- connected regions ------------------------------------------------------------------------------------------

  private boolean sameRegion(int a, int b) {
    if (this.regionsDirty) {
      labelRegions();
    }
    return this.region[a] >= 0 && this.region[a] == this.region[b];
  }

  /**
   * Labels every walkable node with its region: the nodes joined by the links A* follows ({@link #linked}). The links
   * are symmetric, so a region is exactly the set of nodes A* can reach from any of its nodes: never more (a false
   * "reachable") and never less (a missing path). Because links are symmetric, each pair of neighbouring cells is
   * looked at once, from one side ({@link #FORWARD}); a cell's floors fill its first slots, so the first empty
   * slot ends it.
   */
  private void labelRegions() {
    final int n = this.heights.length;
    if (this.region == null) {
      this.region = new int[n];
    }
    final int[] root = this.region; // union-find parents first, labels after
    for (int i = 0; i < n; i++) {
      root[i] = walkable(i) ? i : -1;
    }
    for (int node = 0; node < n; node++) {
      if (root[node] < 0) {
        continue;
      }
      for (final int d : FORWARD) {
        final int base = nextCell(node, d);
        for (int f = 0; base >= 0 && f < MAX_FLOORS && !Float.isNaN(this.heights[base + f]); f++) {
          if (!linked(node, base + f, d)) {
            continue;
          }
          final int ra = find(root, node);
          final int rb = find(root, base + f);
          if (ra != rb) {
            root[Math.max(ra, rb)] = Math.min(ra, rb);
          }
        }
      }
    }
    for (int i = 0; i < n; i++) {
      if (root[i] >= 0) {
        root[i] = find(root, i);
      }
    }
    this.regionsDirty = false;
    this.relabelCount++;
  }

  private static int find(int[] root, int i) {
    while (root[i] != i) {
      root[i] = root[root[i]];
      i = root[i];
    }
    return i;
  }

  /** A* from start to goal; the nodes of the path in order, or null. */
  private int[] search(int start, int goal) {
    final int n = this.heights.length;
    if (this.g == null) {
      this.g = new float[n];
      this.parent = new int[n];
      this.visited = new int[n];
    }
    if (++this.search == 0) { // wrapped: forget every old mark
      Arrays.fill(this.visited, 0);
      this.search = 1;
    }
    final var goalPoint = point(goal, new Vector3f());
    final var p = new Vector3f();
    final var q = new Vector3f();
    this.open.clear();
    this.g[start] = 0f;
    this.parent[start] = -1;
    this.visited[start] = this.search;
    this.open.push(start, heuristic(point(start, p), goalPoint));
    while (!this.open.isEmpty()) {
      final int node = this.open.pop();
      if (node == goal) {
        int count = 0;
        for (int k = node; k >= 0; k = this.parent[k]) {
          count++;
        }
        final int[] path = new int[count];
        for (int k = node; k >= 0; k = this.parent[k]) {
          path[--count] = k;
        }
        return path;
      }
      if (this.visited[node] == -this.search) {
        continue; // closed already (a stale heap entry)
      }
      this.visited[node] = -this.search;
      this.lastExpanded++;
      point(node, p);
      for (int d = 0; d < 8; d++) {
        final int base = nextCell(node, d);
        for (int f = 0; base >= 0 && f < MAX_FLOORS; f++) {
          final int next = base + f;
          if (this.visited[next] == -this.search || !linked(node, next, d)) {
            continue;
          }
          relax(node, next, d, p, q, goalPoint);
        }
      }
    }
    return null;
  }

  /** A* step from the closed {@code node} (at {@code p}) to its linked neighbour {@code next}. */
  private void relax(int node, int next, int d, Vector3f p, Vector3f q, Vector3f goalPoint) {
    point(next, q);
    final float dy = q.y - p.y;
    final float step = (d >= 4 ? 1.41421356f : 1f) * this.settings.cellSize;
    final float cost = this.g[node] + (float) Math.sqrt(step * step + dy * dy);
    if (this.visited[next] != this.search || cost < this.g[next]) {
      this.visited[next] = this.search;
      this.g[next] = cost;
      this.parent[next] = node;
      this.open.push(next, cost + heuristic(q, goalPoint));
    }
  }

  /** Octile distance on the grid, plus the climb: never more than the real cost. */
  private static float heuristic(Vector3f a, Vector3f b) {
    final float dx = Math.abs(a.x - b.x);
    final float dz = Math.abs(a.z - b.z);
    final float flat = Math.max(dx, dz) + 0.41421356f * Math.min(dx, dz);
    final float dy = a.y - b.y;
    return (float) Math.sqrt(flat * flat + dy * dy);
  }

  /**
   * True if an agent can walk straight from node a to node b: every cell the line (widened to the agent's sides)
   * passes over has a floor within a step of the last one.
   */
  private boolean straight(int a, int b) {
    final var pa = point(a, new Vector3f());
    final var pb = point(b, new Vector3f());
    final float dx = pb.x - pa.x;
    final float dz = pb.z - pa.z;
    final float len = (float) Math.sqrt(dx * dx + dz * dz);
    final float cs = this.settings.cellSize;
    final int steps = Math.max(1, (int) Math.ceil(len / (cs * 0.25f)));
    // the centre line and two lines at the agent's sides, so a straight path does not graze corners
    final float side = Math.min(this.settings.agentRadius, 0.49f * cs);
    final float nx = len > 0f ? -dz / len * side : 0f;
    final float nz = len > 0f ? dx / len * side : 0f;
    for (int line = -1; line <= 1; line++) {
      float y = pa.y;
      for (int i = 0; i <= steps; i++) {
        final float t = (float) i / steps;
        final int node = nodeAt(cellX(pa.x + dx * t + nx * line), cellZ(pa.z + dz * t + nz * line), y,
            this.settings.stepHeight);
        if (node < 0) {
          return false;
        }
        y = this.heights[node];
      }
      if (Math.abs(y - pb.y) > this.settings.stepHeight) {
        return false;
      }
    }
    return true;
  }

  /** A binary min-heap of node indices by priority. */
  private static final class NodeHeap {
    private int[] nodes = new int[64];
    private float[] keys = new float[64];
    private int size;

    void clear() {
      this.size = 0;
    }

    boolean isEmpty() {
      return this.size == 0;
    }

    void push(int node, float key) {
      if (this.size == this.nodes.length) {
        this.nodes = Arrays.copyOf(this.nodes, this.size * 2);
        this.keys = Arrays.copyOf(this.keys, this.size * 2);
      }
      int i = this.size++;
      while (i > 0) {
        final int up = (i - 1) / 2;
        if (this.keys[up] <= key) {
          break;
        }
        this.nodes[i] = this.nodes[up];
        this.keys[i] = this.keys[up];
        i = up;
      }
      this.nodes[i] = node;
      this.keys[i] = key;
    }

    int pop() {
      final int top = this.nodes[0];
      final int last = this.nodes[--this.size];
      final float key = this.keys[this.size];
      int i = 0;
      while (true) {
        int child = 2 * i + 1;
        if (child >= this.size) {
          break;
        }
        if (child + 1 < this.size && this.keys[child + 1] < this.keys[child]) {
          child++;
        }
        if (this.keys[child] >= key) {
          break;
        }
        this.nodes[i] = this.nodes[child];
        this.keys[i] = this.keys[child];
        i = child;
      }
      this.nodes[i] = last;
      this.keys[i] = key;
      return top;
    }
  }
}
