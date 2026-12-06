package engine.navigation;

import java.util.Arrays;
import java.util.List;

import org.joml.Vector3f;

/**
 * Plans a short way round agents that stand still, for a {@link NavAgent} that is stuck among them (for example in
 * the middle of a group gathered at a point). The grid's cells are too coarse to pass between two agents, so this
 * searches a finer square lattice in a window round the agent and the point where it rejoins its path: a lattice point
 * is free if the grid is walkable there and it is at least the two radii away from every standing agent. The result is
 * straightened like {@link NavGrid#findPath}. If the rejoin point cannot be reached, the way leads as near to it as
 * possible.
 */
final class Detour {
  /** Side of a lattice cell in metres at most (smaller if the grid's cells are). */
  private static final float STEP = 0.1f;
  /** The window reaches this far beyond the agent and the rejoin point, in metres. */
  private static final float BORDER = 1.5f;
  /** Largest window side in lattice cells; longer detours are cut to the part near the agent. */
  private static final int MAX_SIDE = 96;
  private static final float SQRT2 = (float) Math.sqrt(2.0);

  private final NavGrid grid;
  /** Standing agents to keep clear of: x, z and the distance to keep from the centre (both radii), per agent. */
  private float[] blockers = new float[12];
  private int blockerCount;
  private final Vector3f probe = new Vector3f();

  // lattice search state, reused
  private int side;
  private float x0;
  private float z0;
  private float step;
  private float[] cost = new float[0];
  private float[] heights = new float[0];
  private int[] parent = new int[0];
  private boolean[] closed = new boolean[0];
  private int[] heap = new int[0];
  private float[] heapKey = new float[0];
  private int heapSize;

  Detour(NavGrid grid) {
    this.grid = grid;
  }

  void clearBlockers() {
    this.blockerCount = 0;
  }

  /** Adds a standing agent at (x, z) whose centre must stay {@code reach} away. */
  void addBlocker(float x, float z, float reach) {
    if (this.blockerCount * 3 == this.blockers.length) {
      this.blockers = Arrays.copyOf(this.blockers, this.blockers.length * 2);
    }
    final int i = this.blockerCount++ * 3;
    this.blockers[i] = x;
    this.blockers[i + 1] = z;
    this.blockers[i + 2] = reach;
  }

  int blockerCount() {
    return this.blockerCount;
  }

  /**
   * True if walking straight from {@code a} to {@code b} keeps the reach of every blocker it is not already inside
   * (allowing {@code slack} metres), and, when {@code a} is walkable, stays on walkable cells.
   */
  boolean clear(Vector3f a, Vector3f b, float slack) {
    final float dx = b.x - a.x;
    final float dz = b.z - a.z;
    final float len2 = dx * dx + dz * dz;
    for (int i = 0; i < this.blockerCount * 3; i += 3) {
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
    if (!this.grid.isWalkable(a)) {
      return true;
    }
    final float len = (float) Math.sqrt(len2);
    final float stride = Math.min(STEP, this.grid.settings().cellSize * 0.5f);
    final int samples = (int) Math.ceil(len / stride);
    float y = a.y;
    for (int k = 1; k <= samples; k++) {
      final float t = (float) k / samples;
      this.probe.set(a.x + dx * t, y, a.z + dz * t);
      final float floor = this.grid.floorHeight(this.probe);
      if (Float.isNaN(floor)) {
        return false;
      }
      y = floor;
    }
    return true;
  }

  /**
   * Writes into {@code out} the turning points of a way from {@code from} to {@code to} (not including {@code from};
   * the last is {@code to} or the reachable point nearest to it). Returns false, leaving {@code out} empty, if there
   * is no way that gets nearer to {@code to} than {@code from} is.
   */
  boolean plan(Vector3f from, Vector3f to, List<Vector3f> out) {
    out.clear();
    this.step = Math.min(STEP, this.grid.settings().cellSize * 0.5f);
    float minX = Math.min(from.x, to.x) - BORDER;
    float minZ = Math.min(from.z, to.z) - BORDER;
    final float extent = Math.max(Math.max(from.x, to.x) + BORDER - minX, Math.max(from.z, to.z) + BORDER - minZ);
    this.side = Math.min(MAX_SIDE, (int) Math.ceil(extent / this.step) + 1);
    // keep the agent near the middle if the window had to be cut
    final float half = this.side * this.step * 0.5f;
    if (extent > this.side * this.step) {
      minX = from.x - half;
      minZ = from.z - half;
    }
    this.x0 = minX;
    this.z0 = minZ;
    final int n = this.side * this.side;
    if (this.cost.length < n) {
      this.cost = new float[n];
      this.heights = new float[n];
      this.parent = new int[n];
      this.closed = new boolean[n];
      this.heap = new int[n];
      this.heapKey = new float[n];
    }
    Arrays.fill(this.cost, 0, n, Float.MAX_VALUE);
    Arrays.fill(this.closed, 0, n, false);
    this.heapSize = 0;
    final int start = index(from.x, from.z);
    if (start < 0) {
      return false;
    }
    this.cost[start] = 0f;
    this.heights[start] = from.y;
    this.parent[start] = -1;
    push(start, heuristic(start, to));
    int best = start;
    float bestH = heuristic(start, to);
    final int goal = index(to.x, to.z);
    while (this.heapSize > 0) {
      final int cur = pop();
      if (this.closed[cur]) {
        continue;
      }
      this.closed[cur] = true;
      final float h = heuristic(cur, to);
      if (h < bestH) {
        bestH = h;
        best = cur;
      }
      if (cur == goal) {
        break;
      }
      final int cx = cur % this.side;
      final int cz = cur / this.side;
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
          final float c = this.cost[cur] + (dx != 0 && dz != 0 ? SQRT2 : 1f) * this.step;
          if (c >= this.cost[nb]) {
            continue;
          }
          final float px = this.x0 + (nx + 0.5f) * this.step;
          final float pz = this.z0 + (nz + 0.5f) * this.step;
          if (blocked(px, pz)) {
            continue;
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
    if (best == start) {
      return false;
    }
    // the lattice cells from the start to the best one, then straightened
    int count = 0;
    for (int c = best; c >= 0; c = this.parent[c]) {
      count++;
    }
    final int[] cells = new int[count];
    for (int c = best, i = count - 1; c >= 0; c = this.parent[c], i--) {
      cells[i] = c;
    }
    final var at = new Vector3f(from);
    final var candidate = new Vector3f();
    int i = 0;
    while (i < count - 1) {
      int j = count - 1;
      while (j > i + 1 && !clear(at, point(cells[j], candidate), 0f)) {
        j--;
      }
      out.add(point(cells[j], new Vector3f()));
      at.set(out.get(out.size() - 1));
      i = j;
    }
    if (best == goal && !blocked(to.x, to.z)) {
      out.get(out.size() - 1).set(to); // end on the rejoin point itself, not the lattice cell holding it
    }
    return true;
  }

  private boolean blocked(float x, float z) {
    for (int i = 0; i < this.blockerCount * 3; i += 3) {
      final float dx = this.blockers[i] - x;
      final float dz = this.blockers[i + 1] - z;
      final float reach = this.blockers[i + 2];
      if (dx * dx + dz * dz < reach * reach) {
        return true;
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
