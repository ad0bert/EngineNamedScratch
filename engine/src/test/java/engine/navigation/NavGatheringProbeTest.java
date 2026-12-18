package engine.navigation;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import engine.ecs.ComponentUpdateSystem;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;
import engine.physics.PhysicsSystem;

/**
 * A probe, not a check (#72 criterion 5, #78 criterion 5): groups of 4 to 20 agents gather round one goal next to a
 * randomly placed and sized wall on a flat floor, 150 seeds of 40 s each, with and without a
 * {@link CharacterController}; prints the seeds whose group has not all arrived and those with an agent more than
 * 4.5 m from the goal at the end (a queue down the path). It uses only the public API, so it also runs against older
 * versions of {@code engine.navigation}. Run it by hand:
 *
 * <pre>
 * mvn -q -pl engine test -Dtest=NavGatheringProbeTest \
 *     -Djunit.jupiter.conditions.deactivate=org.junit.*DisabledCondition
 * </pre>
 */
@Disabled("a probe that prints numbers, run by hand (see the class description)")
class NavGatheringProbeTest {
  private static final double DT = 1.0 / 60.0;
  /** Height of a capsule's origin above the floor when it stands on it (half height + radius + a little). */
  private static final float STANDING = 0.6f + 0.3f + 0.01f;
  private static final int SEEDS = 150;
  private static final int STEPS = 40 * 60;

  /** One seed's group after 40 s: how many have not arrived, and the largest distance of an agent from the goal. */
  record Gathering(int out, float farthest) {
  }

  /**
   * Seed {@code seed}: a 40 x 40 floor with one wall 2 m high, 0.5 m thick and 2 to 14 m long along x or z somewhere
   * near the middle; the goal is a walkable point within 1.5 m of a wall end; 4 to 20 agents start 5 to 9 m from it.
   * Runs until all have arrived or 40 s have passed.
   */
  static Gathering gather(boolean controllers, long seed) {
    // scrambled: the first numbers of new Random(seed) are much the same for seeds next to each other
    final var rnd = new Random(seed * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L);
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    final var components = new ComponentUpdateSystem();
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(20f, 0.5f, 20f));
    scene.add(floor);
    final float length = 2f + rnd.nextFloat() * 12f;
    final boolean alongX = rnd.nextBoolean();
    final float cx = (rnd.nextFloat() - 0.5f) * 8f;
    final float cz = (rnd.nextFloat() - 0.5f) * 8f;
    final var wall = new Entity("wall");
    wall.transform().position().set(cx, 1f, cz);
    wall.add(alongX ? new BoxCollider(length * 0.5f, 1f, 0.25f) : new BoxCollider(0.25f, 1f, length * 0.5f));
    scene.add(wall);
    scene.flush();
    final var grid = NavGrid.bake(physics, scene, new NavGrid.Settings(), -20f, -2f, -20f, 20f, 6f, 20f);
    final float end = (rnd.nextBoolean() ? 1f : -1f) * length * 0.5f;
    final var goal = new Vector3f();
    do {
      final float ex = alongX ? cx + end : cx;
      final float ez = alongX ? cz : cz + end;
      goal.set(ex + (rnd.nextFloat() - 0.5f) * 3f, 0f, ez + (rnd.nextFloat() - 0.5f) * 3f);
    } while (!grid.isWalkable(goal));
    final int n = 4 + rnd.nextInt(17);
    final List<NavAgent> group = new ArrayList<>();
    final var p = new Vector3f();
    for (int i = 0; i < n; i++) {
      do {
        final double angle = rnd.nextDouble() * Math.PI * 2.0;
        final float distance = 5f + rnd.nextFloat() * 4f;
        p.set(goal.x + distance * (float) Math.cos(angle), 0f, goal.z + distance * (float) Math.sin(angle));
      } while (!grid.isWalkable(p) || tooClose(group, p));
      final var e = new Entity("agent");
      final NavAgent a;
      if (controllers) {
        e.transform().position().set(p.x, STANDING, p.z);
        e.add(new CapsuleCollider(0.3f, 0.6f));
        e.add(new CharacterController());
        a = e.add(new NavAgent(grid));
      } else {
        e.transform().position().set(p.x, 0f, p.z);
        a = e.add(new NavAgent(grid));
        a.radius = 0.3f;
      }
      scene.add(e);
      group.add(a);
    }
    scene.flush();
    group.forEach(a -> a.setDestination(goal));
    for (int s = 0; s < STEPS && !group.stream().allMatch(NavAgent::hasArrived); s++) {
      components.update(scene, DT);
      if (controllers) {
        physics.update(scene, DT);
      }
    }
    float farthest = 0f;
    for (final var a : group) {
      final var q = a.entity().transform().position();
      farthest = Math.max(farthest, (float) Math.hypot(q.x - goal.x, q.z - goal.z));
    }
    return new Gathering((int) group.stream().filter(a -> !a.hasArrived()).count(), farthest);
  }

  /** True if an agent of {@code group} stands within 0.7 m of {@code p} (two radii and a little). */
  private static boolean tooClose(List<NavAgent> group, Vector3f p) {
    for (final var a : group) {
      final var q = a.entity().transform().position();
      if (Math.hypot(q.x - p.x, q.z - p.z) < 0.7) {
        return true;
      }
    }
    return false;
  }

  @Test
  void groupsGatheringNextToARandomWall() {
    for (final boolean controllers : new boolean[] { false, true }) {
      final List<String> failed = new ArrayList<>();
      final List<String> far = new ArrayList<>();
      for (long seed = 1; seed <= SEEDS; seed++) {
        final var g = gather(controllers, seed);
        if (g.out() > 0) {
          failed.add(seed + " (" + g.out() + " out)");
        }
        if (g.farthest() > 4.5f) {
          far.add(seed + String.format(" (%.2f m)", g.farthest()));
        }
      }
      System.out.println("gathering probe, controller " + controllers + ": " + failed.size() + " of " + SEEDS
          + " groups not all arrived in 40 s: " + failed);
      System.out.println("gathering probe, controller " + controllers + ": " + far.size() + " of " + SEEDS
          + " groups with an agent more than 4.5 m from the goal: " + far);
    }
  }
}
