package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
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
 * An avoiding agent on a raised walkway that leads to stairs steps aside for an oncoming agent on the walkway and
 * does not step off its open side (QA on PR #81, bug B1).
 *
 * <p>
 * The layout: a walkway 1.5 m wide from x = -6 to 6 with its top at {@code height} and open sides, and steps of 1/6 m
 * (0.5 m deep) down its +x end. The agent starts on the walkway's west end and is sent to (10, 0, 3), beyond the
 * stairs: its path's first leg runs the whole walkway to a waypoint on a lower step, whose floor is within two step
 * heights of the walkway's top. Another agent that does not avoid walks the walkway the other way, head-on.
 */
class NavWalkwayTest {
  private static final double DT = 1.0 / 60.0;
  /** Capsule: radius 0.3, half height 0.6, so its lower end is 0.9 below the entity origin. */
  private static final float FEET = 0.9f;
  private static final float RISE = 1f / 6f;
  /** Lateral offsets (z) of the agent and of the oncoming one: across the walkway, each agent clear of its sides. */
  private static final float[] OFFSETS = { -0.45f, -0.385f, -0.32f, -0.255f, -0.19f, -0.125f, -0.06f, 0f, 0.06f,
      0.125f, 0.19f, 0.255f, 0.32f, 0.385f, 0.45f };

  private PhysicsSystem physics;
  private Scene scene;
  private ComponentUpdateSystem components;

  private void box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
  }

  private NavGrid walkwayWithStairs(float height) {
    box(0f, -0.5f, 0f, 16f, 0.5f, 10f); // the floor, top at y = 0
    box(0f, height / 2f, 0f, 6f, height / 2f, 0.75f);
    final int steps = Math.round(height / RISE) - 1;
    for (int i = 1; i <= steps; i++) {
      final float top = height - i * RISE;
      box(6.25f + 0.5f * (i - 1), top / 2f, 0f, 0.25f, top / 2f, 0.75f);
    }
    this.scene.flush();
    return NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -8f, 14f, 4f, 8f);
  }

  private NavAgent agent(NavGrid grid, float x, float feetY, float z, boolean capsule) {
    final var e = new Entity("npc");
    e.transform().position().set(x, feetY + (capsule ? FEET + 0.01f : 0f), z);
    if (capsule) {
      e.add(new CapsuleCollider(0.3f, 0.6f));
      e.add(new CharacterController());
    }
    final var agent = e.add(new NavAgent(grid));
    this.scene.add(e);
    this.scene.flush();
    return agent;
  }

  static List<Arguments> cases() {
    final List<Arguments> out = new ArrayList<>();
    for (final float height : new float[] { 0.5f, 1f }) {
      for (final boolean capsule : new boolean[] { false, true }) {
        out.add(Arguments.of(height, capsule));
      }
    }
    return out;
  }

  @ParameterizedTest(name = "walkway {0} m, character controller {1}")
  @MethodSource("cases")
  void anAgentSteppingAsideOnAWalkwayDoesNotStepOffItsSide(float height, boolean capsule) {
    final List<String> drops = new ArrayList<>();
    int runs = 0;
    for (final float z0 : OFFSETS) {
      for (final float z1 : OFFSETS) {
        runs++;
        final String drop = run(height, capsule, z0, z1);
        if (drop != null) {
          drops.add(drop);
        }
      }
    }
    assertTrue(drops.isEmpty(), drops.size() + " of " + runs + " runs stepped off the walkway: " + drops);
  }

  /** One run; null if the agent stayed on the walkway until it reached the stairs, else where it stepped off. */
  private String run(float height, boolean capsule, float z0, float z1) {
    this.physics = new PhysicsSystem(new MessageService());
    this.scene = new Scene();
    this.components = new ComponentUpdateSystem();
    final var grid = walkwayWithStairs(height);
    final var agent = agent(grid, -5f, height, z0, capsule);
    final var oncoming = agent(grid, 4f, height, z1, capsule);
    oncoming.avoidOthers = false;
    oncoming.speed = 2f;
    agent.setDestination(new Vector3f(10f, 0f, 3f));
    oncoming.setDestination(new Vector3f(-5.5f, height, z1));
    final float foot = capsule ? FEET : 0f;
    for (int frame = 0; frame < 8 * 60 && !agent.hasArrived(); frame++) {
      this.components.update(this.scene, DT);
      if (capsule) {
        this.physics.update(this.scene, DT);
      }
      final var at = agent.entity().transform().position();
      // west of the stairs, its feet stay on the walkway's top (a capsule may brush its edge a little)
      if (at.x < 5.7f && at.y - foot < height - 0.25f) {
        return String.format("z0 %.1f z1 %.1f: frame %d at (%.2f, %.2f, %.2f)", z0, z1, frame, at.x, at.y - foot,
            at.z);
      }
    }
    return null;
  }
}
