package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.ComponentUpdateSystem;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.PhysicsSystem;

/** Connected regions: unreachable goals are answered without an A* search. */
class NavRegionsTest {
  private static final double DT = 1.0 / 60.0;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();

  private Entity box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
    return e;
  }

  private NavGrid bake() {
    this.scene.flush();
    return NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
  }

  private static Vector3f v(float x, float y, float z) {
    return new Vector3f(x, y, z);
  }

  /** findPath returns empty and did not search (the hook is reset by the call, so it was really called). */
  private static void assertNoWayWithoutSearch(NavGrid grid, Vector3f from, Vector3f to) {
    grid.lastExpanded = -1;
    assertTrue(grid.findPath(from, to).isEmpty(), "no way from " + from + " to " + to);
    assertEquals(0, grid.lastExpanded, "nodes expanded");
  }

  private static List<Vector3f> assertWay(NavGrid grid, Vector3f from, Vector3f to) {
    final var path = grid.findPath(from, to);
    assertFalse(path.isEmpty(), "a way from " + from + " to " + to);
    assertEquals(from.x, path.get(0).x, 0.5f);
    assertEquals(to.x, path.get(path.size() - 1).x, 0.5f);
    assertEquals(to.z, path.get(path.size() - 1).z, 0.5f);
    return path;
  }

  @Test
  void aWalledOffGoalIsAnsweredWithoutSearchingAndLabelledOnce() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    box(0f, 1f, 0f, 0.25f, 1f, 10f); // a wall across the whole floor
    final var grid = bake();
    final var a = v(-5f, 0f, 0f);
    final var b = v(5f, 0f, 0f);
    assertEquals(0, grid.relabelCount, "labelled lazily");
    for (int i = 0; i < 1000; i++) {
      assertNoWayWithoutSearch(grid, a, b);
    }
    assertEquals(1, grid.relabelCount);

    // a reachable pair does search (the hook counts)
    assertWay(grid, v(-5f, 0f, -5f), v(-5f, 0f, 5f));
    assertTrue(grid.lastExpanded > 0);
    assertEquals(1, grid.relabelCount);
  }

  @Test
  void closingAndOpeningACorridorChangesTheAnswer() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    box(0f, 1f, -2f, 0.25f, 1f, 8f); // a wall from z = -10 to 6; the corridor round it is at z > 6
    final var grid = bake();
    final var a = v(-5f, 0f, 0f);
    final var b = v(5f, 0f, 0f);
    assertWay(grid, a, b);
    assertTrue(grid.isReachable(a, b));

    grid.setBlocked(-1f, 6f, 1f, 10f, true);
    assertNoWayWithoutSearch(grid, a, b);
    assertFalse(grid.isReachable(a, b));
    assertNoWayWithoutSearch(grid, b, a);

    grid.setBlocked(-1f, 6f, 1f, 10f, false);
    assertTrue(grid.isReachable(a, b));
    assertTrue(assertWay(grid, a, b).stream().anyMatch(p -> p.z > 6f));
  }

  @Test
  void blockingAOneCellDoorwayChangesTheAnswer() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    // a wall along x = 0 with a 1.1 m gap from z = -0.3 to 0.8: one row of cells (centres at z = 0.25) fits the agent
    box(0f, 1f, -5.15f, 0.3f, 1f, 4.85f);
    box(0f, 1f, 5.4f, 0.3f, 1f, 4.6f);
    final var grid = bake();
    final var door = v(0.1f, 0f, 0.25f);
    assertTrue(grid.isWalkable(door));
    assertFalse(grid.isWalkable(v(0.1f, 0f, -0.25f)));
    assertFalse(grid.isWalkable(v(0.1f, 0f, 0.75f)));
    final var a = v(-5f, 0f, 0f);
    final var b = v(5f, 0f, 0f);
    assertWay(grid, a, b);

    assertTrue(grid.setBlocked(door, true));
    assertNoWayWithoutSearch(grid, a, b);
    assertFalse(grid.isReachable(a, b));

    assertTrue(grid.setBlocked(door, false));
    assertWay(grid, a, b);
    assertTrue(grid.isReachable(a, b));
  }

  @Test
  void rebakingAddsAndRemovesTheLinkBetweenTwoAreas() {
    box(-5f, -0.5f, 0f, 4f, 0.5f, 10f);
    box(5f, -0.5f, 0f, 4f, 0.5f, 10f); // a 2 m gap between x = -1 and 1
    final var grid = bake();
    final var a = v(-5f, 0f, 0f);
    final var b = v(5f, 0f, 0f);
    assertNoWayWithoutSearch(grid, a, b);

    final var bridge = box(0f, -0.5f, 0f, 1.5f, 0.5f, 2f);
    this.scene.flush();
    grid.rebake(this.physics, this.scene, -2f, -3f, 2f, 3f);
    assertWay(grid, a, b);
    assertTrue(grid.isReachable(a, b));

    this.scene.remove(bridge);
    this.scene.flush();
    grid.rebake(this.physics, this.scene, -2f, -3f, 2f, 3f);
    assertNoWayWithoutSearch(grid, a, b);
    assertFalse(grid.isReachable(a, b));
  }

  @Test
  void regionsArePerFloorNotPerCell() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    box(3f, 3f, 0f, 7f, 0.1f, 1f); // a deck at 3.1 from x = -4 to 10, over the floor
    final var grid = bake();
    final var below = v(0f, 0f, 0f);
    final var deck = v(5f, 3.1f, 0f);
    assertTrue(grid.isWalkable(below));
    assertTrue(grid.isWalkable(deck));
    assertNoWayWithoutSearch(grid, below, deck);
    assertNoWayWithoutSearch(grid, deck, below);
    assertFalse(grid.isReachable(below, deck));
    for (final var p : assertWay(grid, v(-8f, 0f, -5f), v(8f, 0f, 5f))) {
      assertEquals(0f, p.y, 1e-3f, "stays on the floor");
    }
    for (final var p : assertWay(grid, v(-3f, 3.1f, 0f), v(9f, 3.1f, 0f))) {
      assertEquals(3.1f, p.y, 1e-3f, "stays on the deck");
    }

    // stairs of ten 0.31 m steps from x = -9 up to the deck's end at x = -4
    for (int i = 0; i < 10; i++) {
      final float h = 0.31f * (i + 1);
      box(-8.75f + 0.5f * i, h / 2f, 0f, 0.25f, h / 2f, 1f);
    }
    this.scene.flush();
    grid.rebake(this.physics, this.scene, -10f, -2f, -3f, 2f);
    assertTrue(grid.isReachable(below, deck));
    final var path = assertWay(grid, below, deck);
    assertEquals(3.1f, path.get(path.size() - 1).y, 1e-3f);
  }

  @Test
  void isReachableNeedsWalkableFloorNearBothEnds() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    final var grid = bake();
    assertTrue(grid.isReachable(v(-8f, 0f, -8f), v(8f, 0f, 8f)));
    assertTrue(grid.isReachable(v(-8f, 0f, -8f), v(-8f, 0f, -8f)));
    assertTrue(grid.isReachable(v(-10.6f, 0f, 0f), v(8f, 0f, 8f)), "snaps within two cells, like findPath");
    assertFalse(grid.isReachable(v(-8f, 0f, -8f), v(30f, 0f, 0f)), "off the grid");
    assertFalse(grid.isReachable(v(30f, 0f, 0f), v(-8f, 0f, -8f)));
    grid.lastExpanded = -1;
    grid.isReachable(v(-8f, 0f, -8f), v(8f, 0f, 8f));
    assertEquals(-1, grid.lastExpanded, "never runs A*");
  }

  @Test
  void anAgentOnAnIslandReplansWithoutSearching() {
    box(-5f, -0.5f, 0f, 4f, 0.5f, 10f);
    box(5f, -0.5f, 0f, 4f, 0.5f, 10f); // a 2 m gap between x = -1 and 1
    final var grid = bake();
    final var e = new Entity("npc");
    final var agent = e.add(new NavAgent(grid));
    agent.repathInterval = 0.05f; // plan again often
    e.transform().position().set(-5f, 0f, 0f);
    this.scene.add(e);
    this.scene.flush();

    agent.setDestination(v(5f, 0f, 0f));
    grid.lastExpanded = -1;
    this.components.update(this.scene, DT);
    assertEquals(0, grid.lastExpanded);
    assertTrue(agent.isPathBlocked());

    int plans = 0;
    for (int i = 0; i < 60; i++) {
      grid.lastExpanded = -1;
      this.components.update(this.scene, DT);
      if (grid.lastExpanded != -1) {
        plans++;
        assertEquals(0, grid.lastExpanded);
      }
      assertTrue(agent.isPathBlocked());
    }
    assertTrue(plans > 5, "planned again " + plans + " times");

    agent.setDestination(v(6f, 0f, 3f)); // a new destination, also out of reach
    grid.lastExpanded = -1;
    this.components.update(this.scene, DT);
    assertEquals(0, grid.lastExpanded);
    assertTrue(agent.isPathBlocked());
    assertEquals(-5f, e.transform().position().x, 1e-6f);
    assertEquals(1, grid.relabelCount);

    agent.setDestination(v(-3f, 0f, 3f)); // on the island: walks there as before
    for (int i = 0; i < 600 && !agent.hasArrived(); i++) {
      this.components.update(this.scene, DT);
    }
    assertTrue(agent.hasArrived());
  }
}
