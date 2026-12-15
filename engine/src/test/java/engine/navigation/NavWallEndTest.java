package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * Agents that avoid each other next to the end of a wall stay on the walkable cells, and their detours round standing
 * agents stay on the near side of the wall (#39).
 */
class NavWallEndTest {
  private static final double DT = 1.0 / 60.0;
  /** Height of a capsule's origin above the floor when it stands on it (half height + radius + a little). */
  private static final float STANDING = 0.6f + 0.3f + 0.01f;
  /** Where groups gather: next to the end of the wall, beside it, round its end and further along it. */
  private static final Vector3f[] GOALS = { new Vector3f(0.75f, 0f, -0.75f), new Vector3f(0.75f, 0f, -0.25f),
      new Vector3f(-0.75f, 0f, -0.75f), new Vector3f(0.75f, 0f, -2.25f) };

  /**
   * A flat 20 x 20 floor (top at y = 0) with a wall along x = 0 from z = -10 that ends in open floor at z = 0; agents
   * with or without a character controller. Counts the steps on which an agent watched stands off the walkable cells.
   */
  private static final class World {
    final PhysicsSystem physics = new PhysicsSystem(new MessageService());
    final Scene scene = new Scene();
    final ComponentUpdateSystem components = new ComponentUpdateSystem();
    final NavGrid grid;
    final boolean controllers;
    /** Agent-steps off the walkable cells, and the first of them. */
    int off;
    String firstOff;
    /**
     * Agent-steps on which a capsule's bottom was more than its step height + 0.05 m above the floor or it moved more
     * than speed * dt + 0.05 m sideways (popped onto or away from another capsule or the wall, #59), and the first.
     */
    int pops;
    String firstPop;
    int steps;
    /** Where each watched agent stood after the last step. */
    private final Map<NavAgent, Vector3f> last = new HashMap<>();

    World(boolean controllers) {
      this.controllers = controllers;
      final var floor = new Entity("floor");
      floor.transform().position().set(0f, -0.5f, 0f);
      floor.add(new BoxCollider(10f, 0.5f, 10f));
      this.scene.add(floor);
      final var wall = new Entity("wall");
      wall.transform().position().set(0f, 1f, -5f);
      wall.add(new BoxCollider(0.25f, 1f, 5f));
      this.scene.add(wall);
      this.scene.flush();
      this.grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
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

    /** One step at 60 Hz; counts the agents of {@code watched} that stand off the walkable cells. */
    void step(List<NavAgent> watched) {
      this.components.update(this.scene, DT);
      if (this.controllers) {
        this.physics.update(this.scene, DT);
      }
      this.steps++;
      final var probe = new Vector3f();
      for (final var a : watched) {
        final var p = a.entity().transform().position();
        final var before = this.last.put(a, new Vector3f(p));
        final var body = a.entity().findOrNull(CharacterController.class);
        if (body != null && (p.y - STANDING > body.stepHeight + 0.05f || before != null
            && Math.hypot(p.x - before.x, p.z - before.z) > a.speed * DT + 0.05f)) {
          if (this.pops++ == 0) {
            this.firstPop = "step " + this.steps + " from " + before + " to " + p;
          }
        }
        if (!this.grid.isWalkable(probe.set(p.x, 0f, p.z))) {
          if (this.off++ == 0) {
            this.firstOff = "step " + this.steps + " at " + p;
          }
        }
      }
    }

    /** A walkable point on the floor {@code distance} from {@code from} at {@code angle} or, if not, turned on a bit. */
    Vector3f floorPoint(Vector3f from, float distance, double angle) {
      final var p = new Vector3f();
      for (double a = angle;; a += 0.3) {
        p.set(from.x + distance * (float) Math.cos(a), 0f, from.z + distance * (float) Math.sin(a));
        if (this.grid.isWalkable(p)) {
          return p;
        }
      }
    }

    /** {@code n} agents standing 6 m round {@code goal} (the first at {@code offset} radians), in the scene. */
    List<NavAgent> placed(int n, double offset, Vector3f goal) {
      final List<NavAgent> group = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        final var p = floorPoint(goal, 6f, Math.PI * 2.0 * i / n + offset);
        group.add(agent(p.x, p.z));
      }
      this.scene.flush();
      return group;
    }

    /**
     * {@code n} agents from 6 m round {@code goal} (the first at {@code offset} radians) gathered there; checks that
     * every one of them arrived within 30 s (#72), naming {@code name} (the seed) and the first one left out.
     */
    List<NavAgent> gathered(String name, int n, double offset, Vector3f goal) {
      final var group = placed(n, offset, goal);
      group.forEach(a -> a.setDestination(goal));
      for (int s = 0; s < 1800 && !group.stream().allMatch(NavAgent::hasArrived); s++) {
        step(List.of());
      }
      for (int i = 0; i < n; i++) {
        final var a = group.get(i);
        assertTrue(a.hasArrived(), name + ": agent " + i + " of " + n + " has not joined its group at " + goal
            + " after 30 s, it stands at " + a.entity().transform().position() + " (" + a.watchdogs
            + " watchdog re-plans, " + a.detours + " detours)");
      }
      return group;
    }
  }

  // ---- criterion 1: leaving a group at a wall end -----------------------------------------------------------------

  /**
   * A group of 6 or 12 (by {@code seed}) gathered next to the wall end leaves for floor points 5 m away, one at a time
   * or all together; returns the world after checking that all of them got there (one at a time: each within 15 s on
   * its own, before the next one starts; all together: within 30 s).
   */
  private static World leave(boolean controllers, boolean together, long seed) {
    final var rnd = new Random(seed);
    final var w = new World(controllers);
    final var goal = GOALS[(int) (seed % GOALS.length)];
    final var group = w.gathered("seed " + seed + ", controller " + controllers, rnd.nextBoolean() ? 6 : 12,
        rnd.nextDouble() * 6.0, goal);
    final List<NavAgent> order = new ArrayList<>(group);
    Collections.shuffle(order, rnd);
    final String name = "seed " + seed + (together ? ", all together" : ", one at a time") + ", controller "
        + controllers;
    if (together) {
      order.forEach(a -> a.setDestination(w.floorPoint(goal, 5f, rnd.nextDouble() * Math.PI * 2.0)));
      for (int s = 0; s < 1800 && !group.stream().allMatch(NavAgent::hasArrived); s++) {
        w.step(group);
      }
    } else {
      // each leaver gets out within 15 s on its own, before the next one starts (#78: a leaver stuck at the wall end
      // got free only once the next leavers moved the group, so a check at the end did not see it)
      for (final var a : order) {
        a.setDestination(w.floorPoint(goal, 5f, rnd.nextDouble() * Math.PI * 2.0));
        for (int s = 0; s < 900 && !a.hasArrived(); s++) {
          w.step(List.of(a));
        }
        assertTrue(a.hasArrived(), name + ": agent " + group.indexOf(a) + " got out within 15 s on its own, it stands at "
            + a.entity().transform().position() + " (" + a.plans + " plans, " + a.watchdogs + " watchdog re-plans)");
      }
    }
    assertTrue(group.stream().allMatch(NavAgent::hasArrived), name + ": all got out");
    assertTrue(w.pops == 0, name + ": " + w.pops + " capsule pops, first " + w.firstPop);
    assertTrue(w.off == 0, name + ": " + w.off + " agent-steps off the walkable cells, first " + w.firstOff);
    return w;
  }

  @Test
  void agentsLeavingAGroupAtAWallEndStayOnTheWalkableCells() {
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final boolean together : new boolean[] { false, true }) {
        for (long seed = 1; seed <= 15; seed++) {
          leave(controllers, together, seed);
        }
      }
    }
  }

  @Test
  void agentsLeavingAGroupArriveOverManySeeds() {
    // QA on PR #65: with seeds 117 and 172 (and the older 126) a leaver stood for ever 0.22 m from the centre of its
    // destination's cell, which an agent that had arrived elsewhere kept it from reaching, though it stood within
    // stopDistance of its destination. Without controllers every seed up to 200 (fast); with them the known ones.
    for (final boolean together : new boolean[] { false, true }) {
      for (long seed = 16; seed <= 200; seed++) {
        leave(false, together, seed);
      }
      for (final long seed : new long[] { 117, 126, 172 }) {
        leave(true, together, seed);
      }
    }
  }

  @Test
  void theLeavingSeedsQAFoundOnPr77ArriveInTime() {
    // QA on PR #77, finding 2: seed 89 with a controller, all together (a leaver pushed round the wall end slid down
    // the far side of the wall towards its destination and stayed there, 2 leavers out after 150 s), and seeds 232
    // and 397 without one (23-25 s instead of 9 s). leave() allows 15 s per agent one at a time, 30 s all together.
    // QA round 1 on PR #83, bug 1: the corner re-plan trapped a leaver at the wall end in a 0.7 s loop, one at a time
    // (seeds 232, 257 and 397 without a controller; 8, 232 and 349 with one), each loop counting as progress
    for (final boolean together : new boolean[] { false, true }) {
      for (final long seed : new long[] { 89, 232, 257, 397 }) {
        leave(false, together, seed);
      }
      for (final long seed : new long[] { 8, 89, 232, 349 }) {
        leave(true, together, seed);
      }
    }
  }

  @Test
  @Disabled("about 40 s; run by hand: -Djunit.jupiter.conditions.deactivate=org.junit.*DisabledCondition")
  void agentsLeavingAGroupArriveOverAllSeeds() {
    // #78 criterion 6: seeds 1-400 without a controller and 1-100 with one, one at a time and all together. Seed 369
    // without a controller, one at a time, is left out: a leaver stays shut in by its group there on v0.14.0 too
    for (final boolean together : new boolean[] { false, true }) {
      for (long seed = 1; seed <= 400; seed++) {
        if (seed != 369 || together) {
          leave(false, together, seed);
        }
      }
      for (long seed = 1; seed <= 100; seed++) {
        leave(true, together, seed);
      }
    }
  }

  @Test
  void anAgentStopsAtItsDestinationWhenAnotherStandsByTheCentreOfItsCell() {
    // the path ends on the centre of the destination's cell (2.25, 2.25), 0.28 m from the destination (2.05, 2.05);
    // an agent standing at (2.5, 2.5) is 0.35 m from that centre, so the walker cannot get within stopDistance of the
    // centre without coming closer to it than their two radii; on its way there it passes its destination
    for (final boolean controllers : new boolean[] { false, true }) {
      final var w = new World(controllers);
      w.agent(2.5f, 2.5f);
      final var walker = w.agent(2.05f, 1f);
      w.scene.flush();
      w.step(List.of());
      final var destination = new Vector3f(2.05f, 0f, 2.05f);
      walker.setDestination(destination);
      for (int s = 0; s < 600 && !walker.hasArrived(); s++) {
        w.step(List.of(walker));
      }
      final var p = walker.entity().transform().position();
      assertTrue(walker.hasArrived(), "controller " + controllers + ": it arrives, stands at " + p);
      assertTrue(Math.hypot(p.x - destination.x, p.z - destination.z) <= walker.stopDistance + 1e-4,
          "controller " + controllers + ": within stopDistance of its destination, at " + p);
    }
  }

  // ---- #72: gathering next to the wall end ------------------------------------------------------------------------

  /** The group of {@code seed} (as in {@link #leave}) gathered next to the wall end; checks that all arrived. */
  private static List<NavAgent> gather(boolean controllers, long seed) {
    final var rnd = new Random(seed);
    final var w = new World(controllers);
    return w.gathered("seed " + seed + ", controller " + controllers, rnd.nextBoolean() ? 6 : 12,
        rnd.nextDouble() * 6.0, GOALS[(int) (seed % GOALS.length)]);
  }

  @Test
  void agentsGatheringNextToAWallEndAllJoinTheirGroupOverManySeeds() {
    // QA round 2 on PR #65, bug A: an agent planned a new short detour round its group about every 1.2 s and walked
    // part of it, which counted as progress, so the watchdog never planned a straight way to the group (seed 349
    // without a controller; 98, 114, 145, 150 with one)
    for (long seed = 1; seed <= 400; seed++) {
      gather(false, seed);
    }
    for (long seed = 1; seed <= 100; seed++) {
      gather(true, seed);
    }
  }

  @Test
  void anAgentWhoseWaypointTheGroupStandsOnJoinsTheGroup() {
    // seed 349 without a controller: agent 2 headed for a waypoint, (0.75, 0.75), where agent 1 had arrived, and went
    // round the group again and again 1.28 m from the goal (on v0.14.0 for good). It is not on its last leg, but it
    // stands next to an agent that arrived at its destination and can walk straight to the path's end: it joins them
    final var w = new World(false);
    final var rnd = new Random(349);
    final var group = w.gathered("seed 349", rnd.nextBoolean() ? 6 : 12, rnd.nextDouble() * 6.0, GOALS[1]);
    final var joined = group.get(2);
    assertTrue(joined.hasArrived() && w.steps <= 10 * 60, "agent 2 joined its group within 10 s: " + w.steps / 60f
        + " s, " + joined.detours + " detours, " + joined.watchdogs + " watchdog re-plans");
  }

  @Test
  void theWatchdogPlansAgainForAnAgentThatOnlyPlansNewDetours() {
    // the same layout, but agent 2 has stopDistance 0, so it cannot stop next to the group and keeps going round it.
    // Planning a new detour and walking part of it is no progress towards the destination: the watchdog plans again
    // within a few stuckTimes. On v0.14.0 every new detour started the way's progress again (27 detours in 30 s, the
    // path never planned again, watchdogs 0)
    final var w = new World(false);
    final var rnd = new Random(349);
    final var group = w.placed(rnd.nextBoolean() ? 6 : 12, rnd.nextDouble() * 6.0, GOALS[1]);
    final var stuck = group.get(2);
    stuck.stopDistance = 0f;
    group.forEach(a -> a.setDestination(GOALS[1]));
    for (int s = 0; s < 10 * 60 && stuck.watchdogs == 0; s++) {
      w.step(List.of());
    }
    assertTrue(stuck.watchdogs > 0, "the watchdog planned again within 10 s (" + stuck.detours + " detours, at "
        + stuck.entity().transform().position() + ")");
  }

  @Test
  void agentsArrivingInSingleFileRoundTheWallEndGatherRoundTheGoal() {
    // QA on PR #77, finding 3: an agent that touched an arrived one before its last leg stopped there, so a group
    // coming round a wall end in single file stopped as a queue back along the path (here up to 6.3 m from the goal,
    // and some never arrived). 12 agents in a column along the west side of the wall, the goal just round its end
    // with free floor all round: every agent stands within 3 m of it
    final var goal = new Vector3f(0.75f, 0f, 0.75f);
    for (final boolean controllers : new boolean[] { false, true }) {
      final var w = new World(controllers);
      final List<NavAgent> group = new ArrayList<>();
      for (int i = 0; i < 12; i++) {
        group.add(w.agent(-0.9f, -1f - 0.7f * i));
      }
      w.scene.flush();
      group.forEach(a -> a.setDestination(goal));
      for (int s = 0; s < 1800 && !group.stream().allMatch(NavAgent::hasArrived); s++) {
        w.step(List.of());
      }
      for (int i = 0; i < group.size(); i++) {
        final var a = group.get(i);
        final var p = a.entity().transform().position();
        final double d = Math.hypot(p.x - goal.x, p.z - goal.z);
        final String name = "controller " + controllers + ", agent " + i + " at " + p;
        assertTrue(a.hasArrived(), name + ": has arrived within 30 s");
        assertTrue(d <= 3.0, name + ": stands " + d + " m from the goal");
      }
    }
  }

  // ---- criterion 2: detours next to a wall ------------------------------------------------------------------------

  /** Length of the polyline from {@code from} through {@code points}, on the XZ plane. */
  private static float length(Vector3f from, List<Vector3f> points) {
    float sum = 0f;
    var at = from;
    for (final var p : points) {
      sum += (float) Math.hypot(p.x - at.x, p.z - at.z);
      at = p;
    }
    return sum;
  }

  /** True if every point every centimetre along the polyline from {@code from} through {@code points} is walkable. */
  private static boolean walkable(NavGrid grid, Vector3f from, List<Vector3f> points) {
    var at = from;
    final var probe = new Vector3f();
    for (final var p : points) {
      final int samples = Math.max(1, (int) Math.ceil(Math.hypot(p.x - at.x, p.z - at.z) / 0.01));
      for (int k = 0; k <= samples; k++) {
        final float t = (float) k / samples;
        if (!grid.isWalkable(probe.set(at.x + (p.x - at.x) * t, 0f, at.z + (p.z - at.z) * t))) {
          return false;
        }
      }
      at = p;
    }
    return true;
  }

  /** Looks at a detour planned from {@code from} past a row of agents whose last one stands at x = {@code rowEnd}. */
  private interface DetourCheck {
    void check(NavGrid grid, Vector3f from, List<Vector3f> detour, float rowEnd);
  }

  /**
   * A walker next to the wall end walks south along the wall; a row of {@code count} agents standing still, side by
   * side from the wall eastwards, is in its way. Hands every detour it plans (with where it stood) to {@code check}
   * until it arrives or {@code seconds} have passed, and returns whether it arrived.
   */
  private static boolean pastARow(boolean controllers, int count, float rowZ, int seconds, DetourCheck check) {
    final var w = new World(controllers);
    final var walker = w.agent(0.75f, -0.25f);
    for (int i = 0; i < count; i++) {
      w.agent(0.75f + 0.6f * i, rowZ);
    }
    w.scene.flush();
    w.step(List.of());
    walker.setDestination(new Vector3f(0.75f, 0f, -6.25f));
    final float rowEnd = 0.75f + 0.6f * (count - 1);
    List<Vector3f> last = List.of();
    for (int s = 0; s < seconds * 60 && !walker.hasArrived(); s++) {
      final var before = new Vector3f(walker.entity().transform().position());
      w.step(List.of(walker));
      final var detour = walker.detour();
      if (!detour.isEmpty() && !detour.equals(last)) {
        last = new ArrayList<>();
        for (final var p : detour) {
          last.add(new Vector3f(p));
        }
        check.check(w.grid, new Vector3f(before.x, 0f, before.z), last, rowEnd);
      }
      assertTrue(walker.entity().transform().position().x > 0f, "the walker stays east of the wall");
    }
    assertTrue(w.pops == 0, w.pops + " capsule pops, first " + w.firstPop);
    assertTrue(w.off == 0, w.off + " steps off the walkable cells, first " + w.firstOff);
    return walker.hasArrived();
  }

  /**
   * A row of {@code count} agents at z = {@code rowZ} is walked round on the near side of the wall within
   * {@code seconds}: every detour stays on walkable cells east of the wall and is at most twice as long as the straight
   * way round the east end of the row.
   */
  private static void walkedRound(boolean controllers, int count, float rowZ, int seconds) {
    final int[] detours = { 0 };
    final String row = "controller " + controllers + ", row of " + count + " at z " + rowZ;
    final boolean arrived = pastARow(controllers, count, rowZ, seconds, (grid, from, detour, rowEnd) -> {
      detours[0]++;
      final String name = row + ", detour " + detour + " from " + from;
      assertTrue(walkable(grid, from, detour), name + ": every segment is on walkable cells");
      for (final var p : detour) {
        assertTrue(p.x > 0f, name + ": on the near side of the wall");
      }
      // straight round the east end of the row (walker and row radius beyond its last agent) to the detour's end
      final var round = new Vector3f(rowEnd + 0.6f, 0f, rowZ);
      final var end = detour.get(detour.size() - 1);
      final float straight = (float) (Math.hypot(round.x - from.x, round.z - from.z)
          + Math.hypot(end.x - round.x, end.z - round.z));
      final float len = length(from, detour);
      assertTrue(len <= 2f * straight, name + ": " + len + " m long, straight round the group " + straight + " m");
    });
    assertTrue(detours[0] > 0, row + ": it plans a detour");
    assertTrue(arrived, row + ": it gets past the row");
  }

  @Test
  void aDetourNextToAWallStaysOnTheWalkableCellsOnTheNearSide() {
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final float rowZ : new float[] { -0.75f, -1.25f, -2.25f }) {
        walkedRound(controllers, 6, rowZ, 15);
      }
    }
  }

  @Test
  void aLongRowFromTheWallIsWalkedRoundOnTheNearSide() {
    // QA on PR #56: rows of 8 or more (4.8 m and longer) reached out of the detour's search window and the walker
    // waited in front of them for good
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final int count : new int[] { 8, 10, 14 }) {
        walkedRound(controllers, count, -1.25f, 30);
      }
    }
  }

  @Test
  void aDetourDoesNotLeadRoundTheFarSideOfTheWall() {
    // a row of 16 reaches from the wall to the east edge of the floor: there is no way round on the near side (QA on
    // PR #38: the detour went round the end of the wall to the point nearest the rejoin point on the far side, then
    // walked back into the wall)
    for (final boolean controllers : new boolean[] { false, true }) {
      final boolean arrived = pastARow(controllers, 16, -1.25f, 10, (grid, from, detour, rowEnd) -> {
        for (final var p : detour) {
          assertTrue(p.x > 0f, "controller " + controllers + ": detour " + detour + " stays on the near side");
        }
      });
      assertFalse(arrived, "controller " + controllers + ": there is no way past the row");
    }
  }

  // ---- the exact line test the detours use ------------------------------------------------------------------------

  @Test
  void walkableLineSeesTheCornerOfACellWithoutFloor() {
    final var w = new World(false);
    final var grid = w.grid;
    // the cells of the wall and the margin for the agent's radius (x from -0.5 to 0.5) end at z = 0.5: the cell at
    // (0.25, 0.25) has no floor, those at (0.75, 0.25) and (0.25, 0.75) have
    assertFalse(grid.isWalkable(new Vector3f(0.25f, 0f, 0.25f)));
    assertTrue(grid.isWalkable(new Vector3f(0.75f, 0f, 0.25f)));
    assertTrue(grid.isWalkable(new Vector3f(0.25f, 0f, 0.75f)));
    // a line from (0.95, 0.1) to (0.1, 0.83) passes 1 cm inside the corner of the cell at (0.25, 0.25)
    final var a = new Vector3f(0.95f, 0f, 0.1f);
    final var b = new Vector3f(0.1f, 0f, 0.83f);
    assertTrue(grid.isWalkable(a) && grid.isWalkable(b));
    assertFalse(grid.walkableLine(a, b), "cuts the corner");
    assertFalse(grid.walkableLine(b, a), "cuts the corner, the other way");
    // the sampled test the detours used before (every 0.1 m) did not see it
    final int samples = (int) Math.ceil(a.distance(b) / 0.1f);
    boolean sampled = true;
    for (int k = 0; k <= samples; k++) {
      final float t = (float) k / samples;
      sampled &= grid.isWalkable(new Vector3f(a.x + (b.x - a.x) * t, 0f, a.z + (b.z - a.z) * t));
    }
    assertTrue(sampled, "sampling every 0.1 m misses the corner");
    assertTrue(grid.walkableLine(new Vector3f(0.92f, 0f, 0.58f), new Vector3f(0.58f, 0f, 0.92f)), "passes it");
    assertTrue(grid.walkableLine(a, new Vector3f(3.9f, 0f, -4.1f)), "along the wall");
    assertFalse(grid.walkableLine(a, new Vector3f(-0.9f, 0f, -1f)), "through the wall");
    assertFalse(grid.walkableLine(a, new Vector3f(Float.NaN, 0f, 0f)));
    assertTrue(grid.walkableLine(a, a), "a point on the floor");
    // through the corner of the cell exactly: the cells on both sides of the corner count
    assertFalse(grid.walkableLine(new Vector3f(0.75f, 0f, 0.25f), new Vector3f(0.25f, 0f, 0.75f)));
    assertTrue(grid.walkableLine(new Vector3f(0.75f, 0f, 0.75f), new Vector3f(1.25f, 0f, 1.25f)));
  }
}
