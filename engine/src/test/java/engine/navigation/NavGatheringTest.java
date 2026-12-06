package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.ComponentUpdateSystem;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.PhysicsSystem;

/** Agents sent to the same destination gather round it and stop (#26). */
class NavGatheringTest {
  private static final double DT = 1.0 / 60.0;
  private static final float TOLERANCE = 0.05f;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();

  /** A flat 20 x 20 floor with its top at y = 0; goals are cell centres, where paths end. */
  private NavGrid openGrid() {
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(10f, 0.5f, 10f));
    this.scene.add(floor);
    this.scene.flush();
    return NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
  }

  private NavAgent agent(NavGrid grid, float x, float z) {
    final var e = new Entity("agent");
    e.transform().position().set(x, 0f, z);
    final var a = e.add(new NavAgent(grid));
    this.scene.add(e);
    return a;
  }

  private static float flatDistance(NavAgent a, NavAgent b) {
    final var p = a.entity().transform().position();
    final var q = b.entity().transform().position();
    return (float) Math.hypot(p.x - q.x, p.z - q.z);
  }

  private static float flatDistance(NavAgent a, Vector3f goal) {
    final var p = a.entity().transform().position();
    return (float) Math.hypot(p.x - goal.x, p.z - goal.z);
  }

  private static void assertApart(List<NavAgent> agents, int step) {
    for (int i = 0; i < agents.size(); i++) {
      for (int j = i + 1; j < agents.size(); j++) {
        final var a = agents.get(i);
        final var b = agents.get(j);
        final float d = flatDistance(a, b);
        assertTrue(d >= a.radius + b.radius - TOLERANCE, "agents " + i + " and " + j + " overlap at step " + step
            + ": " + d);
      }
    }
  }

  /** Two agents 5 m apart sent to {@code goal}; both must arrive within 3x the farther one's walking time. */
  private void twoAgentsGatherAt(Vector3f goal) {
    final var grid = openGrid();
    final var a = agent(grid, -2.5f, 0f);
    final var b = agent(grid, 2.5f, 0f);
    this.scene.flush();
    a.setDestination(goal);
    b.setDestination(goal);
    final float farther = Math.max(flatDistance(a, goal), flatDistance(b, goal));
    final int maxSteps = (int) Math.ceil(3.0 * farther / a.speed / DT);
    int steps = 0;
    while (!(a.hasArrived() && b.hasArrived()) && steps < maxSteps) {
      this.components.update(this.scene, DT);
      steps++;
      assertApart(List.of(a, b), steps);
    }
    assertTrue(a.hasArrived() && b.hasArrived(), "both arrive within " + maxSteps + " steps");
    assertFalse(a.hasDestination() || b.hasDestination(), "neither keeps a destination");
  }

  @Test
  void twoAgentsArriveAtTheirSharedMidpoint() {
    twoAgentsGatherAt(new Vector3f(0.25f, 0f, 0.25f)); // head-on: the worst case
  }

  @Test
  void twoAgentsArriveAtASharedPointToTheSide() {
    twoAgentsGatherAt(new Vector3f(1.25f, 0f, 3.25f));
  }

  @Test
  void sixAgentsGatherRoundTheGoal() {
    final var grid = openGrid();
    final var goal = new Vector3f(0.75f, 0f, -0.25f);
    final List<NavAgent> agents = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      final double angle = Math.PI * 2.0 * i / 6.0 + 0.3;
      agents.add(agent(grid, goal.x + 6f * (float) Math.cos(angle), goal.z + 6f * (float) Math.sin(angle)));
    }
    this.scene.flush();
    agents.forEach(a -> a.setDestination(goal));
    final List<NavAgent> arrived = new ArrayList<>();
    final int steps = (int) Math.round(30.0 / DT);
    for (int step = 1; step <= steps && arrived.size() < agents.size(); step++) {
      this.components.update(this.scene, DT);
      assertApart(agents, step);
      final List<NavAgent> now = new ArrayList<>();
      for (final var a : agents) {
        if (a.hasArrived() && !arrived.contains(a)) {
          now.add(a);
        }
      }
      // at the goal or next to one that arrived before it (earlier in the same step counts: updates are in turn)
      arrived.addAll(now);
      for (final var a : now) {
        boolean placed = flatDistance(a, goal) <= a.stopDistance + TOLERANCE;
        final var where = new StringBuilder().append(flatDistance(a, goal));
        for (final var b : arrived) {
          if (b != a) {
            placed |= flatDistance(a, b) <= a.radius + b.radius + a.stopDistance + TOLERANCE;
            where.append(", ").append(flatDistance(a, b));
          }
        }
        assertTrue(placed, "agent " + agents.indexOf(a) + " stopped away from the group at step " + step + ": "
            + where);
      }
    }
    assertEquals(agents.size(), arrived.size(), "all arrive within 30 s");
    for (final var a : agents) {
      assertFalse(a.hasDestination());
    }
  }

  @Test
  void anAgentStoppingShortOfAnOccupiedGoalDoesNotPlanAgain() {
    final var grid = openGrid();
    final var goal = new Vector3f(0.25f, 0f, 0.25f);
    final var first = agent(grid, 0.25f, 0.25f);
    final var second = agent(grid, -5f, 0.35f);
    this.scene.flush();
    first.setDestination(goal);
    this.components.update(this.scene, DT);
    assertTrue(first.hasArrived(), "the first stands on the goal");
    second.setDestination(goal);
    int steps = 0;
    while (!second.hasArrived() && steps < 600) {
      this.components.update(this.scene, DT);
      steps++;
    }
    assertTrue(second.hasArrived(), "stopped next to the first after " + steps + " steps");
    assertTrue(flatDistance(second, goal) > second.stopDistance, "short of the goal");
    final var path = second.path();
    final List<Vector3f> before = new ArrayList<>();
    path.forEach(p -> before.add(new Vector3f(p)));
    final var where = new Vector3f(second.entity().transform().position());
    for (int i = 0; i < 300; i++) {
      this.components.update(this.scene, DT);
    }
    assertTrue(path == second.path(), "the same path list");
    assertEquals(before, second.path(), "no new plan");
    assertEquals(where, second.entity().transform().position(), "stays put");
    assertTrue(second.hasArrived() && !second.hasDestination());
  }

  @Test
  void anAgentArrivedAtAnotherSpotDoesNotStopOthers() {
    final var grid = openGrid();
    final var other = agent(grid, 0.25f, 0.25f);
    final var walker = agent(grid, -3f, 0.25f);
    this.scene.flush();
    other.setDestination(new Vector3f(0.25f, 0f, 0.25f));
    this.components.update(this.scene, DT);
    assertTrue(other.hasArrived());
    final var goal = new Vector3f(1.25f, 0f, 0.25f); // just behind the one standing, which arrived somewhere else
    walker.setDestination(goal);
    int steps = 0;
    while (!walker.hasArrived() && steps < 600) {
      this.components.update(this.scene, DT);
      steps++;
    }
    assertTrue(walker.hasArrived());
    assertTrue(flatDistance(walker, goal) <= walker.stopDistance + 1e-4f, "went round it to the goal");
  }

  @Test
  void withoutAvoidanceBothStandOnTheGoalAsBefore() {
    final var grid = openGrid();
    final var goal = new Vector3f(0.25f, 0f, 0.25f);
    final var a = agent(grid, -2.5f, 0f);
    final var b = agent(grid, 2.5f, 0f);
    a.avoidOthers = false;
    b.avoidOthers = false;
    this.scene.flush();
    a.setDestination(goal);
    b.setDestination(goal);
    for (int i = 0; i < 120; i++) {
      this.components.update(this.scene, DT);
    }
    assertTrue(a.hasArrived() && b.hasArrived());
    assertTrue(flatDistance(a, goal) <= a.stopDistance + 1e-4f);
    assertTrue(flatDistance(b, goal) <= b.stopDistance + 1e-4f);
  }
}
