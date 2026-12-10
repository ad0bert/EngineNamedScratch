package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.PhysicsSystem;

/** {@link NavGrid#setBlocked(Vector3f, boolean)} is idempotent and stays on the floor nearest to the position. */
class NavSetBlockedTest {
  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();

  private void box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
  }

  /** A floor at 0 m over the whole grid and a deck at 3.1 m from x = -4 to 10, z = -1 to 1. */
  private NavGrid twoFloors() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f);
    box(3f, 3f, 0f, 7f, 0.1f, 1f);
    this.scene.flush();
    return NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
  }

  private static Vector3f v(float x, float y, float z) {
    return new Vector3f(x, y, z);
  }

  @Test
  void blockingTheFloorTwiceLeavesTheDeckAlone() {
    final var grid = twoFloors();
    final var floor = v(5.1f, 0f, 0.1f);
    final var deck = v(5.1f, 3.1f, 0.1f);
    assertTrue(grid.isWalkable(floor));
    assertTrue(grid.isWalkable(deck));
    final int before = grid.walkableCount();

    assertTrue(grid.setBlocked(floor, true));
    assertTrue(grid.setBlocked(floor, true), "the second call finds the same, already blocked floor");

    assertEquals(before - 1, grid.walkableCount());
    assertFalse(grid.isWalkable(floor));
    assertTrue(grid.isWalkable(deck), "the deck above is not blocked");
  }

  @Test
  void blockingTheDeckTwiceLeavesTheFloorAlone() {
    final var grid = twoFloors();
    final var floor = v(5.1f, 0f, 0.1f);
    final var deck = v(5.1f, 3.1f, 0.1f);
    final int before = grid.walkableCount();

    assertTrue(grid.setBlocked(deck, true));
    assertTrue(grid.setBlocked(deck, true));

    assertEquals(before - 1, grid.walkableCount());
    assertFalse(grid.isWalkable(deck));
    assertTrue(grid.isWalkable(floor), "the floor below is not blocked");
  }

  @Test
  void blockingAndFreeingOneFloorTwiceEachEndsWalkable() {
    final var grid = twoFloors();
    final var p = v(-8f, 0f, -8f); // only the floor, no deck above
    final int before = grid.walkableCount();

    assertTrue(grid.setBlocked(p, true));
    assertTrue(grid.setBlocked(p, true));
    assertEquals(before - 1, grid.walkableCount());
    assertFalse(grid.isWalkable(p));
    assertTrue(grid.setBlocked(p, false));
    assertTrue(grid.setBlocked(p, false));

    assertTrue(grid.isWalkable(p));
    assertEquals(before, grid.walkableCount());
  }

  @Test
  void aCellWithoutFloorReturnsFalse() {
    final var grid = twoFloors();
    final int before = grid.walkableCount();
    final var outside = v(30f, 0f, 0f);

    assertFalse(grid.setBlocked(outside, true));
    assertFalse(grid.setBlocked(outside, false));
    assertEquals(before, grid.walkableCount());
  }

  @Test
  void aRepeatedBlockDoesNotRelabelTheRegions() {
    final var grid = twoFloors();
    final var floor = v(5.1f, 0f, 0.1f);
    final var from = v(-8f, 0f, -8f);
    final var to = v(8f, 0f, 8f);

    assertTrue(grid.setBlocked(floor, true));
    assertFalse(grid.findPath(from, to).isEmpty());
    final int relabels = grid.relabelCount;

    assertTrue(grid.setBlocked(floor, true));
    assertFalse(grid.findPath(from, to).isEmpty());
    assertEquals(relabels, grid.relabelCount, "nothing changed, so the regions are not labelled again");

    assertTrue(grid.setBlocked(v(-8f, 0f, 8f), false)); // freeing a free floor changes nothing either
    assertFalse(grid.findPath(from, to).isEmpty());
    assertEquals(relabels, grid.relabelCount);
  }

  @Test
  void aNullPositionThrowsAsDocumented() {
    final var grid = twoFloors();
    final int before = grid.walkableCount();
    assertThrows(NullPointerException.class, () -> grid.setBlocked(null, true));
    assertThrows(NullPointerException.class, () -> grid.setBlocked(null, false));
    assertEquals(before, grid.walkableCount());
  }
}
