package engine.navigation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@link NavAgent}s of one {@link NavGrid}, bucketed by square XZ cells so an agent finds its neighbours without
 * looking at every other agent. Agents put themselves in on each update; one that has not been updated for a whole
 * round of updates (removed from the scene, disabled) is dropped when a query comes across it.
 */
final class AgentIndex {
  /** Side of a bucket in metres. */
  static final float BUCKET = 2f;

  private final Map<Long, List<NavAgent>> buckets = new HashMap<>();
  /** The largest {@link NavAgent#radius} of an agent put in so far (never shrinks), for the reach of queries. */
  private float maxRadius;
  /** Counts rounds of agent updates: it goes up when an agent is updated a second time in the current round. */
  private int round;

  /** Records that {@code agent} was updated and stands at (x, z). */
  void track(NavAgent agent, float x, float z) {
    if (agent.indexRound == this.round) {
      this.round++;
    }
    agent.indexRound = this.round;
    if (agent.radius > this.maxRadius) {
      this.maxRadius = agent.radius;
    }
    final long key = key(cell(x), cell(z));
    if (agent.indexed && agent.indexKey == key) {
      return;
    }
    if (agent.indexed) {
      remove(agent);
    }
    this.buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(agent);
    agent.indexKey = key;
    agent.indexed = true;
  }

  /** The largest radius of the agents put in so far. */
  float maxRadius() {
    return this.maxRadius;
  }

  /**
   * Adds to {@code out} the live agents other than {@code self} whose buckets touch the square of half side
   * {@code range} around (x, z); the caller checks the real distances.
   */
  void near(NavAgent self, float x, float z, float range, List<NavAgent> out) {
    final float r = range + BUCKET * 0.25f; // agents are bucketed where they were at their last update
    final int x0 = cell(x - r);
    final int x1 = cell(x + r);
    final int z0 = cell(z - r);
    final int z1 = cell(z + r);
    for (int cz = z0; cz <= z1; cz++) {
      for (int cx = x0; cx <= x1; cx++) {
        final var list = this.buckets.get(key(cx, cz));
        if (list == null) {
          continue;
        }
        for (int i = list.size() - 1; i >= 0; i--) {
          final var other = list.get(i);
          if (this.round - other.indexRound > 1) { // not updated last round: gone
            list.set(i, list.get(list.size() - 1));
            list.remove(list.size() - 1);
            other.indexed = false;
          } else if (other != self) {
            out.add(other);
          }
        }
      }
    }
  }

  private void remove(NavAgent agent) {
    final var list = this.buckets.get(agent.indexKey);
    if (list != null) {
      list.remove(agent);
    }
    agent.indexed = false;
  }

  private static int cell(float v) {
    return (int) Math.floor(v / BUCKET);
  }

  private static long key(int cx, int cz) {
    // an odd multiplier keeps keys unique and spreads them over Long.hashCode
    return ((long) cx << 32 | cz & 0xffffffffL) * 0x9E3779B97F4A7C15L;
  }
}
