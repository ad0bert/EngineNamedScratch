package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Capsule agents sent to spots packed 0.8 m apart across a narrow walkway with stairs at both ends reach their spots
 * (#84). The layout is {@link NavPackedSpotsProbeTest}'s walkway: a wall across the floor, a walkway 1.2 m wide and 1 m
 * high over it with stairs of 1/6 m steps down both ends, ten agents crossing each way.
 */
class NavPackedSpotsTest {
  @Test
  void capsuleAgentsReachSpotsPackedAcrossANarrowWalkway() {
    // seed 14: on v0.15.0 one agent stands 0.37 m from its spot after 90 s, more than stopDistance, and plans 148
    // times: its neighbours stopped on the centres of their spots' cells, up to 0.35 m off their spots, in the way
    final var run = new NavPackedSpotsProbeTest.Run(NavPackedSpotsProbeTest.Layout.WALKWAY, true, 14);
    run.go(NavPackedSpotsProbeTest.STEPS);
    final List<String> bad = new ArrayList<>();
    for (int i = 0; i < run.agents.size(); i++) {
      final var a = run.agents.get(i);
      final var p = a.entity().transform().position();
      final var spot = run.spots.get(i);
      final double off = Math.hypot(p.x - spot.x, p.z - spot.z);
      if (off > 1.0 || a.plans > 40) {
        bad.add(String.format("agent %d at (%.2f, %.2f) %.2f m from its spot, %d plans", i, p.x, p.z, off, a.plans));
      }
    }
    assertTrue(bad.isEmpty(), "after 90 s: " + bad);
  }
}
