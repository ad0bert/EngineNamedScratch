package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.PhysicsSystem;

/**
 * Seeded fuzz: on multi-storey levels with stairs, bumps and random blocks, {@link NavGrid#isReachable} is true
 * exactly when {@link NavGrid#findPath} finds a path, in both directions.
 */
class NavReachableFuzzTest {
  private static final long SEED = 47L;
  private static final int LEVELS = 20;
  private static final int ROUNDS = 4;
  private static final int PAIRS = 250; // 20 x 4 x 250 = 20,000 pairs, each asked both ways
  private static final float SIZE = 12f;

  private static void box(Scene scene, float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    scene.add(e);
  }

  private static float range(Random rnd, float lo, float hi) {
    return lo + rnd.nextFloat() * (hi - lo);
  }

  /**
   * A level over x, z in [0, 12]: ground tiles with holes, decks at random heights, stairs going up from the ground
   * or a deck with random rises near the step height, and low bumps whose edges are just about a step high. Returns
   * the heights that have floors, for picking query points.
   */
  private static List<Float> level(Scene scene, Random rnd) {
    final List<Float> heights = new ArrayList<>();
    heights.add(0f);
    for (float x = 1f; x < SIZE; x += 2f) {
      for (float z = 1f; z < SIZE; z += 2f) {
        if (rnd.nextFloat() > 0.12f) {
          box(scene, x, -0.5f, z, 1f, 0.5f, 1f);
        }
      }
    }
    final int decks = 2 + rnd.nextInt(3);
    for (int i = 0; i < decks; i++) {
      final float h = range(rnd, 2.3f, 11.4f);
      box(scene, range(rnd, 2f, 10f), h - 0.1f, range(rnd, 2f, 10f), range(rnd, 1f, 3f), 0.1f, range(rnd, 1f, 3f));
      heights.add(h);
    }
    final int stairs = 2 + rnd.nextInt(3);
    for (int i = 0; i < stairs; i++) {
      final float base = heights.get(rnd.nextInt(heights.size()));
      final boolean alongX = rnd.nextBoolean();
      final float dir = rnd.nextBoolean() ? 1f : -1f;
      final float width = range(rnd, 0.4f, 1.5f);
      float x = range(rnd, 1f, 11f);
      float z = range(rnd, 1f, 11f);
      float top = base;
      final int steps = 4 + rnd.nextInt(10);
      for (int s = 0; s < steps; s++) {
        top += range(rnd, 0.2f, 0.36f);
        box(scene, x, top - 0.1f, z, alongX ? 0.25f : width, 0.1f, alongX ? width : 0.25f);
        if (alongX) {
          x += 0.5f * dir;
        } else {
          z += 0.5f * dir;
        }
      }
      heights.add(top);
    }
    final int bumps = 10 + rnd.nextInt(20);
    for (int i = 0; i < bumps; i++) {
      final float base = heights.get(rnd.nextInt(heights.size()));
      final float h = range(rnd, 0.15f, 0.55f);
      box(scene, range(rnd, 0.5f, 11.5f), base + h - 0.1f, range(rnd, 0.5f, 11.5f), range(rnd, 0.2f, 1f), 0.1f,
          range(rnd, 0.2f, 1f));
    }
    scene.flush();
    return heights;
  }

  private static Vector3f point(Random rnd, List<Float> heights) {
    final float y = heights.get(rnd.nextInt(heights.size())) + range(rnd, -0.4f, 0.6f);
    return new Vector3f(range(rnd, -0.5f, SIZE + 0.5f), y, range(rnd, -0.5f, SIZE + 0.5f));
  }

  private static void blockSome(NavGrid grid, Random rnd, List<Float> heights) {
    final int count = 1 + rnd.nextInt(6);
    for (int i = 0; i < count; i++) {
      final boolean value = rnd.nextFloat() < 0.8f;
      if (rnd.nextBoolean()) {
        grid.setBlocked(point(rnd, heights), value);
      } else {
        final float x = range(rnd, 0f, SIZE);
        final float z = range(rnd, 0f, SIZE);
        grid.setBlocked(x, z, x + range(rnd, 0f, 2f), z + range(rnd, 0f, 2f), value);
      }
    }
  }

  @Test
  void isReachableAgreesWithFindPathBothWays() {
    final var rnd = new Random(SEED);
    final long t0 = System.nanoTime();
    int checked = 0;
    int reachable = 0;
    for (int l = 0; l < LEVELS; l++) {
      final var physics = new PhysicsSystem(new MessageService());
      final var scene = new Scene();
      final var heights = level(scene, rnd);
      final var grid = NavGrid.bake(physics, scene, new NavGrid.Settings(), 0f, -2f, 0f, SIZE, 14f, SIZE);
      for (int r = 0; r < ROUNDS; r++) {
        blockSome(grid, rnd, heights);
        for (int q = 0; q < PAIRS; q++) {
          final var a = point(rnd, heights);
          final var b = point(rnd, heights);
          final String where = "level " + l + ", round " + r + ", pair " + q + ": a = " + a + ", b = " + b;
          final boolean ab = grid.isReachable(a, b);
          assertEquals(ab, !grid.findPath(a, b).isEmpty(), "a to b, " + where);
          final boolean ba = grid.isReachable(b, a);
          assertEquals(ba, !grid.findPath(b, a).isEmpty(), "b to a, " + where);
          assertEquals(ab, ba, "the links work both ways, " + where);
          checked++;
          if (ab) {
            reachable++;
          }
        }
      }
    }
    final double seconds = (System.nanoTime() - t0) / 1e9;
    assertEquals(LEVELS * ROUNDS * PAIRS, checked);
    assertTrue(reachable > checked / 10, "enough reachable pairs to mean something: " + reachable);
    assertTrue(seconds < 5.0, "took " + seconds + " s");
  }
}
