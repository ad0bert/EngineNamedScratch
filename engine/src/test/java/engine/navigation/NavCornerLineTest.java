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

/**
 * Straight lines that end exactly on a grid cell corner (#120): {@link NavGrid#walkableLine} treats such an end like
 * any other point, so agents sent to spots on a round grid get detours and the "end on the spot" rule of #84 too.
 * An open floor from -10 to 10 with the default 0.5 m cells, so (0, 0) and every multiple of 0.5 m is a cell corner.
 */
class NavCornerLineTest {
  private static final double DT = 1.0 / 60.0;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();
  private final List<NavAgent> agents = new ArrayList<>();
  private NavGrid grid;

  private NavGrid openFloor() {
    final var e = new Entity("floor");
    e.transform().position().set(0f, -0.5f, 0f);
    e.add(new BoxCollider(10f, 0.5f, 10f));
    this.scene.add(e);
    this.scene.flush();
    this.grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
    return this.grid;
  }

  private static Vector3f p(float x, float z) {
    return new Vector3f(x, 0f, z);
  }

  private boolean line(float ax, float az, float bx, float bz) {
    return this.grid.walkableLine(p(ax, az), p(bx, bz));
  }

  @Test
  void linesEndingOnACellCornerOfAnOpenFloorAreWalkable() {
    openFloor();
    assertTrue(line(2.3f, 1.7f, 0f, 0f));
    assertTrue(line(0f, 0f, 2.3f, 1.7f));
    assertTrue(line(-3f, 0f, 3f, 0f), "along a grid line");
    assertTrue(line(0f, 0f, 0f, 0f));
    // from every side, and from the corner out: the ends with mixed signs used to fail
    for (final float sx : new float[] { -1f, 1f }) {
      for (final float sz : new float[] { -1f, 1f }) {
        assertTrue(line(sx * 2.3f, sz * 1.7f, 0f, 0f), "to the corner from (" + sx * 2.3f + ", " + sz * 1.7f + ")");
        assertTrue(line(0f, 0f, sx * 2.3f, sz * 1.7f), "from the corner to (" + sx * 2.3f + ", " + sz * 1.7f + ")");
        assertTrue(line(sx * 1.3f, sz * 0.4f, 0.5f, -1f), "to the corner (0.5, -1)");
        assertTrue(line(sx * 3f, sz * 3f, 0f, 0f), "through corners all the way");
      }
    }
  }

  @Test
  void aBlockedCellALineEndingOnItsCornerPassesOverStopsIt() {
    openFloor();
    // cell [0, 0.5] x [-0.5, 0]: the line from (2.3, -1.7) to the corner (0, 0) passes over it
    assertTrue(this.grid.setBlocked(p(0.25f, -0.25f), true));
    assertFalse(line(2.3f, -1.7f, 0f, 0f));
    assertFalse(line(0f, 0f, 2.3f, -1.7f));
    // lines ending on the corner from two other sides only touch its corner: (0, 0) is a point of cell
    // [0, 0.5] x [0, 0.5], which they reach without crossing the corner
    assertTrue(line(2.3f, 1.7f, 0f, 0f));
    assertTrue(line(-2.3f, 1.7f, 0f, 0f));
    // the rule for a line through a corner stays: it needs the two cells beside the corner, and the blocked cell is
    // one of them for a line from cell [-0.5, 0] x [-0.5, 0] to (0, 0)'s cell, though it only touches its corner
    assertFalse(line(-2.3f, -1.7f, 0f, 0f), "to the corner (0, 0) through it, the blocked cell beside it");
    assertFalse(line(-1.3f, -1.3f, 1.3f, 1.3f), "through the corner (0, 0), the blocked cell beside it");
    assertFalse(line(1.3f, 1.3f, -1.3f, -1.3f), "through the corner (0, 0) the other way");
    assertTrue(line(-1.3f, -0.8f, 1.3f, 1.8f), "through the corner (0, 0.5), away from the blocked cell");
  }

  @Test
  void endsOnCornersAtTheGridEdgesActLikePointsJustInside() {
    openFloor();
    final float in = 1e-3f;
    final float[][] corners = { { -10f, -10f }, { 10f, -10f }, { 10f, 10f }, { -10f, 10f }, { -10f, 3f }, { 10f, 3f },
        { 3f, -10f }, { 3f, 10f }, { 10f, 0f } };
    final float[][] froms = { { 1.3f, 0.7f }, { -2.2f, 4.1f }, { 7.9f, -6.3f } };
    for (final boolean blocked : new boolean[] { false, true }) {
      if (blocked) {
        this.grid.setBlocked(-10f, 9f, 10f, 9.4f, true); // a row of cells near the max z edge
      }
      for (final float[] c : corners) {
        final float ix = c[0] - Math.signum(c[0]) * (Math.abs(c[0]) == 10f ? in : 0f);
        final float iz = c[1] - Math.signum(c[1]) * (Math.abs(c[1]) == 10f ? in : 0f);
        for (final float[] f : froms) {
          final String at = "(" + c[0] + ", " + c[1] + ") and (" + f[0] + ", " + f[1] + "), blocked row " + blocked;
          assertEquals(line(f[0], f[1], ix, iz), line(f[0], f[1], c[0], c[1]), "to " + at);
          assertEquals(line(ix, iz, f[0], f[1]), line(c[0], c[1], f[0], f[1]), "from " + at);
          if (!blocked) {
            assertTrue(line(f[0], f[1], c[0], c[1]), "to " + at);
            assertTrue(line(c[0], c[1], f[0], f[1]), "from " + at);
          }
        }
      }
    }
  }

  // ---- agents -------------------------------------------------------------------------------------------------

  private NavAgent agent(float x, float z) {
    final var e = new Entity("agent");
    e.transform().position().set(x, 0f, z);
    final var a = e.add(new NavAgent(this.grid));
    this.scene.add(e);
    this.agents.add(a);
    return a;
  }

  private void run(double seconds) {
    this.scene.flush();
    for (int s = 0; s < Math.round(seconds / DT); s++) {
      this.components.update(this.scene, DT);
    }
  }

  private static float off(NavAgent a, float x, float z) {
    final var q = a.entity().transform().position();
    return (float) Math.hypot(q.x - x, q.z - z);
  }

  @Test
  void anAgentSentToASpotOnACellCornerNextToANeighbourEndsOnIt() {
    // the neighbour on a packed spot 0.8 m from the corner (0, 0), as in NavShutOutTest; the late agent comes from
    // each side in turn
    final float[][] neighbours = { { 0.8f, 0f }, { 0f, -0.8f }, { -0.8f, 0f }, { 0f, 0.8f } };
    final float[][] starts = { { 2.5f, -2.5f }, { -2.5f, 2.5f }, { 2.5f, 2.5f }, { -2.5f, -2.5f } };
    for (final float[] n : neighbours) {
      for (final float[] s : starts) {
        final var test = new NavCornerLineTest();
        test.openFloor();
        final var near = test.agent(n[0], n[1]);
        near.setDestination(p(n[0], n[1]));
        test.run(0.5);
        final var late = test.agent(s[0], s[1]);
        assertTrue(late.avoidOthers);
        late.setDestination(p(0f, 0f));
        test.run(10.0);
        final String at = "neighbour at (" + n[0] + ", " + n[1] + "), from (" + s[0] + ", " + s[1] + "): ";
        assertTrue(late.hasArrived(), at + "it has not arrived, " + off(late, 0f, 0f) + " m from its spot");
        assertTrue(off(late, 0f, 0f) <= late.stopDistance + 1e-3f,
            at + "it stopped " + off(late, 0f, 0f) + " m from its spot instead of ending on it");
      }
    }
  }
}
