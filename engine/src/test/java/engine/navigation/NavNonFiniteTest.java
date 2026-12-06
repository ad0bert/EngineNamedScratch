package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import engine.ecs.ComponentUpdateSystem;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.PhysicsSystem;

/** Infinite, NaN and far-away positions get the "nothing found" answer at once instead of hanging. */
class NavNonFiniteTest {
  private static final double DT = 1.0 / 60.0;
  private static final Duration AT_ONCE = Duration.ofSeconds(1);
  private static final float[] BAD = { Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN, 1e30f, -1e30f };

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();

  /** A 16 x 16 m floor, one storey. */
  private NavGrid grid() {
    final var e = new Entity("floor");
    e.transform().position().set(0f, -0.5f, 0f);
    e.add(new BoxCollider(8f, 0.5f, 8f));
    this.scene.add(e);
    this.scene.flush();
    return NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -8f, -2f, -8f, 8f, 4f, 8f);
  }

  /** A valid point with one coordinate (0 = x, 1 = y, 2 = z) replaced by {@code value}. */
  private static List<Vector3f> badPoints() {
    final List<Vector3f> out = new ArrayList<>();
    for (final float value : BAD) {
      for (int axis = 0; axis < 3; axis++) {
        out.add(new Vector3f(2f, 0f, 2f).setComponent(axis, value));
      }
    }
    return out;
  }

  private static void atOnce(String what, Executable call) {
    assertTimeoutPreemptively(AT_ONCE, call, what);
  }

  @Test
  void findPathAndIsReachableAreEmptyAndFalse() {
    final var grid = grid();
    final var good = new Vector3f(-6f, 0f, -6f);
    assertFalse(grid.findPath(good, new Vector3f(6f, 0f, 6f)).isEmpty(), "the grid has floor");
    for (final var bad : badPoints()) {
      atOnce("findPath to " + bad, () -> assertTrue(grid.findPath(good, bad).isEmpty(), "to " + bad));
      atOnce("findPath from " + bad, () -> assertTrue(grid.findPath(bad, good).isEmpty(), "from " + bad));
      atOnce("isReachable to " + bad, () -> assertFalse(grid.isReachable(good, bad), "to " + bad));
      atOnce("isReachable from " + bad, () -> assertFalse(grid.isReachable(bad, good), "from " + bad));
    }
  }

  @Test
  void isWalkableAndFloorHeightSayThereIsNoFloor() {
    final var grid = grid();
    assertTrue(grid.isWalkable(new Vector3f(2f, 0f, 2f)));
    for (final var bad : badPoints()) {
      atOnce("isWalkable " + bad, () -> assertFalse(grid.isWalkable(bad), bad.toString()));
      atOnce("floorHeight " + bad, () -> assertTrue(Float.isNaN(grid.floorHeight(bad)), bad.toString()));
    }
  }

  @Test
  void setBlockedAtABadPointChangesNothing() {
    final var grid = grid();
    final int walkable = grid.walkableCount();
    for (final var bad : badPoints()) {
      atOnce("block " + bad, () -> assertFalse(grid.setBlocked(bad, true), bad.toString()));
      assertEquals(walkable, grid.walkableCount(), "after blocking " + bad);
      atOnce("free " + bad, () -> assertFalse(grid.setBlocked(bad, false), bad.toString()));
      assertEquals(walkable, grid.walkableCount(), "after freeing " + bad);
    }
  }

  @Test
  void nearestWalkableOfABadPointIsNull() {
    final var grid = grid();
    for (final var bad : badPoints()) {
      atOnce("nearestWalkable " + bad, () -> assertNull(grid.nearestWalkable(bad, 1f), bad.toString()));
    }
  }

  @Test
  void aHugeSearchRadiusIsClampedToTheGrid() {
    final var grid = grid();
    final float diagonal = (float) Math.hypot(16f, 16f);
    for (final var p : List.of(new Vector3f(2f, 0f, 2f), new Vector3f(-7.9f, 0f, 7.9f), new Vector3f(0f, 3f, 0f))) {
      final var expected = grid.nearestWalkable(p, diagonal);
      assertNotNull(expected);
      atOnce("MAX_VALUE", () -> assertEquals(expected, grid.nearestWalkable(p, Float.MAX_VALUE)));
      atOnce("infinity", () -> assertEquals(expected, grid.nearestWalkable(p, Float.POSITIVE_INFINITY)));
      // NaN: only the own cell is looked at (its floor here)
      atOnce("NaN", () -> assertEquals(expected, grid.nearestWalkable(p, Float.NaN)));
    }

    // a hole in the middle: the nearest floor is found from far inside it with an infinite radius
    grid.setBlocked(-6f, -6f, 6f, 6f, true);
    final var centre = new Vector3f(0f, 0f, 0f);
    final var expected = grid.nearestWalkable(centre, diagonal);
    assertNotNull(expected);
    atOnce("infinity, hole", () -> assertEquals(expected, grid.nearestWalkable(centre, Float.POSITIVE_INFINITY)));
    atOnce("NaN, hole", () -> assertNull(grid.nearestWalkable(centre, Float.NaN)));
  }

  @Test
  void aFarPointBesideTheGridIsFoundWithAHugeRadiusOnlyIfTheGridIsNear() {
    final var grid = grid();
    atOnce("just outside", () -> assertNotNull(grid.nearestWalkable(new Vector3f(9f, 0f, 0f), Float.MAX_VALUE)));
    atOnce("far away", () -> assertNull(grid.nearestWalkable(new Vector3f(1e6f, 0f, 0f), Float.MAX_VALUE)));
  }

  @Test
  void theBlockedRectangleWithInfiniteBoundsCoversTheGridSide() {
    final var grid = grid();
    final int walkable = grid.walkableCount();
    final float inf = Float.POSITIVE_INFINITY;

    atOnce("all", () -> grid.setBlocked(-inf, -inf, inf, inf, true));
    assertEquals(0, grid.walkableCount());
    atOnce("free all", () -> grid.setBlocked(-inf, -inf, inf, inf, false));
    assertEquals(walkable, grid.walkableCount());

    // the half x >= 0 (16 cells of 0.5 m out of 32 per row)
    atOnce("half", () -> grid.setBlocked(0f, -inf, inf, inf, true));
    assertEquals(walkable / 2, grid.walkableCount());
    assertFalse(grid.isWalkable(new Vector3f(7.9f, 0f, 7.9f)));
    assertTrue(grid.isWalkable(new Vector3f(-7.9f, 0f, 7.9f)));
    atOnce("free half", () -> grid.setBlocked(0f, -inf, inf, inf, false));
    assertEquals(walkable, grid.walkableCount());

    for (final float nan : new float[] { Float.NaN }) {
      atOnce("NaN x0", () -> grid.setBlocked(nan, -inf, inf, inf, true));
      atOnce("NaN z0", () -> grid.setBlocked(-inf, nan, inf, inf, true));
      atOnce("NaN x1", () -> grid.setBlocked(-inf, -inf, nan, inf, true));
      atOnce("NaN z1", () -> grid.setBlocked(-inf, -inf, inf, nan, true));
      assertEquals(walkable, grid.walkableCount(), "a NaN bound changes nothing");
    }
    atOnce("1e30", () -> grid.setBlocked(-1e30f, -1e30f, 1e30f, 1e30f, true));
    assertEquals(0, grid.walkableCount());
  }

  /** An unreachable goal leaves the agent standing with {@link NavAgent#isPathBlocked()} true. */
  @Test
  void anAgentSentToABadPointStandsWithItsPathBlocked() {
    final var grid = grid();
    final var e = new Entity("npc");
    final var agent = e.add(new NavAgent(grid));
    agent.repathInterval = 0.1f; // keeps planning against the bad target
    e.transform().position().set(-2f, 0f, -2f);
    this.scene.add(e);
    this.scene.flush();
    for (final var bad : badPoints()) {
      agent.setDestination(bad);
      atOnce("60 steps to " + bad, () -> {
        for (int i = 0; i < 60; i++) {
          this.components.update(this.scene, DT);
        }
      });
      final var p = e.transform().position();
      assertTrue(Float.isFinite(p.x) && Float.isFinite(p.y) && Float.isFinite(p.z), "finite at " + p);
      assertTrue(grid.isWalkable(p), "on the grid at " + p);
      assertEquals(-2f, p.x, 1e-6f);
      assertEquals(-2f, p.z, 1e-6f);
      assertTrue(agent.hasDestination());
      assertTrue(agent.isPathBlocked(), "blocked for " + bad);
    }
  }
}
