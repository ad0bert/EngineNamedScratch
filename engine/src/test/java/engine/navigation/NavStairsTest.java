package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import engine.ecs.ComponentUpdateSystem;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;
import engine.physics.PhysicsSystem;

/**
 * Agents with a character controller walk down stairs from a platform and up again (#67, QA on PR #65 bug C).
 *
 * <p>
 * The layout: a platform from x = 2 to 6 and z = -2 to 2 with its top at {@code height}, and a stair of 0.5 m deep
 * steps down its south (+z) side, each {@code rise} lower than the one before; the last step down to the floor is
 * at most {@code rise}.
 */
class NavStairsTest {
  private static final double DT = 1.0 / 60.0;
  /** Capsule: radius 0.3, half height 0.6, so its lower end is 0.9 below the entity origin. */
  private static final float FEET = 0.9f;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();

  private void box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
  }

  private NavGrid platformWithStairs(float height, float rise) {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f); // the floor, top at y = 0
    box(4f, height / 2f, 0f, 2f, height / 2f, 2f);
    final int steps = (int) Math.ceil(height / rise - 1e-4f) - 1;
    for (int i = 1; i <= steps; i++) {
      final float top = height - i * rise;
      box(4f, top / 2f, 2.25f + 0.5f * (i - 1), 2f, top / 2f, 0.25f);
    }
    this.scene.flush();
    return NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
  }

  private NavAgent capsuleAgent(NavGrid grid, float x, float feetY, float z) {
    final var e = new Entity("npc");
    e.transform().position().set(x, feetY + FEET + 0.01f, z);
    e.add(new CapsuleCollider(0.3f, 0.6f));
    e.add(new CharacterController());
    final var agent = e.add(new NavAgent(grid));
    this.scene.add(e);
    this.scene.flush();
    return agent;
  }

  /** Runs the scene at 60 Hz until the agent arrives or {@code seconds} have passed; returns the time taken. */
  private double walk(NavAgent agent, Vector3f to, double seconds) {
    agent.setDestination(to);
    double t = 0;
    while (!agent.hasArrived() && t < seconds) {
      this.components.update(this.scene, DT);
      this.physics.update(this.scene, DT);
      t += DT;
    }
    final var at = agent.entity().transform().position();
    assertTrue(agent.hasArrived(), "arrived at " + to + " within " + seconds + " s: stands at " + at);
    assertEquals(to.x, at.x, 0.6f); // stopDistance from the end of the path, a cell centre
    assertEquals(to.z, at.z, 0.6f);
    assertEquals(to.y, at.y - FEET, 0.1f, "on the destination's floor");
    return t;
  }

  @Test
  void aCapsuleAgentWalksDownOneSixthMetreStairsFromAOneMetrePlatform() {
    // QA's layout: before #67 it stood at about (2.00, 0.34, 3.82) for 30 s, its feet a skin above the step, so the
    // floor beside the step looked more than a step height down and avoidance kept it on the step
    final var grid = platformWithStairs(1f, 1f / 6f);
    final var agent = capsuleAgent(grid, 2.3f, 1f, 0f);
    walk(agent, new Vector3f(1.6f, 0f, 0f), 10);
  }

  static List<Arguments> stairs() {
    final List<Arguments> out = new ArrayList<>();
    for (final float rise : new float[] { 0.1f, 1f / 6f, 0.25f, 0.3f }) {
      for (final float height : new float[] { 0.5f, 1f, 1.5f }) {
        out.add(Arguments.of(rise, height));
      }
    }
    return out;
  }

  @ParameterizedTest(name = "steps of {0} m, platform {1} m")
  @MethodSource("stairs")
  void aCapsuleAgentWalksDownAndUpTheStairs(float rise, float height) {
    final var grid = platformWithStairs(height, rise);
    final var agent = capsuleAgent(grid, 2.3f, height, 0f);
    walk(agent, new Vector3f(1.6f, 0f, 0f), 15);
    walk(agent, new Vector3f(2.6f, height, 0f), 15);
  }
}
