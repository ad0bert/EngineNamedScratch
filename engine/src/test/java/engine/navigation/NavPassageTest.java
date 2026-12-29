package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import engine.ecs.ComponentUpdateSystem;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;
import engine.physics.PhysicsSystem;

/**
 * Avoiding agents going opposite ways through a passage pass each other head-on (#119, QA on PR #117): an open floor,
 * two walls 2 m high forming a straight slot 6 m long (x -3 to 3), agents of radius 0.3 m. In a slot 1.2 m wide two
 * capsules fit side by side; one gives way so the other gets past. A slot 1.0 m wide fits only one: there agents must
 * never be pushed into a wall or off the walkable cells.
 *
 * <p>
 * The slot two capsules wide is tested with the grid's default cells (0.5 m: the slot is two cells wide, and with the
 * slot centred on a cell edge two controller agents walk its two lanes almost abreast, QA round 1 on PR #144) and with
 * cells of 0.4 m, and with the agents shifted sideways across it.
 */
class NavPassageTest {
  private static final double DT = 1.0 / 60.0;
  /** Height of a capsule's origin above the floor when it stands on it (half height + radius + a little). */
  private static final float STANDING = 0.6f + 0.3f + 0.01f;
  private static final float SLOT_HALF_LENGTH = 3f;
  /**
   * z of the middle spot. With cells of 0.4 m the spots (x = +-11, z = 0.2 + k * 1.2) are on cell centres. The grid
   * ends a path on the centre of the destination's cell, up to half a cell's diagonal from the destination, and an
   * agent arrives within stopDistance of that point: on centres, "within stopDistance of the spot" checks the passage,
   * not where the grid ends paths. With the default cells of 0.5 m the spots are on cell edges, so there an agent must
   * arrive within stopDistance and half a cell's diagonal (0.35 m) of its spot (see {@link #slack}).
   */
  private static final float SPOT_Z = 0.2f;

  private PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private Scene scene = new Scene();
  private ComponentUpdateSystem components = new ComponentUpdateSystem();
  private final List<NavAgent> agents = new ArrayList<>();
  private final List<Vector3f> spots = new ArrayList<>();
  private NavGrid grid;
  private boolean controllers;
  /** How much further from its spot than stopDistance an agent may arrive (where the grid ends its path). */
  private float slack;
  /** Whether {@link #check} also records agents off the walkable cells (not where the slot is off the cell rows). */
  private boolean checkCells = true;
  /** Middle (z) and half width of the slot. */
  private float slotZ;
  private float slotHalf;
  /** Problems seen while running: an agent off the walkable cells or inside a wall. */
  private final List<String> faults = new ArrayList<>();

  private void box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
  }

  /**
   * The floor (x -16 to 16, z -8 to 8, top at y = 0) and a wall across it at x -3 to 3 with a slot {@code width} wide
   * round z = {@code middle}, and the grid with cells {@code cell} wide (their edges on multiples of it).
   */
  private void slot(float width, float middle, float cell) {
    this.physics = new PhysicsSystem(new MessageService());
    this.scene = new Scene();
    this.components = new ComponentUpdateSystem();
    this.agents.clear();
    this.spots.clear();
    this.faults.clear();
    // on cells of 0.4 m the spots used here are cell centres; on others, up to half a cell's diagonal from one
    this.slack = Math.abs(cell - 0.4f) < 1e-4f ? 0f : cell * (float) Math.sqrt(0.5);
    this.slotZ = middle;
    this.slotHalf = width * 0.5f;
    box(0f, -0.5f, 0f, 16f, 0.5f, 8f);
    final float north = middle + this.slotHalf;
    final float south = middle - this.slotHalf;
    box(0f, 1f, (north + 8f) * 0.5f, SLOT_HALF_LENGTH, 1f, (8f - north) * 0.5f);
    box(0f, 1f, (south - 8f) * 0.5f, SLOT_HALF_LENGTH, 1f, (south + 8f) * 0.5f);
    this.scene.flush();
    final var settings = new NavGrid.Settings();
    settings.cellSize = cell;
    this.grid = NavGrid.bake(this.physics, this.scene, settings, -16f, -2f, -8f, 16f, 6f, 8f);
  }

  private NavAgent agent(float x, float z, Vector3f spot) {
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
    this.agents.add(a);
    this.spots.add(spot);
    return a;
  }

  /** Sends every agent to its spot and runs up to {@code seconds} or until all have arrived. */
  private void run(double seconds) {
    this.scene.flush();
    for (int i = 0; i < this.agents.size(); i++) {
      this.agents.get(i).setDestination(this.spots.get(i));
    }
    for (int s = 0; s < Math.round(seconds / DT) && !this.agents.stream().allMatch(NavAgent::hasArrived); s++) {
      this.components.update(this.scene, DT);
      if (this.controllers) {
        this.physics.update(this.scene, DT);
      }
      check(s);
    }
  }

  /**
   * Records an agent that stands off the walkable cells or (with a character controller) whose capsule reaches into a
   * wall of the slot. An agent without a body moves its position along the floors and keeps it on walkable cells; the
   * grid's cells round a wall are walkable where an agent of the grid's radius fits at their centre, so such an agent
   * may stand up to half a cell nearer a wall than its radius (as on master), and only the walkable cells are checked.
   */
  private void check(int step) {
    for (int i = 0; i < this.agents.size(); i++) {
      final var p = this.agents.get(i).entity().transform().position();
      if (this.controllers && Math.abs(p.x) < SLOT_HALF_LENGTH) {
        // inside the slot: the capsule keeps clear of both walls (1 cm for the controller's skin)
        final float in = Math.abs(p.z - this.slotZ) + 0.3f - this.slotHalf;
        if (in > 0.01f) {
          this.faults.add(String.format("agent %d %.3f m into a wall at %.2f s", i, in, step * DT));
        }
      }
      final var feet = new Vector3f(p.x, 0f, p.z);
      if (this.checkCells && !this.grid.isWalkable(feet)) {
        this.faults.add(String.format("agent %d off the walkable cells at (%.2f, %.2f) at %.2f s", i, p.x, p.z,
            step * DT));
      }
    }
  }

  private List<String> notArrived() {
    final List<String> bad = new ArrayList<>();
    for (int i = 0; i < this.agents.size(); i++) {
      final var a = this.agents.get(i);
      final var p = a.entity().transform().position();
      final var spot = this.spots.get(i);
      final double off = Math.hypot(p.x - spot.x, p.z - spot.z);
      if (!a.hasArrived() || off > a.stopDistance + this.slack + 1e-3) {
        bad.add(String.format("agent %d at (%.2f, %.2f) %.2f m from its spot, arrived %b, %d plans", i, p.x, p.z, off,
            a.hasArrived(), a.plans));
      }
    }
    return bad;
  }

  @ParameterizedTest(name = "controller {0}, cells {1} m")
  @CsvSource({ "false, 0.5", "true, 0.5", "false, 0.4", "true, 0.4" })
  void threeAgentsFromEachSidePassThroughASlotTwoCapsulesWide(boolean controller, float cell) {
    this.controllers = controller;
    slot(1.2f, 0f, cell);
    for (int i = 0; i < 3; i++) {
      final float z = SPOT_Z + (i - 1) * 1.2f;
      agent(-6f - 0.5f * i, z, new Vector3f(SLOT_HALF_LENGTH + 8f, 0f, z));
      agent(6f + 0.5f * i, z, new Vector3f(-SLOT_HALF_LENGTH - 8f, 0f, z));
    }
    run(60.0);
    final var bad = notArrived();
    assertTrue(bad.isEmpty(), "after 60 s: " + bad);
    assertTrue(this.faults.isEmpty(), "faults: " + this.faults.subList(0, Math.min(5, this.faults.size())));
  }

  @ParameterizedTest(name = "controller {0}, cells {1} m")
  @CsvSource({ "false, 0.5", "true, 0.5", "false, 0.4", "true, 0.4" })
  void twoAgentsMeetingInTheMiddleOfASlotTwoCapsulesWidePass(boolean controller, float cell) {
    this.controllers = controller;
    slot(1.2f, 0f, cell);
    // the same distance from the middle of the slot: they meet at x = 0
    agent(-6f, SPOT_Z, new Vector3f(SLOT_HALF_LENGTH + 8f, 0f, SPOT_Z));
    agent(6f, SPOT_Z, new Vector3f(-SLOT_HALF_LENGTH - 8f, 0f, SPOT_Z));
    run(60.0);
    final var bad = notArrived();
    assertTrue(bad.isEmpty(), "after 60 s: " + bad);
    for (int i = 0; i < 2; i++) {
      assertTrue(this.agents.get(i).plans <= 20, "agent " + i + " planned " + this.agents.get(i).plans + " times");
    }
    assertTrue(this.faults.isEmpty(), "faults: " + this.faults.subList(0, Math.min(5, this.faults.size())));
  }

  @ParameterizedTest(name = "controller {0}")
  @ValueSource(booleans = { false, true })
  void agentsMeetingInASlotOneCapsuleWideAreNeverPushedIntoAWallOrOffTheGrid(boolean controller) {
    this.controllers = controller;
    // 1.0 m wide round the middle of a row of cells: one cell wide
    slot(1.0f, 0.25f, 0.5f);
    agent(-6f, 0.25f, new Vector3f(SLOT_HALF_LENGTH + 8f, 0f, 0.25f));
    agent(6f, 0.25f, new Vector3f(-SLOT_HALF_LENGTH - 8f, 0f, 0.25f));
    run(30.0);
    assertTrue(this.faults.isEmpty(), "faults: " + this.faults.subList(0, Math.min(5, this.faults.size())));
  }

  /**
   * QA's sideways sweep (round 1 on PR #144): agents with character controllers, default cells of 0.5 m, the slot 1.2 m
   * wide centred at z = 0, 0.1, 0.2 and 0.25 (on a cell edge, a quarter cell off it, and a cell centre), and the agents'
   * rows shifted across it in steps of 0.15 m: 32 positions, one agent from each side or three (rows 1.2 m apart, as in
   * {@link #threeAgentsFromEachSidePassThroughASlotTwoCapsulesWide}). In each, all arrive within 60 s, and no capsule
   * goes into a wall of the slot. (Where the slot is not centred on a cell edge only one row of its cells is walkable,
   * as a capsule fits at its cells' centres only there, though two capsules fit in the slot: a capsule in the slot's
   * other half is then off the walkable cells but clear of the walls, so only the walls are checked here.)
   */
  @ParameterizedTest(name = "{0} from each side")
  @ValueSource(ints = { 1, 3 })
  void agentsShiftedSidewaysAcrossASlotTwoCapsulesWidePass(int perSide) {
    this.controllers = true;
    this.checkCells = false;
    final List<String> failed = new ArrayList<>();
    for (final float middle : new float[] { 0f, 0.1f, 0.2f, 0.25f }) {
      for (int k = 0; k < 8; k++) {
        final float shift = k * 0.15f;
        slot(1.2f, middle, 0.5f);
        for (int i = 0; i < perSide; i++) {
          final float z = middle + shift - 0.6f + (perSide == 1 ? 0f : (i - 1) * 1.2f);
          agent(-6f - 0.5f * i, z, new Vector3f(SLOT_HALF_LENGTH + 8f, 0f, z));
          agent(6f + 0.5f * i, z, new Vector3f(-SLOT_HALF_LENGTH - 8f, 0f, z));
        }
        run(60.0);
        final long out = this.agents.stream().filter(a -> !a.hasArrived()).count();
        if (out > 0 || !this.faults.isEmpty()) {
          failed.add(String.format("slot at z = %.2f, rows shifted %.2f m: %d not arrived, faults %s", middle, shift,
              out, this.faults.subList(0, Math.min(2, this.faults.size()))));
        }
      }
    }
    assertTrue(failed.isEmpty(), failed.size() + " of 32 positions failed: " + failed);
  }

  /**
   * The walkway of {@link NavPackedSpotsProbeTest} with character controllers, seed 41: two controller agents met
   * abreast in the middle of the walkway (1.2 m wide) and stayed there in round 1 on PR #144. All 20 arrive in 90 s.
   */
  @Test
  void walkwaySeed41WithControllersAllArrive() {
    final var run = new NavPackedSpotsProbeTest.Run(NavPackedSpotsProbeTest.Layout.WALKWAY, true, 41);
    final var result = run.go(NavPackedSpotsProbeTest.STEPS);
    assertEquals(0, result.out(), "not arrived: " + result.stuck());
  }
}
