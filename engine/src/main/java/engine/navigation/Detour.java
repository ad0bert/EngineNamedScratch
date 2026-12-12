package engine.navigation;

import java.util.Arrays;
import java.util.List;

import org.joml.Vector3f;

/**
 * Plans a short way round agents that stand still, for a {@link NavAgent} that is stuck among them (for example in
 * the middle of a group gathered at a point). The grid's cells are too coarse to pass between two agents, so this
 * searches a finer square lattice in a window round the agent and the point where it rejoins its path: a lattice point
 * is free if the grid is walkable there and it is at least the two radii away from every standing agent (a diagonal
 * step also needs the two lattice points beside it walkable, so it does not cut the corner of a cell without floor).
 * The result is straightened like {@link NavGrid#findPath}, along lines that stay on walkable cells
 * ({@link NavGrid#walkableLine}). If the rejoin point cannot be reached in that window but the search got to its
 * edge, it searches again in the widest window ({@link #MAX_SIDE} lattice cells, centred between the agent and the
 * rejoin point) and, if the rejoin point is free, in ones two and four times as wide with lattice cells as much
 * larger (each lattice step then checked with {@link NavGrid#walkableLine}), so a way round a long row of agents is
 * found if it stays within 19.2 m of that centre (with cells of 0.2 m or more). If it still cannot be reached, the
 * way leads as near to it as possible on the fine lattice, to a point from which it is in walkable straight sight
 * (not round the far side of a wall).
 *
 * <p>
 * Agents that may make room (see {@link NavAgent}) are added as soft blockers: the search may cross them, at a
 * higher cost, and {@link #crossing} tells where the way goes through one so it can be asked to step aside.
 */
final class Detour {
  /** Side of a lattice cell in metres at most (smaller if the grid's cells are). */
  private static final float STEP = 0.1f;
  /** The window reaches this far beyond the agent and the rejoin point, in metres. */
  private static final float BORDER = 1.5f;
  /** Largest window side in lattice cells; longer detours are cut to the part near the agent. */
  private static final int MAX_SIDE = 96;
  /**
   * How often the widest window may double (with its lattice cells, so the cost stays that of {@link #MAX_SIDE}
   * squared) when the way round is not found in it: up to 4 x 96 lattice cells of 0.1 m, 38.4 m across.
   */
  private static final int WIDEN = 2;
  private static final float SQRT2 = (float) Math.sqrt(2.0);
  /** Cost of a lattice step inside a soft blocker, as a multiple of a free one. */
  private static final float SOFT_COST = 6f;
  /**
   * Room the way keeps from blockers beyond their reach where it can, in metres: a step closer costs
   * {@link #CLOSE_COST} times more, and the way is straightened only along lines that keep it (else it stays on the
   * lattice), so that it does not graze agents where there is room.
   */
  static final float PREFER = 0.06f;
  private static final float CLOSE_COST = 3f;
  /** Floats per blocker: x, z, reach, tag (negative: hard), crossed by the last way (1) or not (0). */
  private static final int STRIDE = 5;

  private final NavGrid grid;
  /** Standing agents to keep clear of: x, z, the distance to keep from the centre (both radii) and a tag, per agent. */
  private float[] blockers = new float[STRIDE * 8];
  private int blockerCount;
  private final Vector3f probe = new Vector3f();

  // lattice search state, reused
  private int side;
  private float x0;
  private float z0;
  private float step;
  /** The finest lattice side, {@link #STEP} or half a grid cell; wider windows use a multiple of it. */
  private float fine;
  private float[] cost = new float[0];
  private float[] heights = new float[0];
  private int[] parent = new int[0];
  private boolean[] closed = new boolean[0];
  private int[] heap = new int[0];
  private float[] heapKey = new float[0];
  /**
   * Per lattice cell of the window: inside a hard blocker ({@link #HARD}), inside a soft one ({@link #SOFT}), within
   * {@link #PREFER} beyond a hard one ({@link #CLOSE}).
   */
  private byte[] kinds = new byte[0];
  private static final byte HARD = 1;
  private static final byte SOFT = 2;
  private static final byte CLOSE = 4;
  private int heapSize;
  /** Lattice cells of the last way found, from the start (before straightening). */
  private int[] cells = new int[0];
  private int cellCount;
  private boolean reached;
  /** The last search reached the edge of its window (a wider one might find more). */
  private boolean edge;
  /** Points written by the last {@link #way}. */
  int wayCount;
  /** Number of times {@link #plan} searched the wider windows (the widest, then the coarser ones), for tests. */
  int widenings;
  /** The last {@link #plan} searched the wider windows. */
  private boolean widened;

  Detour(NavGrid grid) {
    this.grid = grid;
  }

  void clearBlockers() {
    this.blockerCount = 0;
  }

  /** Adds a standing agent at (x, z) whose centre must stay {@code reach} away. */
  void addBlocker(float x, float z, float reach) {
    addBlocker(x, z, reach, -1);
  }

  /**
   * Adds a standing agent at (x, z) whose centre should stay {@code reach} away; with {@code tag} 0 or more it is soft
   * (the way may cross it at a cost; see {@link #crossing}).
   */
  void addBlocker(float x, float z, float reach, int tag) {
    if ((this.blockerCount + 1) * STRIDE > this.blockers.length) {
      this.blockers = Arrays.copyOf(this.blockers, this.blockers.length * 2);
    }
    final int i = this.blockerCount++ * STRIDE;
    this.blockers[i] = x;
    this.blockers[i + 1] = z;
    this.blockers[i + 2] = reach;
    this.blockers[i + 3] = tag;
    this.blockers[i + 4] = 0f;
  }

  /** True if the last {@link #plan} searched the wider windows (not only the first one). */
  boolean widened() {
    return this.widened;
  }

  /** True if the last {@link #plan} reached its end point (not only the point nearest to it). */
  boolean reached() {
    return this.reached;
  }

  /** True if the last way crosses the soft blocker with {@code tag}. */
  boolean crosses(int tag) {
    for (int b = 0; b < this.blockerCount * STRIDE; b += STRIDE) {
      if ((int) this.blockers[b + 3] == tag) {
        return this.blockers[b + 4] != 0f;
      }
    }
    return false;
  }

  /**
   * The lattice points of the last way, from the start to {@code beyond} metres past the last soft blocker it
   * crosses (or to its end), as x, z pairs into {@code out} (grown if needed); returns the new array, with the number
   * of points in {@link #wayCount}.
   */
  float[] way(float beyond, float[] out) {
    int last = 0;
    final var at = new Vector3f();
    for (int i = 0; i < this.cellCount; i++) {
      point(this.cells[i], at);
      for (int b = 0; b < this.blockerCount * STRIDE; b += STRIDE) {
        if (this.blockers[b + 4] != 0f) {
          final float dx = at.x - this.blockers[b];
          final float dz = at.z - this.blockers[b + 1];
          if (dx * dx + dz * dz < this.blockers[b + 2] * this.blockers[b + 2]) {
            last = i;
          }
        }
      }
    }
    final int end = Math.min(this.cellCount, last + 1 + (int) Math.ceil(beyond / this.step));
    final float[] xz = out.length >= end * 2 ? out : new float[end * 2];
    for (int i = 0; i < end; i++) {
      point(this.cells[i], at);
      xz[2 * i] = at.x;
      xz[2 * i + 1] = at.z;
    }
    this.wayCount = end;
    return xz;
  }

  /**
   * True if walking straight from {@code a} to {@code b} keeps the reach (less {@code slack} metres) of every blocker
   * that the last way does not cross and that {@code a} is not already inside, and, when {@code a} is walkable, stays on
   * walkable cells (every cell it passes over, see {@link NavGrid#walkableLine}).
   */
  boolean clear(Vector3f a, Vector3f b, float slack) {
    final float dx = b.x - a.x;
    final float dz = b.z - a.z;
    final float len2 = dx * dx + dz * dz;
    for (int i = 0; i < this.blockerCount * STRIDE; i += STRIDE) {
      if (this.blockers[i + 4] != 0f) {
        continue; // soft and crossed by the way found: it makes room
      }
      final float bx = this.blockers[i];
      final float bz = this.blockers[i + 1];
      final float reach = this.blockers[i + 2] - slack;
      final float ax = bx - a.x;
      final float az = bz - a.z;
      if (ax * ax + az * az < reach * reach) {
        // starts inside (a little, within the tolerance of its neighbours): fine while it does not get closer
        if (ax * dx + az * dz > 0f) {
          return false;
        }
        continue;
      }
      final float t = len2 > 0f ? Math.max(0f, Math.min(1f, (ax * dx + az * dz) / len2)) : 0f;
      final float cx = ax - dx * t;
      final float cz = az - dz * t;
      if (cx * cx + cz * cz < reach * reach) {
        return false;
      }
    }
    return !this.grid.isWalkable(a) || this.grid.walkableLine(a, b);
  }

  /**
   * Writes into {@code out} the turning points of a way from {@code from} to {@code to} (not including {@code from};
   * the last is {@code to} or the reachable point nearest to it). Returns false, leaving {@code out} empty, if there
   * is no way that gets nearer to {@code to} than {@code from} is.
   */
  boolean plan(Vector3f from, Vector3f to, List<Vector3f> out) {
    return plan(from, to, out, null);
  }

  /**
   * Adds the blockers a wider window needs: before searching a window wider than the first, {@link #plan} asks for
   * those up to {@code radius} metres from the start (its farthest corner) that were not added yet.
   */
  interface Widening {
    void reach(float radius);
  }

  /**
   * Like {@link #plan(Vector3f, Vector3f, List)}, asking {@code widening} (if not null) for the blockers of each wider
   * window before searching it.
   */
  boolean plan(Vector3f from, Vector3f to, List<Vector3f> out, Widening widening) {
    return plan(from, to, out, widening, true);
  }

  /**
   * Like {@link #plan(Vector3f, Vector3f, List, Widening)}; without {@code wide} it searches only the first window
   * (no wider ones), so that an agent that has just found no way round in them does not search them again at once.
   * {@link #widened()} tells whether it searched the wider ones.
   */
  boolean plan(Vector3f from, Vector3f to, List<Vector3f> out, Widening widening, boolean wide) {
    out.clear();
    this.widened = false;
    this.reached = false;
    for (int b = 0; b < this.blockerCount * STRIDE; b += STRIDE) {
      this.blockers[b + 4] = 0f;
    }
    this.cellCount = 0;
    this.fine = Math.min(STEP, this.grid.settings().cellSize * 0.5f);
    this.step = this.fine;
    int best = search(from, to, false);
    if (wide && !this.reached && this.edge) {
      // the way round may lie outside the window (a long row of agents): look in the widest one, then (if the rejoin
      // point is free) in ones twice and four times as wide on coarser lattices, before settling for the nearest point
      this.widenings++;
      this.widened = true;
      widen(from, to, widening);
      best = search(from, to, true);
      final boolean free = !blocked(to.x, to.z) && this.grid.isWalkable(to);
      if (free && !this.reached && this.edge) {
        keep(best);
      }
      for (int level = 1; level <= WIDEN && free && !this.reached && this.edge; level++) {
        this.step = this.fine * (1 << level);
        widen(from, to, widening);
        best = search(from, to, true);
      }
      if (!this.reached && this.step != this.fine) {
        // none got there: the fine lattice's nearest point is the better one (the blockers added for the coarser
        // windows lie outside its window, a controller's skin aside, so searching it again would find the same way)
        best = restore();
      }
    }
    if (best < 0) {
      return false;
    }
    // the lattice cells from the start to the best one, then straightened
    int count = 0;
    for (int c = best; c >= 0; c = this.parent[c]) {
      count++;
    }
    if (count < 2) {
      return true; // it reached the end point's lattice cell where it starts: no turning points
    }
    if (this.cells.length < count) {
      this.cells = new int[Math.max(count, this.cells.length * 2)];
    }
    final int[] cells = this.cells;
    this.cellCount = count;
    for (int c = best, i = count - 1; c >= 0; c = this.parent[c], i--) {
      cells[i] = c;
    }
    final var cell = new Vector3f();
    for (int b = 0; b < this.blockerCount * STRIDE; b += STRIDE) {
      if (this.blockers[b + 3] < 0f) {
        continue;
      }
      final float reach = this.blockers[b + 2];
      for (int i = 0; i < count; i++) {
        point(cells[i], cell);
        final float dx = cell.x - this.blockers[b];
        final float dz = cell.z - this.blockers[b + 1];
        if (dx * dx + dz * dz < reach * reach) {
          this.blockers[b + 4] = 1f;
          break;
        }
      }
    }
    final var at = new Vector3f(from);
    final var candidate = new Vector3f();
    int i = 0;
    while (i < count - 1) {
      int j = count - 1;
      while (j > i + 1 && !clear(at, point(cells[j], candidate), -PREFER)) {
        j--;
      }
      out.add(point(cells[j], new Vector3f()));
      at.set(out.get(out.size() - 1));
      i = j;
    }
    final var before = out.size() > 1 ? out.get(out.size() - 2) : from;
    if (this.reached && !blocked(to.x, to.z) && (!this.grid.isWalkable(before) || this.grid.walkableLine(before, to))) {
      out.get(out.size() - 1).set(to); // end on the rejoin point itself, not the lattice cell holding it
    }
    return true;
  }

  /** The way to the best cell of the widest fine window, kept while the coarser windows are searched. */
  private int[] kept = new int[0];
  private float[] keptHeights = new float[0];
  private int keptCount;
  private float keptX0;
  private float keptZ0;
  private int keptSide;

  /** Keeps the window and the lattice cells (with their floor heights) from the start to {@code best} (if any). */
  private void keep(int best) {
    this.keptCount = 0;
    this.keptX0 = this.x0;
    this.keptZ0 = this.z0;
    this.keptSide = this.side;
    for (int c = best; c >= 0; c = this.parent[c]) {
      if (this.keptCount == this.kept.length) {
        this.kept = Arrays.copyOf(this.kept, this.keptCount * 2 + 16);
        this.keptHeights = Arrays.copyOf(this.keptHeights, this.kept.length);
      }
      this.kept[this.keptCount] = c;
      this.keptHeights[this.keptCount++] = this.heights[c];
    }
  }

  /** Puts back the window and way of {@link #keep}; returns its best cell, or -1 if there was none. */
  private int restore() {
    this.step = this.fine;
    this.x0 = this.keptX0;
    this.z0 = this.keptZ0;
    this.side = this.keptSide;
    for (int i = 0; i < this.keptCount; i++) {
      final int c = this.kept[i];
      this.parent[c] = i + 1 < this.keptCount ? this.kept[i + 1] : -1;
      this.heights[c] = this.keptHeights[i];
    }
    return this.keptCount > 0 ? this.kept[0] : -1;
  }

  /** Asks {@code widening} for the blockers of the widest window at the current {@link #step}. */
  private void widen(Vector3f from, Vector3f to, Widening widening) {
    if (widening != null) {
      final float half = MAX_SIDE * this.step * 0.5f;
      widening.reach((float) Math.hypot((to.x - from.x) * 0.5f, (to.z - from.z) * 0.5f) + half * SQRT2);
    }
  }

  /**
   * Searches the lattice of side {@link #step} from {@code from} towards {@code to} in a window {@link #BORDER} round
   * both, or (if {@code wide}) in the widest window ({@link #MAX_SIDE} cells) centred between them. Sets
   * {@link #reached} and returns the lattice cell the way ends on: {@code to}'s own (on a coarser lattice than
   * {@link #fine}, also one within a lattice side of {@code to} in walkable sight of it), or else the one nearest to
   * {@code to} from which {@code to} is in walkable sight (so not one behind a wall, round its end); -1 if there is
   * none nearer than the start.
   */
  private int search(Vector3f from, Vector3f to, boolean wide) {
    float minX;
    float minZ;
    if (wide) {
      this.side = MAX_SIDE;
      final float half = this.side * this.step * 0.5f;
      minX = (from.x + to.x) * 0.5f - half;
      minZ = (from.z + to.z) * 0.5f - half;
    } else {
      minX = Math.min(from.x, to.x) - BORDER;
      minZ = Math.min(from.z, to.z) - BORDER;
      final float extent = Math.max(Math.max(from.x, to.x) + BORDER - minX, Math.max(from.z, to.z) + BORDER - minZ);
      this.side = Math.min(MAX_SIDE, (int) Math.ceil(extent / this.step) + 1);
      // keep the agent near the middle if the window had to be cut
      final float half = this.side * this.step * 0.5f;
      if (extent > this.side * this.step) {
        minX = from.x - half;
        minZ = from.z - half;
      }
    }
    this.x0 = minX;
    this.z0 = minZ;
    this.reached = false;
    this.edge = false;
    final int n = this.side * this.side;
    if (this.cost.length < n) {
      this.cost = new float[n];
      this.heights = new float[n];
      this.parent = new int[n];
      this.closed = new boolean[n];
      this.heap = new int[n];
      this.heapKey = new float[n];
      this.kinds = new byte[n];
    }
    Arrays.fill(this.cost, 0, n, Float.MAX_VALUE);
    Arrays.fill(this.closed, 0, n, false);
    this.heapSize = 0;
    final int start = index(from.x, from.z);
    if (start < 0) {
      return -1;
    }
    markBlockers();
    this.cost[start] = 0f;
    this.heights[start] = from.y;
    this.parent[start] = -1;
    push(start, heuristic(start, to));
    int best = start;
    float bestH = heuristic(start, to);
    final int goal = index(to.x, to.z);
    final var at = new Vector3f();
    final var line = new Vector3f();
    final boolean coarse = this.step > this.fine;
    final boolean toFree = coarse && !blocked(to.x, to.z);
    while (this.heapSize > 0) {
      final int cur = pop();
      if (this.closed[cur]) {
        continue;
      }
      this.closed[cur] = true;
      if (cur == goal) {
        this.reached = true;
        return cur;
      }
      final float h = heuristic(cur, to);
      if (coarse && h <= this.step && toFree && this.grid.walkableLine(point(cur, at), to)) {
        // a coarse lattice cell's centre may lie in a wall's margin or an agent's reach next to the rejoin point
        this.reached = true;
        return cur;
      }
      if (h < bestH && this.grid.walkableLine(point(cur, at), to)) {
        bestH = h;
        best = cur;
      }
      final int cx = cur % this.side;
      final int cz = cur / this.side;
      if (cx == 0 || cz == 0 || cx == this.side - 1 || cz == this.side - 1) {
        this.edge = true;
      }
      for (int dz = -1; dz <= 1; dz++) {
        for (int dx = -1; dx <= 1; dx++) {
          if (dx == 0 && dz == 0) {
            continue;
          }
          final int nx = cx + dx;
          final int nz = cz + dz;
          if (nx < 0 || nz < 0 || nx >= this.side || nz >= this.side) {
            continue;
          }
          final int nb = nz * this.side + nx;
          if (this.closed[nb]) {
            continue;
          }
          final float px = this.x0 + (nx + 0.5f) * this.step;
          final float pz = this.z0 + (nz + 0.5f) * this.step;
          final byte kind = this.kinds[nb];
          final float c = this.cost[cur] + (dx != 0 && dz != 0 ? SQRT2 : 1f) * this.step
              * ((kind & SOFT) != 0 ? SOFT_COST : (kind & CLOSE) != 0 ? CLOSE_COST : 1f);
          if (c >= this.cost[nb]) {
            continue;
          }
          if ((kind & HARD) != 0) {
            continue;
          }
          if (coarse) {
            // a lattice cell wider than half a grid cell: every step must stay on walkable cells (from the agent
            // itself on the first one, as the start cell's centre may not be walkable)
            if (!this.grid.walkableLine(cur == start ? from : point(cur, at), line.set(px, 0f, pz))) {
              continue;
            }
          } else if (dx != 0 && dz != 0 && !(floor(cur, cx + dx, cz) && floor(cur, cx, cz + dz))) {
            continue; // a diagonal step could cut the corner of a cell without a floor
          }
          final float floor = this.grid.floorHeight(this.probe.set(px, this.heights[cur], pz));
          if (Float.isNaN(floor)) {
            continue;
          }
          this.cost[nb] = c;
          this.heights[nb] = floor;
          this.parent[nb] = cur;
          push(nb, c + heuristic(nb, to));
        }
      }
    }
    return best == start ? -1 : best;
  }

  /** True if the grid has a floor at lattice point (x, z) within a step of the floor at lattice cell {@code from}. */
  private boolean floor(int from, int x, int z) {
    return !Float.isNaN(this.grid.floorHeight(this.probe.set(this.x0 + (x + 0.5f) * this.step, this.heights[from],
        this.z0 + (z + 0.5f) * this.step)));
  }

  /**
   * Fills {@link #kinds} for the window: each blocker marks the lattice points within its reach (and, if hard, within
   * {@link #PREFER} beyond it); a lattice point is inside if its distance to the blocker is less than the reach.
   */
  private void markBlockers() {
    Arrays.fill(this.kinds, 0, this.side * this.side, (byte) 0);
    for (int i = 0; i < this.blockerCount * STRIDE; i += STRIDE) {
      final float bx = this.blockers[i];
      final float bz = this.blockers[i + 1];
      final boolean hard = this.blockers[i + 3] < 0f;
      final float reach = this.blockers[i + 2];
      final float outer = hard ? reach + PREFER : reach;
      final int ax = Math.max(0, (int) Math.floor((bx - outer - this.x0) / this.step) - 1);
      final int az = Math.max(0, (int) Math.floor((bz - outer - this.z0) / this.step) - 1);
      final int ex = Math.min(this.side - 1, (int) Math.ceil((bx + outer - this.x0) / this.step) + 1);
      final int ez = Math.min(this.side - 1, (int) Math.ceil((bz + outer - this.z0) / this.step) + 1);
      for (int z = az; z <= ez; z++) {
        final float dz = bz - (this.z0 + (z + 0.5f) * this.step);
        for (int x = ax; x <= ex; x++) {
          final float dx = bx - (this.x0 + (x + 0.5f) * this.step);
          final float d2 = dx * dx + dz * dz;
          final int cell = z * this.side + x;
          if (d2 < reach * reach) {
            this.kinds[cell] |= hard ? HARD : SOFT;
          }
          if (hard && d2 < outer * outer) {
            this.kinds[cell] |= CLOSE;
          }
        }
      }
    }
  }

  /** True if (x, z) is within the reach of a hard blocker. */
  private boolean blocked(float x, float z) {
    for (int i = 0; i < this.blockerCount * STRIDE; i += STRIDE) {
      if (this.blockers[i + 3] < 0f) {
        final float dx = this.blockers[i] - x;
        final float dz = this.blockers[i + 1] - z;
        final float reach = this.blockers[i + 2];
        if (dx * dx + dz * dz < reach * reach) {
          return true;
        }
      }
    }
    return false;
  }

  private Vector3f point(int cell, Vector3f dest) {
    return dest.set(this.x0 + (cell % this.side + 0.5f) * this.step, this.heights[cell],
        this.z0 + (cell / this.side + 0.5f) * this.step);
  }

  private int index(float x, float z) {
    final int cx = (int) Math.floor((x - this.x0) / this.step);
    final int cz = (int) Math.floor((z - this.z0) / this.step);
    if (cx < 0 || cz < 0 || cx >= this.side || cz >= this.side) {
      return -1;
    }
    return cz * this.side + cx;
  }

  private float heuristic(int cell, Vector3f to) {
    final float x = this.x0 + (cell % this.side + 0.5f) * this.step;
    final float z = this.z0 + (cell / this.side + 0.5f) * this.step;
    return (float) Math.hypot(to.x - x, to.z - z);
  }

  // ---- binary min-heap of lattice cells (stale entries are skipped when popped) ---------------------------------

  private void push(int cell, float key) {
    if (this.heapSize == this.heap.length) {
      this.heap = Arrays.copyOf(this.heap, this.heapSize * 2 + 16);
      this.heapKey = Arrays.copyOf(this.heapKey, this.heap.length);
    }
    int i = this.heapSize++;
    while (i > 0) {
      final int p = (i - 1) / 2;
      if (this.heapKey[p] <= key) {
        break;
      }
      this.heap[i] = this.heap[p];
      this.heapKey[i] = this.heapKey[p];
      i = p;
    }
    this.heap[i] = cell;
    this.heapKey[i] = key;
  }

  private int pop() {
    final int top = this.heap[0];
    final int last = this.heap[--this.heapSize];
    final float key = this.heapKey[this.heapSize];
    int i = 0;
    while (true) {
      int c = 2 * i + 1;
      if (c >= this.heapSize) {
        break;
      }
      if (c + 1 < this.heapSize && this.heapKey[c + 1] < this.heapKey[c]) {
        c++;
      }
      if (this.heapKey[c] >= key) {
        break;
      }
      this.heap[i] = this.heap[c];
      this.heapKey[i] = this.heapKey[c];
      i = c;
    }
    this.heap[i] = last;
    this.heapKey[i] = key;
    return top;
  }
}
