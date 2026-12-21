package engine.navigation;

import java.util.ArrayList;
import java.util.List;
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
 * A probe, not a check (#84, after QA's probes on PR #83): crowds of avoiding agents cross a layout to spots packed
 * close together on the far side, 20 seeds of 90 s each, with and without a {@link CharacterController}. It prints,
 * per layout and mode, the agents that have not arrived (summed over the seeds), the plans made, and the most plans
 * one agent made in any 1 s and 5 s window. It uses only {@link NavAgent}'s public API and its package-private plan
 * count, so it also runs against older versions of {@code engine.navigation}. Run it by hand:
 *
 * <pre>
 * mvn -q -pl engine test -Dtest=NavPackedSpotsProbeTest \
 *     -Djunit.jupiter.conditions.deactivate=org.junit.*DisabledCondition
 * </pre>
 *
 * Add {@code -Dprobe.layouts=WALKWAY,STAIRS} to run only some layouts and {@code -Dprobe.verbose=true} to list the
 * agents that have not arrived. {@link #agentsThatDoNotAvoidMoveAsBefore} prints a position hash of agents with
 * {@code avoidOthers = false}, to compare two versions.
 *
 * <p>
 * QA's own probe was not committed; this one is built from its description on PR #83. The layouts (see
 * {@link Layout}) all have a floor from x = -20 to 20 and z = -10 to 10 with its top at y = 0. Half of the agents
 * start on the west side (x -14 to -8) and are sent east, the other half the other way; each half is sent to a block
 * of spots {@link Layout#spacing} apart: rows of four across (along z), the first row 7 to 10 m from the middle of the
 * layout, the next ones further out. The walls of the corridor, stairs and walkway layouts are 2 or 3 m high, so on
 * the walkway the platform passes between them through a slot as wide as itself.
 */
@Disabled("a probe that prints numbers, run by hand (see the class description)")
class NavPackedSpotsProbeTest {
  static final double DT = 1.0 / 60.0;
  /** Height of a capsule's origin above the floor when it stands on it (half height + radius + a little). */
  static final float STANDING = 0.6f + 0.3f + 0.01f;
  static final int SEEDS = 20;
  static final int STEPS = 90 * 60;

  /** The layouts of QA's crowd probe on PR #83. */
  enum Layout {
    /** 80 agents swap sides in the open, spots 0.8 m apart. */
    CROWD(80, 0.8f),
    /** As {@link #CROWD}, spots 1.2 m apart. */
    CROWD2(80, 1.2f),
    /** A wall across the floor at x = 0 with a corridor 2 m wide and 10 m long through it; 20 agents. */
    CORRIDOR(20, 0.8f),
    /** As {@link #CORRIDOR}, spots 1.2 m apart. */
    CORRIDOR2(20, 1.2f),
    /** A field of pillars 0.6 m across, 2.5 m apart, from x = -5 to 5; 20 agents. */
    PILLARS(20, 0.8f),
    /**
     * A wall across the floor at x = 0; the only way across is a platform 1 m high and 3 m wide over it (x -3 to 3),
     * with stairs of 1/6 m steps, 0.5 m deep, down both ends; 20 agents.
     */
    STAIRS(20, 0.8f),
    /** As {@link #STAIRS}, the platform and stairs 1.2 m wide: a narrow walkway. */
    WALKWAY(20, 0.8f);

    final int agents;
    final float spacing;

    Layout(int agents, float spacing) {
      this.agents = agents;
      this.spacing = spacing;
    }
  }

  /**
   * One run: agents not arrived after 90 s, plans made, the most plans of one agent in any 1 s / 5 s window, and the
   * agents that arrived more than 1.0 m from their spots (shut out of them, see {@link NavAgent}) and the furthest
   * such distance.
   */
  record Result(int out, int plans, int worst1, int worst5, String worstAgent, List<String> stuck, int far,
      double farthest) {
  }

  /** A layout built in a scene, with its grid and the agents' destinations. */
  static final class Run {
    final PhysicsSystem physics = new PhysicsSystem(new MessageService());
    final Scene scene = new Scene();
    final ComponentUpdateSystem components = new ComponentUpdateSystem();
    final List<NavAgent> agents = new ArrayList<>();
    final List<Vector3f> spots = new ArrayList<>();
    final boolean controllers;
    NavGrid grid;

    Run(Layout layout, boolean controllers, long seed) {
      this.controllers = controllers;
      // scrambled: the first numbers of new Random(seed) are much the same for seeds next to each other
      final var rnd = new Random(seed * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L);
      box(0f, -0.5f, 0f, 20f, 0.5f, 10f);
      switch (layout) {
        case CORRIDOR, CORRIDOR2 -> {
          box(0f, 1f, -6f, 5f, 1f, 5f);
          box(0f, 1f, 6f, 5f, 1f, 5f);
        }
        case PILLARS -> {
          for (float x = -5f; x <= 5.01f; x += 2.5f) {
            for (float z = -7.5f; z <= 7.51f; z += 2.5f) {
              box(x, 1f, z, 0.3f, 1f, 0.3f);
            }
          }
        }
        case STAIRS, WALKWAY -> {
          final float half = layout == Layout.STAIRS ? 1.5f : 0.6f;
          final float wall = (10f - half) * 0.5f;
          box(0f, 1.5f, -half - wall, 0.25f, 1.5f, wall);
          box(0f, 1.5f, half + wall, 0.25f, 1.5f, wall);
          box(0f, 0.5f, 0f, 3f, 0.5f, half);
          for (int i = 1; i <= 5; i++) {
            final float top = 1f - i / 6f;
            final float x = 3.25f + 0.5f * (i - 1);
            box(x, top * 0.5f, 0f, 0.25f, top * 0.5f, half);
            box(-x, top * 0.5f, 0f, 0.25f, top * 0.5f, half);
          }
        }
        default -> {
        }
      }
      this.scene.flush();
      this.grid = NavGrid.bake(this.physics, this.scene, new NavGrid.Settings(), -20f, -2f, -10f, 20f, 6f, 10f);
      final int half = layout.agents / 2;
      for (int side = 0; side < 2; side++) {
        final float dir = side == 0 ? 1f : -1f; // west half goes east (+x)
        final var centre = new Vector3f(dir * (7f + rnd.nextFloat() * 3f), 0f, (rnd.nextFloat() - 0.5f) * 4f);
        final List<Vector3f> block = new ArrayList<>();
        for (int i = 0; block.size() < half; i++) {
          final int row = i / 4;
          final int col = i % 4;
          final var p = new Vector3f(centre.x + dir * row * layout.spacing, 0f,
              centre.z + (col - 1.5f) * layout.spacing);
          if (this.grid.isWalkable(p)) {
            block.add(p);
          }
        }
        for (int i = 0; i < half; i++) {
          final var p = new Vector3f();
          do {
            p.set(-dir * (8f + rnd.nextFloat() * 6f), 0f, (rnd.nextFloat() - 0.5f) * 14f);
          } while (!this.grid.isWalkable(p) || tooClose(p));
          addAgent(p);
          this.spots.add(block.get(i));
        }
      }
      this.scene.flush();
    }

    private void box(float x, float y, float z, float hx, float hy, float hz) {
      final var e = new Entity("box");
      e.transform().position().set(x, y, z);
      e.add(new BoxCollider(hx, hy, hz));
      this.scene.add(e);
    }

    private boolean tooClose(Vector3f p) {
      for (final var a : this.agents) {
        final var q = a.entity().transform().position();
        if (Math.hypot(q.x - p.x, q.z - p.z) < 0.7) {
          return true;
        }
      }
      return false;
    }

    private void addAgent(Vector3f p) {
      final var e = new Entity("agent");
      final NavAgent a;
      if (this.controllers) {
        e.transform().position().set(p.x, STANDING, p.z);
        e.add(new CapsuleCollider(0.3f, 0.6f));
        e.add(new CharacterController());
        a = e.add(new NavAgent(this.grid));
      } else {
        e.transform().position().set(p.x, 0f, p.z);
        a = e.add(new NavAgent(this.grid));
        a.radius = 0.3f;
      }
      this.scene.add(e);
      this.agents.add(a);
    }

    /** Sends every agent to its spot and runs up to {@code steps} steps or until all have arrived. */
    Result go(int steps) {
      for (int i = 0; i < this.agents.size(); i++) {
        this.agents.get(i).setDestination(this.spots.get(i));
      }
      final int n = this.agents.size();
      final int w1 = (int) Math.round(1.0 / DT);
      final int w5 = (int) Math.round(5.0 / DT);
      final int[][] history = new int[n][w5 + 1];
      int worst1 = 0;
      int worst5 = 0;
      String worstAgent = "";
      for (int s = 0; s < steps && !this.agents.stream().allMatch(NavAgent::hasArrived); s++) {
        this.components.update(this.scene, DT);
        if (this.controllers) {
          this.physics.update(this.scene, DT);
        }
        for (int i = 0; i < n; i++) {
          final int plans = this.agents.get(i).plans;
          final int[] h = history[i];
          h[s % h.length] = plans;
          worst1 = Math.max(worst1, plans - (s >= w1 ? h[(s - w1) % h.length] : 0));
          final int in5 = plans - (s >= w5 ? h[(s - w5) % h.length] : 0);
          if (in5 > worst5) {
            worst5 = in5;
            worstAgent = String.format("agent %d, %.1f s", i, s * DT);
          }
        }
      }
      int out = 0;
      int plans = 0;
      int far = 0;
      double farthest = 0.0;
      final List<String> stuck = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        final var a = this.agents.get(i);
        plans += a.plans;
        if (a.hasArrived()) {
          final var p = a.entity().transform().position();
          final var spot = this.spots.get(i);
          final double off = Math.hypot(p.x - spot.x, p.z - spot.z);
          far += off > 1.0 ? 1 : 0;
          farthest = Math.max(farthest, off);
        } else {
          out++;
          final var p = a.entity().transform().position();
          final var spot = this.spots.get(i);
          stuck.add(String.format("agent %d at (%.2f, %.2f) %.2f m from its spot, %d plans", i, p.x, p.z,
              Math.hypot(p.x - spot.x, p.z - spot.z), a.plans));
        }
      }
      return new Result(out, plans, worst1, worst5, worstAgent, stuck, far, farthest);
    }
  }

  static Result run(Layout layout, boolean controllers, long seed) {
    return new Run(layout, controllers, seed).go(STEPS);
  }

  @Test
  void packedSpotsAcrossEachLayout() {
    final String only = System.getProperty("probe.layouts", "");
    final boolean verbose = Boolean.getBoolean("probe.verbose");
    for (final var layout : Layout.values()) {
      if (!only.isEmpty() && !List.of(only.split(",")).contains(layout.name())) {
        continue;
      }
      for (final boolean controllers : new boolean[] { false, true }) {
        int out = 0;
        int plans = 0;
        int worst1 = 0;
        int worst5 = 0;
        int far = 0;
        double farthest = 0.0;
        String worstAt = "";
        final List<String> seeds = new ArrayList<>();
        for (long seed = 1; seed <= SEEDS; seed++) {
          final var r = run(layout, controllers, seed);
          out += r.out();
          plans += r.plans();
          worst1 = Math.max(worst1, r.worst1());
          far += r.far();
          farthest = Math.max(farthest, r.farthest());
          if (r.worst5() > worst5) {
            worst5 = r.worst5();
            worstAt = "seed " + seed + " " + r.worstAgent();
          }
          if (r.out() > 0) {
            seeds.add(seed + " (" + r.out() + ")");
            if (verbose) {
              System.out.println("  " + layout + " controller " + controllers + " seed " + seed + ": " + r.stuck());
            }
          }
        }
        System.out.printf(
            "%-9s controller %-5b: %3d of %4d not arrived, %6d plans, worst 1 s / 5 s %d / %d (%s), arrived over 1 m"
                + " from the spot %d (furthest %.2f m), seeds %s%n",
            layout, controllers, out, layout.agents * SEEDS, plans, worst1, worst5, worstAt, far, farthest, seeds);
      }
    }
  }

  /**
   * Agents with {@code avoidOthers = false} on each layout: prints a hash of every agent's position at every step
   * (seeds 1-3, 30 s), to compare with another version of {@code engine.navigation}.
   */
  @Test
  void agentsThatDoNotAvoidMoveAsBefore() {
    for (final boolean controllers : new boolean[] { false, true }) {
      long hash = 1125899906842597L;
      for (final var layout : Layout.values()) {
        for (long seed = 1; seed <= 3; seed++) {
          final var run = new Run(layout, controllers, seed);
          for (int i = 0; i < run.agents.size(); i++) {
            run.agents.get(i).avoidOthers = false;
            run.agents.get(i).setDestination(run.spots.get(i));
          }
          for (int s = 0; s < 30 * 60; s++) {
            run.components.update(run.scene, DT);
            if (controllers) {
              run.physics.update(run.scene, DT);
            }
            for (final var a : run.agents) {
              final var p = a.entity().transform().position();
              hash = 31 * hash + Float.floatToIntBits(p.x);
              hash = 31 * hash + Float.floatToIntBits(p.y);
              hash = 31 * hash + Float.floatToIntBits(p.z);
            }
          }
        }
      }
      System.out.printf("avoidOthers false, controller %b: position hash %016x%n", controllers, hash);
    }
  }
}
