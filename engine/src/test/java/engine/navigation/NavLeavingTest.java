package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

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
 * Agents walk round agents standing close to their way, and an agent leaving a gathered group gets out: the group
 * makes room for it if it must (#34).
 */
class NavLeavingTest {
  private static final double DT = 1.0 / 60.0;
  private static final float TOLERANCE = 0.05f;
  /** Where groups gather, as in {@code NavGatheringTest}. */
  private static final Vector3f GOAL = new Vector3f(0.75f, 0f, -0.25f);

  /** One scene with a flat 20 x 20 floor; agents with or without a character controller. */
  private static final class World {
    final PhysicsSystem physics = new PhysicsSystem(new MessageService());
    final Scene scene = new Scene();
    final ComponentUpdateSystem components = new ComponentUpdateSystem();
    final NavGrid grid;
    final boolean controllers;
    final List<NavAgent> agents = new ArrayList<>();
    int steps;

    World(boolean controllers) {
      this.controllers = controllers;
      final var floor = new Entity("floor");
      floor.transform().position().set(0f, -0.5f, 0f);
      floor.add(new BoxCollider(10f, 0.5f, 10f));
      this.scene.add(floor);
      this.scene.flush();
      this.grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -10f, -2f, -10f, 10f, 6f, 10f);
    }

    NavAgent agent(float x, float z, float radius) {
      final var e = new Entity("agent");
      final NavAgent a;
      if (this.controllers) {
        e.transform().position().set(x, 0.6f + radius + 0.01f, z);
        e.add(new CapsuleCollider(radius, 0.6f));
        e.add(new CharacterController());
        a = e.add(new NavAgent(this.grid));
      } else {
        e.transform().position().set(x, 0f, z);
        a = e.add(new NavAgent(this.grid));
        a.radius = radius;
      }
      this.scene.add(e);
      this.agents.add(a);
      return a;
    }

    NavAgent agent(float x, float z) {
      return agent(x, z, 0.3f);
    }

    /** One step at 60 Hz; checks that no two agents overlap and that every agent stands on a walkable cell. */
    void step() {
      this.components.update(this.scene, DT);
      if (this.controllers) {
        this.physics.update(this.scene, DT);
      }
      this.steps++;
      final var probe = new Vector3f();
      for (int i = 0; i < this.agents.size(); i++) {
        final var a = this.agents.get(i);
        final var p = a.entity().transform().position();
        assertTrue(this.grid.isWalkable(probe.set(p.x, 0f, p.z)), "agent " + i + " off the grid at step " + this.steps);
        for (int j = i + 1; j < this.agents.size(); j++) {
          final var b = this.agents.get(j);
          if (!a.avoidOthers && !b.avoidOthers) {
            continue;
          }
          final float d = flatDistance(a, b);
          assertTrue(d >= a.radius + b.radius - TOLERANCE, "agents " + i + " and " + j + " overlap at step "
              + this.steps + ": " + d);
        }
      }
    }

    /** Steps until {@code a} has arrived or {@code seconds} have passed; returns the steps taken. */
    int walk(NavAgent a, double seconds) {
      final int max = (int) Math.ceil(seconds / DT);
      int s = 0;
      while (!a.hasArrived() && s < max) {
        step();
        s++;
      }
      return s;
    }

    /** {@code n} agents 6 m round {@link #GOAL} (the first at {@code offset} radians) gathered there. */
    List<NavAgent> gathered(int n, double offset) {
      final List<NavAgent> group = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        final double angle = Math.PI * 2.0 * i / n + offset;
        group.add(agent(GOAL.x + 6f * (float) Math.cos(angle), GOAL.z + 6f * (float) Math.sin(angle)));
      }
      this.scene.flush();
      group.forEach(a -> a.setDestination(GOAL));
      for (int s = 0; s < 1800 && !group.stream().allMatch(NavAgent::hasArrived); s++) {
        step();
      }
      assertTrue(group.stream().allMatch(NavAgent::hasArrived), "the group gathers");
      return group;
    }
  }

  private static float flatDistance(NavAgent a, NavAgent b) {
    final var p = a.entity().transform().position();
    final var q = b.entity().transform().position();
    return (float) Math.hypot(p.x - q.x, p.z - q.z);
  }

  private static float flatDistance(NavAgent a, Vector3f goal) {
    final var p = a.entity().transform().position();
    return (float) Math.hypot(p.x - goal.x, p.z - goal.z);
  }

  private static Map<NavAgent, Vector3f> positions(List<NavAgent> agents) {
    final Map<NavAgent, Vector3f> map = new HashMap<>();
    agents.forEach(a -> map.put(a, new Vector3f(a.entity().transform().position())));
    return map;
  }

  private static float moved(NavAgent a, Map<NavAgent, Vector3f> before) {
    final var p = before.get(a);
    final var q = a.entity().transform().position();
    return (float) Math.hypot(p.x - q.x, p.z - q.z);
  }

  /** The ring offset of the arrangements reported as shut in (#34), by seed. */
  private static double offset(long seed) {
    return new Random(seed * 7).nextDouble() * 6.0;
  }

  // ---- walking round one standing agent (criteria 1 and 4) ------------------------------------------------------

  @Test
  void walksPastAStandingAgentCloseToItsWay() {
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final float gap : new float[] { 0f, 0.05f, 0.1f, 0.15f }) {
        for (final float side : new float[] { 1f, -1f }) {
          final var w = new World(controllers);
          final var walker = w.agent(-4.25f, 0.25f);
          w.agent(0.25f, 0.25f + side * (0.6f + gap)); // never gets a destination
          w.scene.flush();
          w.step(); // both are in the agent index
          final var goal = new Vector3f(4.25f, 0f, 0.25f);
          walker.setDestination(goal);
          final double limit = 3.0 * flatDistance(walker, goal) / walker.speed;
          w.walk(walker, limit);
          assertTrue(walker.hasArrived() && !walker.hasDestination(), "gap " + gap + " side " + side
              + " controller " + controllers);
        }
      }
    }
  }

  @Test
  void walksOffFromNextToAStandingAgentInItsWay() {
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final float gap : new float[] { 0f, 0.05f, 0.1f, 0.15f }) {
        for (int angle = -90; angle <= 90; angle += 30) {
          final var w = new World(controllers);
          final var walker = w.agent(0.25f, 0.25f);
          final float d = 0.6f + gap;
          final double a = Math.toRadians(angle);
          w.agent(0.25f + d * (float) Math.cos(a), 0.25f + d * (float) Math.sin(a));
          w.scene.flush();
          w.step();
          final var goal = new Vector3f(5.25f, 0f, 0.25f);
          walker.setDestination(goal);
          w.walk(walker, 3.0 * flatDistance(walker, goal) / walker.speed);
          assertTrue(walker.hasArrived(), "gap " + gap + " at " + angle + " degrees, controller " + controllers);
        }
      }
    }
  }

  // ---- leaving a gathered group (criteria 2, 3, 4, 10, 11) ------------------------------------------------------

  /**
   * The agent on the goal of a gathered group of 6 leaves for a point 5 m away; if the others shut it in, they must
   * make room. Returns whether they shut it in.
   */
  private boolean theAgentOnTheGoalLeaves(boolean controllers, double offset) {
    final var w = new World(controllers);
    final var group = w.gathered(6, offset);
    final var leaver = group.stream().min(Comparator.comparing(a -> flatDistance(a, GOAL))).orElseThrow();
    final boolean shutIn = shutIn(w, group, leaver);
    leaver.setDestination(new Vector3f(GOAL.x + 5f, 0f, GOAL.z));
    w.walk(leaver, 10.0);
    assertTrue(leaver.hasArrived(), "out within 10 s, controller " + controllers + ", offset " + offset);
    if (shutIn) {
      assertTrue(group.stream().mapToInt(a -> a.yields).sum() > 0, "shut in: the group made room, controller "
          + controllers + ", offset " + offset);
    }
    return shutIn;
  }

  /**
   * True if {@code leaver} cannot get 3 m away (in any of 8 directions) between the others of {@code group} held
   * still, even coming {@link #TOLERANCE} inside the two radii of each.
   */
  private static boolean shutIn(World w, List<NavAgent> group, NavAgent leaver) {
    final var detour = new Detour(w.grid);
    final var p = leaver.entity().transform().position();
    for (final var a : group) {
      if (a != leaver) {
        final var q = a.entity().transform().position();
        detour.addBlocker(q.x, q.z, leaver.radius + a.radius - TOLERANCE);
      }
    }
    final List<Vector3f> way = new ArrayList<>();
    for (int k = 0; k < 8; k++) {
      final var to = new Vector3f(p.x + 3f * (float) Math.cos(k * Math.PI / 4), 0f,
          p.z + 3f * (float) Math.sin(k * Math.PI / 4));
      if (detour.plan(new Vector3f(p.x, 0f, p.z), to, way) && detour.reached()) {
        return false;
      }
    }
    return true;
  }

  @Test
  void theAgentOnTheGoalOfAGroupOfSixGetsOut() {
    theAgentOnTheGoalLeaves(false, 0.3);
    theAgentOnTheGoalLeaves(true, 0.3);
  }

  @Test
  void theAgentOnTheGoalGetsOutOfGroupsThatShutItIn() {
    // the seeds reported shut in on the ticket, and more: where the agent is shut in, the group must make room
    int shut = 0;
    for (final long seed : new long[] { 18, 19, 21, 22, 35, 37, 40 }) {
      for (final boolean controllers : new boolean[] { false, true }) {
        shut += theAgentOnTheGoalLeaves(controllers, offset(seed)) ? 1 : 0;
      }
    }
    assertTrue(shut >= 2, "some of these groups shut the agent in (" + shut + ")");
  }

  @Test
  void aLeaverWedgedBetweenTwoMembersDoesNotBuzzOnTheSpot() {
    // QA's repro (PR #38): the detour squeezed it between two members it could not pass, and it shook there for ever
    final var w = new World(false);
    final var group = w.gathered(6, 4.474606259696154);
    final var leaver = group.stream().min(Comparator.comparing(a -> flatDistance(a, GOAL))).orElseThrow();
    final double angle = 0.2534578926989762;
    leaver.setDestination(new Vector3f(GOAL.x + 5f * (float) Math.cos(angle), 0f,
        GOAL.z + 5f * (float) Math.sin(angle)));
    w.walk(leaver, 10.0);
    assertTrue(leaver.hasArrived(), "out within 10 s");
  }

  /**
   * Sends a gathered group away one at a time in {@code order} to distinct points round it; checks that each arrives
   * within 10 s and that those making room stay arrived, plan nothing and step at most the walker's diameter + 0.1 m
   * per time they make room. Returns how often agents made room.
   */
  private int leaveOneByOne(boolean controllers, int n, String order, double offset) {
    final var w = new World(controllers);
    final var group = w.gathered(n, offset);
    final List<NavAgent> sorted = new ArrayList<>(group);
    switch (order) {
      case "outermost" -> sorted.sort(Comparator.comparing(a -> -flatDistance(a, GOAL)));
      case "innermost" -> sorted.sort(Comparator.comparing(a -> flatDistance(a, GOAL)));
      default -> Collections.shuffle(sorted, new Random(42));
    }
    final String name = n + " agents, " + order + " first, controller " + controllers;
    for (int k = 0; k < n; k++) {
      final var leaver = sorted.get(k);
      final double angle = Math.PI * 2.0 * k / n;
      final var to = new Vector3f(GOAL.x + 0.5f * Math.round(10f * (float) Math.cos(angle)), 0f,
          GOAL.z + 0.5f * Math.round(10f * (float) Math.sin(angle)));
      final List<NavAgent> staying = sorted.subList(k + 1, n);
      final var before = positions(staying);
      final Map<NavAgent, Integer> plans = new HashMap<>();
      final Map<NavAgent, Integer> yields = new HashMap<>();
      staying.forEach(a -> {
        plans.put(a, a.plans);
        yields.put(a, a.yields);
      });
      leaver.setDestination(to);
      for (int s = 0; s < 600 && !leaver.hasArrived(); s++) {
        w.step();
        for (final var a : staying) {
          assertTrue(a.hasArrived() && !a.hasDestination(), name + ": a member of the group stays arrived");
        }
      }
      assertTrue(leaver.hasArrived(), name + ": number " + k + " gets out within 10 s");
      for (final var a : staying) {
        assertEquals(plans.get(a), a.plans, name + ": making room plans no path");
        final float most = (a.yields - yields.get(a)) * (2f * 0.3f + 0.1f);
        assertTrue(moved(a, before) <= most + 1e-3f, name + ": stepped " + moved(a, before) + " for "
            + (a.yields - yields.get(a)) + " times making room");
      }
    }
    return group.stream().mapToInt(a -> a.yields).sum();
  }

  @Test
  void gatheredGroupsLeaveOneAtATimeInAnyOrder() {
    final long start = System.nanoTime();
    for (final boolean controllers : new boolean[] { false, true }) {
      for (final int n : new int[] { 6, 12 }) {
        for (final String order : new String[] { "outermost", "innermost", "random" }) {
          final int yields = leaveOneByOne(controllers, n, order, 0.3);
          if (n == 12 && order.equals("innermost")) {
            assertTrue(yields > 0, "the agent on the goal is shut in by 12: the group made room");
          }
        }
      }
    }
    final double seconds = (System.nanoTime() - start) / 1e9;
    assertTrue(seconds < 2.0, "12 cases took " + seconds + " s");
  }

  @Test
  void thoseMakingRoomComeToRestOnceTheWalkerIsGone() {
    for (final boolean controllers : new boolean[] { false, true }) {
      final var w = new World(controllers);
      final var group = w.gathered(12, 0.3);
      final var leaver = group.stream().min(Comparator.comparing(a -> flatDistance(a, GOAL))).orElseThrow();
      final int yieldsBefore = group.stream().mapToInt(a -> a.yields).sum();
      leaver.setDestination(new Vector3f(GOAL.x + 5f, 0f, GOAL.z));
      w.walk(leaver, 10.0);
      assertTrue(leaver.hasArrived());
      assertTrue(group.stream().mapToInt(a -> a.yields).sum() > yieldsBefore, "some made room");
      // the walker is 5 m away, beyond everyone's avoidance range: at rest within 2 s
      for (int s = 0; s < 120; s++) {
        w.step();
      }
      final var before = positions(group);
      w.step();
      for (final var a : group) {
        if (a != leaver) {
          assertTrue(moved(a, before) / DT < 0.01, "at rest, controller " + controllers);
          assertTrue(a.hasArrived() && !a.hasDestination());
        }
      }
    }
  }

  // ---- who makes room (criteria 9, 12, 13) ------------------------------------------------------------------------

  @Test
  void aGroupLeftAloneNeverMoves() {
    for (final int n : new int[] { 6, 12 }) {
      final var w = new World(false);
      final var group = w.gathered(n, 0.3);
      final var before = positions(group);
      for (int s = 0; s < 600; s++) {
        w.step();
      }
      for (final var a : group) {
        assertTrue(moved(a, before) <= 0.01f, "moved " + moved(a, before));
      }
    }
  }

  @Test
  void aNewcomerDoesNotShoveTheGroup() {
    for (final int n : new int[] { 6, 12 }) {
      for (final var to : new Vector3f[] { GOAL, new Vector3f(GOAL.x + 0.5f, 0f, GOAL.z) }) {
        final var w = new World(false);
        final var group = w.gathered(n, 0.3);
        final var newcomer = w.agent(GOAL.x - 6f, GOAL.z + 0.5f);
        w.scene.flush();
        w.step();
        final var before = positions(group);
        newcomer.setDestination(to);
        w.walk(newcomer, 3.0 * flatDistance(newcomer, to) / newcomer.speed);
        assertTrue(newcomer.hasArrived(), "the newcomer stops next to the group of " + n);
        for (int s = 0; s < 120; s++) {
          w.step();
        }
        for (final var a : group) {
          assertTrue(moved(a, before) <= 0.05f, "a member moved " + moved(a, before));
          assertEquals(0, a.yields);
        }
      }
    }
  }

  @Test
  void withoutAvoidanceNobodyMakesRoom() {
    // all off: everyone stands on the goal as before, and nobody moves for the one leaving
    final var w = new World(false);
    final List<NavAgent> group = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      final double angle = Math.PI * 2.0 * i / 6 + 0.3;
      final var a = w.agent(GOAL.x + 6f * (float) Math.cos(angle), GOAL.z + 6f * (float) Math.sin(angle));
      a.avoidOthers = false;
      group.add(a);
    }
    w.scene.flush();
    group.forEach(a -> a.setDestination(GOAL));
    for (int s = 0; s < 600; s++) {
      w.step();
    }
    final var before = positions(group);
    group.get(0).setDestination(new Vector3f(GOAL.x + 5f, 0f, GOAL.z));
    w.walk(group.get(0), 10.0);
    assertTrue(group.get(0).hasArrived());
    for (int i = 1; i < group.size(); i++) {
      assertEquals(0f, moved(group.get(i), before), "agent " + i);
      assertEquals(0, group.get(i).yields);
    }
  }

  @Test
  void anArrivedAgentThatDoesNotAvoidDoesNotMakeRoom() {
    final var w = new World(false);
    final var group = w.gathered(12, 0.3);
    final var leaver = group.stream().min(Comparator.comparing(a -> flatDistance(a, GOAL))).orElseThrow();
    group.stream().filter(a -> a != leaver).forEach(a -> a.avoidOthers = false);
    final var before = positions(group);
    leaver.setDestination(new Vector3f(GOAL.x + 5f, 0f, GOAL.z));
    for (int s = 0; s < 600; s++) {
      w.step();
    }
    for (final var a : group) {
      if (a != leaver) {
        assertEquals(0f, moved(a, before));
        assertEquals(0, a.yields);
      }
    }
  }

  // ---- large neighbours (criterion 5) -------------------------------------------------------------------------

  @Test
  void arrivesNextToAMuchLargerAgentOnTheGoal() {
    final var w = new World(false);
    final var goal = new Vector3f(0.25f, 0f, 0.25f);
    final var big = w.agent(0.25f, 0.25f, 2.5f);
    final var walker = w.agent(-6.75f, 0.25f);
    w.scene.flush();
    big.setDestination(goal);
    w.step();
    assertTrue(big.hasArrived());
    walker.setDestination(goal);
    final double limit = 3.0 * flatDistance(walker, goal) / walker.speed;
    w.walk(walker, limit);
    assertTrue(walker.hasArrived(), "arrives within 3x the walking time");
    assertFalse(walker.hasDestination());
    assertTrue(flatDistance(walker, big) <= big.radius + walker.radius + walker.stopDistance + TOLERANCE,
        "next to the large agent");
  }
}
