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

  /**
   * The QA repro of #47 at QA's points (QA's level generator was not kept, so the level is built by hand): a on an
   * upper deck at 8.75 m, b on a thin slab 0.32 m above a lower deck at 5.81 m, stairs between the decks. The slab's
   * cells have two floors within a step of each other (the slab and the deck under it, where the agent's capsule still
   * fits); A* used to step only onto the nearer one, so the slab could be left but never entered, while the regions
   * joined it to the deck.
   */
  @Test
  void qaRepro47IsReachableAgreesWithFindPath() {
    box(6f, 8.65f, 5.5f, 2f, 0.1f, 1.5f); // upper deck, top 8.75, x 4..8, z 4..7
    box(8.5f, 5.71f, 9.5f, 4.5f, 0.1f, 2.5f); // lower deck, top 5.81, x 4..13, z 7..12
    box(7.84f, 6.03f, 8.98f, 1f, 0.1f, 1f); // thin slab on the lower deck, top 6.13, 0.12 m above it
    for (int i = 0; i < 10; i++) { // stairs down from the upper deck's east edge, a cell per step, x 8..13, z 5..7
      final float top = 8.75f - 0.294f * (i + 1);
      box(8.25f + 0.5f * i, top - 0.1f, 6f, 0.25f, 0.1f, 1f);
    }
    this.scene.flush();
    final var grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), 0f, 0f, 0f, 14f, 12f, 12f);
    final var a = v(6.22f, 8.75f, 6.77f);
    final var b = v(7.84f, 6.13f, 8.98f);
    assertEquals(6.13f, grid.floorHeight(b), 1e-3f, "b stands on the slab");
    assertEquals(5.81f, grid.floorHeight(v(7.84f, 5.81f, 8.98f)), 1e-3f, "the deck under the slab is a floor too");

    assertEquals(grid.isReachable(a, b), !grid.findPath(a, b).isEmpty(), "a to b");
    assertEquals(grid.isReachable(b, a), !grid.findPath(b, a).isEmpty(), "b to a");
    assertTrue(grid.isReachable(a, b), "a step of 0.32 m up onto the slab is within the step height");
    final var path = grid.findPath(a, b);
    assertEquals(8.75f, path.get(0).y, 1e-3f);
    assertEquals(6.13f, path.get(path.size() - 1).y, 1e-3f);
    assertFalse(grid.findPath(b, a).isEmpty());
  }

  /**
   * QA round 1 on #47: a diagonal past two lower corner cells. A at 0.0, B at 0.3 diagonally next to it, both corner
   * cells at -0.1: each corner is within a step of A but not of B. A corner within a step of either end is enough, so
   * the 0.3 m step up stays possible both ways (master found this path; a both-ends rule lost it).
   */
  @Test
  void aDiagonalPastCornersWithinAStepOfOneEndStaysLinked() {
    final float[][] tops = { { 0f, -0.1f }, { -0.1f, 0.3f } }; // [x][z]
    for (int x = 0; x < 2; x++) {
      for (int z = 0; z < 2; z++) {
        box(0.25f + 0.5f * x, tops[x][z] - 0.5f, 0.25f + 0.5f * z, 0.25f, 0.5f, 0.25f);
      }
    }
    this.scene.flush();
    final var grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), 0f, -2f, 0f, 1f, 3f, 1f);
    final var a = v(0.25f, 0f, 0.25f);
    final var b = v(0.75f, 0.3f, 0.75f);
    assertEquals(0f, grid.floorHeight(a), 1e-3f);
    assertEquals(-0.1f, grid.floorHeight(v(0.75f, -0.1f, 0.25f)), 1e-3f);
    assertEquals(-0.1f, grid.floorHeight(v(0.25f, -0.1f, 0.75f)), 1e-3f);
    assertEquals(0.3f, grid.floorHeight(b), 1e-3f);

    // the only way from A to B is the diagonal: the corners are 0.4 m below B, more than a step
    assertTrue(grid.isReachable(a, b), "a to b");
    assertTrue(grid.isReachable(b, a), "b to a");
    assertStraight(grid.findPath(a, b), a, b);
    assertStraight(grid.findPath(b, a), b, a);
  }

  /** The path is the one diagonal step from {@code from} to {@code to}. */
  private static void assertStraight(List<Vector3f> path, Vector3f from, Vector3f to) {
    assertEquals(2, path.size(), "one diagonal step: " + path);
    assertTrue(path.get(0).distance(from) < 1e-3f, "starts at " + from + ": " + path);
    assertTrue(path.get(1).distance(to) < 1e-3f, "ends at " + to + ": " + path);
  }
}
