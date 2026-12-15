package engine.navigation;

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
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;
import engine.physics.PhysicsSystem;

/**
 * Agents keep to a way that first leads away from their destination (round a short wall, out of a U-shaped one)
 * instead of planning again before they get anywhere, and an agent waiting behind a row it cannot walk round stays
 * cheap (#58).
 */
class NavShortWallTest {
  private static final double DT = 1.0 / 60.0;
  /** Height of a capsule's origin above the floor when it stands on it (half height + radius + a little). */
  private static final float STANDING = 0.6f + 0.3f + 0.01f;

  /** A flat floor {@code 2 * half} metres square (top at y = 0) with box walls; agents with or without a controller. */
  private static final class World {
    final PhysicsSystem physics = new PhysicsSystem(new MessageService());
    final Scene scene = new Scene();
    final ComponentUpdateSystem components = new ComponentUpdateSystem();
    final boolean controllers;
    final float half;
    NavGrid grid;

    World(boolean controllers, float half) {
      this.controllers = controllers;
      this.half = half;
      final var floor = new Entity("floor");
      floor.transform().position().set(0f, -0.5f, 0f);
      floor.add(new BoxCollider(half, 0.5f, half));
      this.scene.add(floor);
    }

    /** A wall 2 m high and 0.5 m thick from (x0, z0) to (x1, z1), along x or along z. */
    World wall(float x0, float z0, float x1, float z1) {
      final var wall = new Entity("wall");
      wall.transform().position().set((x0 + x1) * 0.5f, 1f, (z0 + z1) * 0.5f);
      wall.add(new BoxCollider(Math.max(0.25f, Math.abs(x1 - x0) * 0.5f), 1f,
          Math.max(0.25f, Math.abs(z1 - z0) * 0.5f)));
      this.scene.add(wall);
      return this;
    }

    World bake() {
      this.scene.flush();
      this.grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -this.half, -2f, -this.half,
          this.half, 6f, this.half);
      return this;
    }

    NavAgent agent(float x, float z) {
      final var e = new Entity("agent");
      final NavAgent a;
      if (this.controllers) {
        e.transform().position().set(x, STANDING, z);
        e.add(new CapsuleCollider(0.3f, 0.6f));
        e.add(new CharacterController());
        a = e.add(new NavAgent(this.grid));
      } else {
        e.transform().position().set(x, 0f, z);
        a = e.add(new NavAgent(this.grid));
        a.radius = 0.3f;
      }
      this.scene.add(e);
      return a;
    }

    void step() {
      this.components.update(this.scene, DT);
      if (this.controllers) {
        this.physics.update(this.scene, DT);
      }
    }
  }

  /** {@code count} agents standing side by side at z = {@code z}, from x = 0.75 eastwards. */
  private static void row(World w, int count, float z) {
    for (int i = 0; i < count; i++) {
      w.agent(0.75f + 0.6f * i, z);
    }
  }

  // ---- criterion 1: a row of standing agents next to a short wall ---------------------------------------------

  @Test
  void aRowNextToAShortWallIsPassedWithoutTurningBackForEver() {
    // QA on PR #56, finding A: a 10 m wall that can be walked round at both ends on an 80 x 80 floor; with a row of
    // 18 or more the walker alternated between the way round the far side of the wall and the way into the row
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final int count : new int[] { 18, 22, 26 }) {
        final var w = new World(controllers, 40f).wall(0f, -10f, 0f, 0f).bake();
        final var walker = w.agent(0.75f, -0.25f);
        row(w, count, -1.25f);
        w.scene.flush();
        w.step();
        walker.setDestination(new Vector3f(0.75f, 0f, -6.25f));
        int s = 0;
        for (; s < 30 * 60 && !walker.hasArrived(); s++) {
          w.step();
        }
        final String name = "controller " + controllers + ", row of " + count;
        assertTrue(walker.hasArrived(), name + ": arrives within 30 s (at " + walker.entity().transform().position()
            + ", " + walker.detours + " detours)");
        assertTrue(walker.detours <= 10, name + ": " + walker.detours + " detours planned, in " + s / 60f + " s");
      }
    }
  }

  @Test
  void aRowNextToAShortWallIsPassedAsFastAsOnV0140() {
    // QA on PR #77, finding 1: once a newly planned detour stopped counting as progress, the watchdog sent the walker
    // back into the row once, about 1.5 s into its long detour round the wall (10.4 s, 2 watchdog re-plans, against
    // 7.2 s and none on v0.14.0). The first detour since the path was planned counts as progress again (#78)
    for (final boolean controllers : new boolean[] { false, true }) {
      // v0.14.0 took 7.18 s without a controller and 7.27 s with one, for every row length here
      final float most = 1.15f * (controllers ? 7.27f : 7.18f);
      for (final int count : new int[] { 16, 18, 22, 26, 34 }) {
        final var w = new World(controllers, 40f).wall(0f, -10f, 0f, 0f).bake();
        final var walker = w.agent(0.75f, -0.25f);
        row(w, count, -1.25f);
        w.scene.flush();
        w.step();
        walker.setDestination(new Vector3f(0.75f, 0f, -6.25f));
        int s = 0;
        for (; s < 30 * 60 && !walker.hasArrived(); s++) {
          w.step();
        }
        final String name = "controller " + controllers + ", row of " + count;
        assertTrue(walker.hasArrived() && s * DT <= most, name + ": arrives within " + most + " s (" + s * DT + " s, "
            + walker.detours + " detours, " + walker.watchdogs + " watchdog re-plans)");
        assertTrue(walker.watchdogs <= 1, name + ": the watchdog planned again " + walker.watchdogs + " times");
      }
    }
  }

  // ---- criterion 2: a path that first leads away from the destination ------------------------------------------

  @Test
  void aPathOutOfAUShapedWallIsFollowedWithoutPlanningAgain() {
    // a U open to the north (z = 4), the agent inside it, its destination south of the closed end: the path leads
    // north, away from the destination, before it turns round a side of the U
    for (final boolean controllers : new boolean[] { false, true }) {
      final var w = new World(controllers, 10f).wall(-3f, -4f, 3f, -4f).wall(-3f, -4f, -3f, 4f)
          .wall(3f, -4f, 3f, 4f).bake();
      final var agent = w.agent(0f, -2f);
      w.scene.flush();
      w.step();
      agent.setDestination(new Vector3f(0f, 0f, -8f));
      w.step();
      final List<Vector3f> path = new ArrayList<>(agent.path());
      assertTrue(path.size() > 2, "the path turns round the U: " + path);
      float length = (float) Math.hypot(path.get(0).x, path.get(0).z + 2f);
      for (int i = 1; i < path.size(); i++) {
        length += (float) Math.hypot(path.get(i).x - path.get(i - 1).x, path.get(i).z - path.get(i - 1).z);
      }
      final float most = 1.3f * length / agent.speed;
      int s = 1;
      for (; s < 60 * 60 && !agent.hasArrived(); s++) {
        w.step();
      }
      final String name = "controller " + controllers + ", path of " + length + " m";
      assertTrue(agent.hasArrived(), name + ": arrives");
      assertTrue(s * DT <= most, name + ": arrives in " + s * DT + " s, at most " + most + " s");
      assertTrue(agent.watchdogs <= 1, name + ": the watchdog planned again " + agent.watchdogs + " times");
    }
  }

  // ---- criterion 3: waiting behind a row that closes the way ---------------------------------------------------

  @Test
  void anAgentWaitingBehindAClosedRowWidensItsSearchAtMostOncePerStuckTime() {
    // the world of NavWallEndTest.aDetourDoesNotLeadRoundTheFarSideOfTheWall: a wall from the north edge of a 20 x 20
    // floor to z = 0 and a row of 16 from it to the east edge: no way past
    for (final boolean controllers : new boolean[] { false, true }) {
      final var w = new World(controllers, 10f).wall(0f, -10f, 0f, 0f).bake();
      final var walker = w.agent(0.75f, -0.25f);
      row(w, 16, -1.25f);
      w.scene.flush();
      w.step();
      walker.setDestination(new Vector3f(0.75f, 0f, -6.25f));
      final int gap = (int) Math.round(walker.stuckTime / DT);
      int widenings = 0;
      int last = -gap;
      int max = 0;
      for (int s = 0; s < 10 * 60; s++) {
        w.step();
        final var planner = walker.detourPlanner();
        final int now = planner == null ? 0 : planner.widenings;
        if (now != widenings) {
          final String name = "controller " + controllers + ", step " + s;
          assertTrue(now == widenings + 1, name + ": " + (now - widenings) + " widening searches in one step");
          assertTrue(s - last >= gap, name + ": widened again " + (s - last) + " steps after the last time");
          widenings = now;
          last = s;
        }
        max = Math.max(max, now);
      }
      assertFalse(walker.hasArrived(), "controller " + controllers + ": there is no way past the row");
      assertTrue(max > 0, "controller " + controllers + ": it looked for a way round in the wide windows");
    }
  }

  // ---- found on the way: a detour to a point next to the agent ---------------------------------------------------

  @Test
  void aDetourToAPointInTheAgentsOwnLatticeCellIsNoDetour() {
    // the rejoin point can lie in the agent's own lattice cell (it is pushed next to its destination before it
    // arrives): there are no turning points, and planning them threw an IndexOutOfBoundsException
    final var w = new World(false, 10f).bake();
    final var planner = new Detour(w.grid);
    planner.addBlocker(1f, 0f, 0.6f);
    final List<Vector3f> out = new ArrayList<>();
    final var from = new Vector3f(0.02f, 0f, 0.02f);
    assertTrue(planner.plan(from, new Vector3f(0.03f, 0f, 0.03f), out), "it is there");
    assertTrue(out.isEmpty(), "no turning points: " + out);
    assertTrue(planner.plan(from, new Vector3f(0.02f, 0f, 2f), out), "a way to a point further away");
  }

  @Test
  void anAgentSqueezedIntoAWallsMarginDoesNotPlanAgainAtEveryCell() {
    // QA round 1 on PR #83, point 2: an agent pushed into a wall's margin stands on a cell that is not walkable, and no
    // straight line from there is walkable, so the corner re-plan (#78) planned again at every cell it entered along
    // the wall (about 3.5 plans a second). Here a walker starts in the margin of a 20 m wall and walks along it, past a
    // row of 21 standing agents that leaves it a 0.7 m wide corridor next to the wall: it walks the margin, plans at
    // most once a second and gets through (planning at every cell, it planned 5-6 times, 2 a second, and with the row
    // at z = -0.15 or -0.1 it got stuck in the corridor)
    for (final float rowZ : new float[] { -0.15f, -0.1f, -0.05f, 0f, 0.05f }) {
      final var w = new World(false, 15f).wall(-10f, -1.25f, 10f, -1.25f).bake();
      for (int i = 0; i <= 20; i++) {
        w.agent(-6f + 0.6f * i, rowZ);
      }
      final var walker = w.agent(-8f, -0.7f);
      w.scene.flush();
      w.step();
      walker.setDestination(new Vector3f(9f, 0f, -0.25f));
      final List<Integer> plans = new ArrayList<>();
      final var feet = new Vector3f();
      int worst = 0;
      int off = 0;
      for (int s = 0; s < 15 * 60 && !walker.hasArrived(); s++) {
        w.step();
        plans.add(walker.plans);
        if (s >= 60) {
          worst = Math.max(worst, walker.plans - plans.get(s - 60));
        }
        final var p = walker.entity().transform().position();
        if (!w.grid.isWalkable(feet.set(p.x, 0f, p.z))) {
          off++;
        }
      }
      final String name = "row at z " + rowZ;
      assertTrue(off >= 60, name + ": the walker walks in the wall's margin for a second or more (" + off + " steps)");
      assertTrue(walker.hasArrived(), name + ": it gets through within 15 s (at " + walker.entity().transform().position()
          + ", " + walker.plans + " plans)");
      assertTrue(worst <= 1, name + ": " + worst + " plans within one second (" + walker.plans + " in all)");
    }
  }
}
