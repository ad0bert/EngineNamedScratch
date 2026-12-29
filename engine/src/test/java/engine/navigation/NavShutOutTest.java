package engine.navigation;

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
 * An agent shut out of its spot by agents that arrived at spots packed round it joins them, but only near its spot
 * (#84, QA round 1 on PR #117): when they leave it no room on the spot (within 1.0 m of it with the default sizes), or
 * no gap to get there through (within 1.4 m). One whose spot has a free side walks onto it. Agents without a controller on an open floor, radius 0.3 m, spots 0.8 m apart.
 */
class NavShutOutTest {
  private static final double DT = 1.0 / 60.0;
  /** The spot the late agent is sent to: off the grid's cell corners (cells are 0.5 m), like a spot in a game. */
  private static final float SX = 0.1f;
  private static final float SZ = 0.15f;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final ComponentUpdateSystem components = new ComponentUpdateSystem();
  private final List<NavAgent> agents = new ArrayList<>();
  private NavGrid grid;

  private void openFloor() {
    final var e = new Entity("floor");
    e.transform().position().set(0f, -0.5f, 0f);
    e.add(new BoxCollider(10f, 0.5f, 10f));
    this.scene.add(e);
    this.scene.flush();
    this.grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
  }

  private NavAgent agent(float x, float z) {
    final var e = new Entity("agent");
    e.transform().position().set(x, 0f, z);
    final var a = e.add(new NavAgent(this.grid));
    this.scene.add(e);
    this.agents.add(a);
    return a;
  }

  /** An agent standing on (x, z) that has arrived there. */
  private NavAgent arrived(float x, float z) {
    final var a = agent(x, z);
    a.setDestination(new Vector3f(x, 0f, z));
    return a;
  }

  private void run(double seconds) {
    this.scene.flush();
    for (int s = 0; s < Math.round(seconds / DT); s++) {
      this.components.update(this.scene, DT);
    }
  }

  private static float off(NavAgent a, float x, float z) {
    final var p = a.entity().transform().position();
    return (float) Math.hypot(p.x - x, p.z - z);
  }

  @Test
  void anAgentWhoseSpotIsShutInByItsNeighboursJoinsThemNextToIt() {
    openFloor();
    // spots 0.8 m apart round its spot, all taken but the one 0.8 m from it along +x and +z: the gaps between the
    // agents are 0.2 to 0.53 m wide
    for (int i = -1; i <= 1; i++) {
      for (int k = -1; k <= 1; k++) {
        if ((i != 0 || k != 0) && (i != 1 || k != 1)) {
          arrived(SX + i * 0.8f, SZ + k * 0.8f);
        }
      }
    }
    run(0.5);
    final var late = agent(2.5f, 2.5f);
    late.setDestination(new Vector3f(SX, 0f, SZ));
    run(10.0);
    assertTrue(late.hasArrived(), "the late agent has not arrived, " + off(late, SX, SZ) + " m from its spot");
    assertTrue(off(late, SX, SZ) <= 1.0f, "it arrived " + off(late, SX, SZ) + " m from its spot");
    assertTrue(late.plans <= 12, "it planned " + late.plans + " times");
  }

  @Test
  void anAgentWhoseSpotANeighbourStandsTooCloseToJoinsItThere() {
    openFloor();
    // a neighbour sent to a spot 0.8 m from its own stopped 0.38 m from it: within 0.2 m of the spot no point is
    // 0.6 m clear of it
    final var near = agent(SX + 0.38f, SZ);
    near.stopDistance = 0.5f;
    near.setDestination(new Vector3f(SX + 0.8f, 0f, SZ));
    run(0.5);
    assertTrue(near.hasArrived(), "the neighbour stopped where it stands");
    final var late = agent(-3f, 0f);
    late.setDestination(new Vector3f(SX, 0f, SZ));
    run(10.0);
    assertTrue(late.hasArrived(), "the late agent has not arrived, " + off(late, SX, SZ) + " m from its spot");
    assertTrue(off(late, SX, SZ) <= 0.5f, "it arrived " + off(late, SX, SZ) + " m from its spot");
    assertTrue(late.plans <= 12, "it planned " + late.plans + " times");
  }

  @Test
  void anAgentWhoseSpotHasAFreeSideWalksOntoIt() {
    openFloor();
    // the front of a block: neighbours left, right and behind (x < 0) have arrived, the side towards +x is free
    arrived(SX, SZ - 0.8f);
    arrived(SX, SZ + 0.8f);
    for (int k = -1; k <= 1; k++) {
      arrived(SX - 0.8f, SZ + k * 0.8f);
    }
    run(0.5);
    final var late = agent(-3f, 2.5f); // comes from behind the block and has to go round it
    late.setDestination(new Vector3f(SX, 0f, SZ));
    run(15.0);
    assertTrue(late.hasArrived(), "the late agent has not arrived, " + off(late, SX, SZ) + " m from its spot");
    assertTrue(off(late, SX, SZ) <= late.stopDistance + 1e-3f, "it stopped " + off(late, SX, SZ)
        + " m from its spot instead of walking onto it");
  }

  @Test
  void anAgentWhoseSpotIsRingedByItsNeighboursJoinsThemOutsideTheRing() {
    openFloor();
    // all eight spots round its spot taken: from outside it gets no nearer than about 1.3 m
    for (int i = -1; i <= 1; i++) {
      for (int k = -1; k <= 1; k++) {
        if (i != 0 || k != 0) {
          arrived(SX + i * 0.8f, SZ + k * 0.8f);
        }
      }
    }
    run(0.5);
    final var late = agent(3f, 0.5f);
    late.setDestination(new Vector3f(SX, 0f, SZ));
    run(10.0);
    assertTrue(late.hasArrived(), "the late agent has not arrived, " + off(late, SX, SZ) + " m from its spot");
    assertTrue(off(late, SX, SZ) <= 1.4f + 1e-3f, "it arrived " + off(late, SX, SZ) + " m from its spot");
    assertTrue(late.plans <= 12, "it planned " + late.plans + " times");
  }

  /**
   * The "blocked by each other" rule of #117 (#84; QA on PR #117 found it untested, #119): there is a way in to its
   * spot, but others keep it from getting through; once stuck for twice {@code stuckTime} next to a neighbour nearer
   * the spot it joins them (within 1.4 m). Without that rule it stays outside, about 1.5 m from its spot, for ever.
   */
  @Test
  void anAgentKeptFromAGapNextToItsSpotJoinsItsNeighboursAfterTwiceStuckTime() {
    openFloor();
    // all spots 0.8 m round its spot taken but the one along +x: between the two agents beside that one there is a
    // gap 1.0 m wide, a way in (the spot is not shut in). An agent at a spot 1.6 m from its own (not packed next to
    // it) stands in front of that gap, 0.53 m from each of them: narrower than the late agent, which cannot get in
    for (int i = -1; i <= 1; i++) {
      for (int k = -1; k <= 1; k++) {
        if ((i != 0 || k != 0) && (i != 1 || k != 0)) {
          arrived(SX + i * 0.8f, SZ + k * 0.8f);
        }
      }
    }
    arrived(SX + 1.6f, SZ);
    run(0.5);
    final var late = agent(SX + 3.5f, SZ + 0.5f);
    late.stuckTime = 2f;
    late.setDestination(new Vector3f(SX, 0f, SZ));
    double at = -1.0;
    this.scene.flush();
    for (int s = 0; s < Math.round(30.0 / DT) && at < 0.0; s++) {
      this.components.update(this.scene, DT);
      if (late.hasArrived()) {
        at = s * DT;
      }
    }
    assertTrue(late.hasArrived(), "the late agent has not arrived, " + off(late, SX, SZ) + " m from its spot");
    // the rule waits for twice stuckTime without progress (the rules for a taken or shut-in spot wait stuckTime)
    assertTrue(at >= 2f * late.stuckTime, "it arrived after " + at + " s, before it was stuck for 2 x stuckTime");
    assertTrue(off(late, SX, SZ) <= 1.4f + 1e-3f, "it arrived " + off(late, SX, SZ) + " m from its spot");
    assertTrue(late.plans <= 12, "it planned " + late.plans + " times");
  }
}
