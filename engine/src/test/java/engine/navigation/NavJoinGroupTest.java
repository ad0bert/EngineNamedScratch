package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * An agent stuck next to its group joins it where it stands when it cannot get to the waypoint the group stands on, or
 * stands among the group on its last leg (#72, #78). The layouts are seeds of {@link NavGatheringProbeTest}: a group
 * gathering round a goal next to a wall end, which it only does with these rules (QA on PR #77: no test failed with
 * them turned off).
 */
class NavJoinGroupTest {
  @Test
  void anAgentThatCannotGetToTheWaypointItsGroupStandsOnJoinsTheGroup() {
    // seed 2: 15 agents gather about 0.7 m from the west end of a 13.5 m wall. With the rules turned off, 3 agents
    // (without a controller) go round the group, which stands on the waypoint at the wall end they head for, for the
    // whole 40 s; with a controller some never arrive as well
    for (final boolean controllers : new boolean[] { false, true }) {
      final var g = NavGatheringProbeTest.gather(controllers, 2);
      assertTrue(g.out() == 0, "seed 2, controller " + controllers + ": " + g.out()
          + " agents have not joined their group after 40 s");
      assertTrue(g.farthest() <= 3f, "seed 2, controller " + controllers + ": an agent stands " + g.farthest()
          + " m from the goal");
    }
  }

  @Test
  void anAgentStuckAmongItsGroupOnItsLastLegJoinsIt() {
    // seed 8 without a controller: 19 agents round the end of a 3.3 m wall. With the rules turned off 4 never arrive;
    // with only the last-leg rule turned off one never does: on its last leg it stands among agents of its group
    // that are further from the goal than itself
    final var g = NavGatheringProbeTest.gather(false, 8);
    assertTrue(g.out() == 0, "seed 8: " + g.out() + " agents have not joined their group after 40 s");
    assertTrue(g.farthest() <= 3f, "seed 8: an agent stands " + g.farthest() + " m from the goal");
  }
}
