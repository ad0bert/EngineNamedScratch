package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;
import engine.physics.PhysicsSystem;

class NavAvoidanceTest {
  private static final double DT = 1.0 / 60.0;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();

  private void box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
  }

  /** A flat 20 x 20 floor with its top at y = 0. */
  private NavGrid openGrid() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    return bake();
  }

  private NavGrid bake() {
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

  @Test
  void radiusDefaultsToTheGridsAgentRadiusOrTheCapsule() {
    final var grid = openGrid();
    final var plain = agent(grid, -5f, 0f);
    final var e = new Entity("npc");
    e.transform().position().set(5f, 0.91f, 0f);
    e.add(new CapsuleCollider(0.45f, 0.6f));
    e.add(new CharacterController());
    final var walker = e.add(new NavAgent(grid));
    this.scene.add(e);
    this.scene.flush();
    assertTrue(plain.avoidOthers, "on by default");
    this.components.update(this.scene, DT);
    assertEquals(grid.settings().agentRadius, plain.radius, 1e-6f);
    assertEquals(0.45f, walker.radius, 1e-6f);
  }

  @Test
  void twoAgentsHeadOnPassEachOther() {
    final var grid = openGrid();
    final var a = agent(grid, -5f, 0f);
    final var b = agent(grid, 5f, 0f);
    this.scene.flush();
    a.setDestination(new Vector3f(5f, 0f, 0f));
    b.setDestination(new Vector3f(-5f, 0f, 0f));
    final int maxSteps = (int) Math.ceil(2.0 * 10.0 / a.speed / DT);
    float closest = Float.MAX_VALUE;
    int steps = 0;
    while (!(a.hasArrived() && b.hasArrived()) && steps < maxSteps) {
      this.components.update(this.scene, DT);
      steps++;
      closest = Math.min(closest, flatDistance(a, b));
      assertTrue(flatDistance(a, b) >= a.radius + b.radius - 0.05f, "too close at step " + steps + ": "
          + flatDistance(a, b));
    }
    assertTrue(a.hasArrived() && b.hasArrived(), "both arrive within " + maxSteps + " steps");
    assertTrue(closest < 2f, "they did meet on the way: " + closest);
  }

  @Test
  void walksAroundAnAgentStandingOnItsPath() {
    final var grid = openGrid();
    final var standing = agent(grid, 0f, 0.25f);
    final var walker = agent(grid, -5f, 0.25f);
    this.scene.flush();
    standing.setDestination(new Vector3f(0f, 0f, 0.25f));
    walker.setDestination(new Vector3f(5f, 0f, 0.25f));
    for (int i = 0; i < 5 && !standing.hasArrived(); i++) {
      this.components.update(this.scene, DT);
    }
    assertTrue(standing.hasArrived());
    final var start = new Vector3f(standing.entity().transform().position());
    int steps = 0;
    while (!walker.hasArrived() && steps < 600) {
      this.components.update(this.scene, DT);
      steps++;
      assertTrue(flatDistance(walker, standing) >= walker.radius + standing.radius - 0.05f,
          "too close at step " + steps);
    }
    assertTrue(walker.hasArrived(), "arrived after " + steps + " steps");
    assertEquals(5f, walker.entity().transform().position().x, 0.3f);
    assertEquals(start, standing.entity().transform().position(), "the one standing stays put");
  }

  @Test
  void avoidanceNeverLeavesTheWalkableCells() {
    // a floor strip 1.4 m wide (z from -0.7 to 0.7) between two walls: the walkable cells are z from -0.5 to 0.5,
    // room for two agents of radius 0.3 side by side
    box(0f, -0.5f, 0f, 10f, 0.5f, 0.95f);
    box(0f, 1f, 0.95f, 10f, 1f, 0.25f);
    box(0f, 1f, -0.95f, 10f, 1f, 0.25f);
    final var grid = bake();
    assertTrue(grid.isWalkable(new Vector3f(0f, 0f, 0.45f)));
    assertTrue(!grid.isWalkable(new Vector3f(0f, 0f, 0.55f)), "the walls narrow it");
    final var a = agent(grid, -6f, 0.25f);
    final var b = agent(grid, 6f, 0.25f);
    this.scene.flush();
    a.setDestination(new Vector3f(6f, 0f, 0.25f));
    b.setDestination(new Vector3f(-6f, 0f, 0.25f));
    int steps = 0;
    while (!(a.hasArrived() && b.hasArrived()) && steps < 1200) {
      this.components.update(this.scene, DT);
      steps++;
      for (final var agent : List.of(a, b)) {
        final var p = agent.entity().transform().position();
        assertTrue(grid.isWalkable(p), "left the corridor at step " + steps + ": " + p);
      }
      assertTrue(flatDistance(a, b) >= a.radius + b.radius - 0.05f, "too close at step " + steps);
    }
    assertTrue(a.hasArrived() && b.hasArrived(), "both got through after " + steps + " steps");
  }

  @Test
  void withoutAvoidanceAgentsWalkThroughEachOtherAsBefore() {
    final var grid = openGrid();
    final var a = agent(grid, -5f, 0f);
    final var b = agent(grid, 5f, 0f);
    a.avoidOthers = false;
    b.avoidOthers = false;
    this.scene.flush();
    a.setDestination(new Vector3f(5f, 0f, 0f));
    b.setDestination(new Vector3f(-5f, 0f, 0f));
    float closest = Float.MAX_VALUE;
    for (int i = 0; i < 300; i++) {
      this.components.update(this.scene, DT);
      closest = Math.min(closest, flatDistance(a, b));
    }
    assertTrue(a.hasArrived() && b.hasArrived());
    assertTrue(closest < 0.1f, "straight through each other: " + closest);
  }

  /**
   * Positions recorded before avoidance existed (master at 900053b): two agents without a body and two with a
   * character controller cross each other round the wall of {@code NavigationTest}; every 100 steps.
   */
  private static final float[][][] BEFORE_AVOIDANCE = {
      { { -2.335931540f, 0f, 4.231166363f }, { 2.028048277f, 0f, 5.020881653f },
          { -0.623909354f, 0.920000076f, 6.587073326f }, { 0.480573773f, 0.920000076f, 6.607702732f } },
      { { 1.022565126f, 0f, 5.988290310f }, { -1.535578132f, 0f, 5.377184868f },
          { 2.304208755f, 0.920000076f, 4.993870735f }, { -2.268772125f, 0.920000076f, 4.891438961f } },
      { { 3.988206148f, 0f, 1.962747693f }, { -4.607894421f, 0f, 1.432455897f },
          { 4.128697872f, 0.920000017f, 3.358714581f }, { -3.642162800f, 0.920000017f, 3.369501114f } } };

  @Test
  void withAvoidanceOffPositionsAreTheSameAsBefore() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    box(0f, 1f, -2f, 0.25f, 1f, 8f); // the wall of NavigationTest's walled level
    final var grid = bake();
    final float[][] starts = { { -5f, 0f }, { 5f, 1f }, { -4f, 3f }, { 4f, 3.2f } };
    final List<NavAgent> agents = new ArrayList<>();
    for (int i = 0; i < starts.length; i++) {
      final var e = new Entity("agent" + i);
      final boolean body = i >= 2;
      e.transform().position().set(starts[i][0], body ? 0.91f : 0f, starts[i][1]);
      if (body) {
        e.add(new CapsuleCollider(0.3f, 0.6f));
        e.add(new CharacterController());
      }
      final var agent = e.add(new NavAgent(grid));
      agent.avoidOthers = false;
      agents.add(agent);
      this.scene.add(e);
    }
    this.scene.flush();
    for (int i = 0; i < starts.length; i++) {
      agents.get(i).setDestination(new Vector3f(-starts[i][0], 0f, starts[i][1]));
    }
    for (int step = 1; step <= 300; step++) {
      this.components.update(this.scene, DT);
      this.physics.update(this.scene, DT);
      if (step % 100 == 0) {
        final var expected = BEFORE_AVOIDANCE[step / 100 - 1];
        for (int i = 0; i < agents.size(); i++) {
          final var p = agents.get(i).entity().transform().position();
          final String what = "agent " + i + " at step " + step;
          assertEquals(expected[i][0], p.x, 1e-4f, what);
          assertEquals(expected[i][1], p.y, 1e-4f, what);
          assertEquals(expected[i][2], p.z, 1e-4f, what);
        }
      }
    }
  }

  @Test
  void agentsWithACharacterControllerSteerThroughIt() {
    final var grid = openGrid();
    final List<NavAgent> agents = new ArrayList<>();
    for (final float x : new float[] { -4f, 4f }) {
      final var e = new Entity("npc");
      e.transform().position().set(x, 0.91f, 0f);
      e.add(new CapsuleCollider(0.3f, 0.6f));
      e.add(new CharacterController());
      final var agent = e.add(new NavAgent(grid));
      this.scene.add(e);
      agents.add(agent);
    }
    this.scene.flush();
    agents.get(0).setDestination(new Vector3f(4f, 0f, 0f));
    agents.get(1).setDestination(new Vector3f(-4f, 0f, 0f));
    boolean steered = false;
    for (int i = 0; i < 360 && !(agents.get(0).hasArrived() && agents.get(1).hasArrived()); i++) {
      this.components.update(this.scene, DT);
      this.physics.update(this.scene, DT);
      for (final var agent : agents) {
        final var v = agent.entity().get(CharacterController.class).velocity;
        steered |= Math.abs(v.z) > 0.5f; // walked sideways: the controller got the avoiding velocity
      }
    }
    assertTrue(steered, "stepped aside through the controller");
    assertTrue(agents.get(0).hasArrived() && agents.get(1).hasArrived());
  }

  @Test
  void twoHundredAgentsStepHeadless() {
    final var grid = openGrid();
    final List<NavAgent> agents = new ArrayList<>();
    for (int i = 0; i < 200; i++) {
      final float x = -9.5f + (i % 20);
      final float z = -9f + (i / 20) * 0.9f;
      agents.add(agent(grid, x, z));
    }
    this.scene.flush();
    for (int i = 0; i < agents.size(); i++) {
      final var p = agents.get(i).entity().transform().position();
      agents.get(i).setDestination(new Vector3f(-p.x, 0f, -p.z)); // everybody through the middle
    }
    final long start = System.nanoTime();
    for (int step = 0; step < 300; step++) {
      this.components.update(this.scene, DT);
    }
    final double seconds = (System.nanoTime() - start) / 1e9;
    for (int i = 0; i < agents.size(); i++) {
      for (int j = i + 1; j < agents.size(); j++) {
        final var a = agents.get(i);
        final var b = agents.get(j);
        assertTrue(flatDistance(a, b) >= a.radius + b.radius - 0.05f, "overlap " + i + " " + j);
      }
    }
    assertTrue(seconds < 5.0, "took " + seconds + " s");
  }
}
