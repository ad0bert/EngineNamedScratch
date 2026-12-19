package engine.physics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * A character controller lands on a walkable slope while it walks up it (#110, reported in #109). The cause was the
 * "going up" test of the ground probe: it looked at the velocity after the slide, and sliding along a slope that rises
 * in the walking direction turns the fall into a velocity up the slope, so the character slid up the slope "in the
 * air". The probe now asks whether the character was rising before the slide (a jump, or rising in the air), and
 * a slide in the air no longer adds upward speed, so brushing the slope while still rising does not keep it rising.
 */
class CharacterControllerSlopeTest {
  private static final float DT = 1f / 60f;
  private static final float RISE = 0.3f; // metres per metre, along +x
  private static final float RUN = 8.5f;
  private static final float GRAVITY_SCALE = 2.6f;
  /** Capsule radius + half height: from the entity's position to the bottom of the capsule. */
  private static final float FOOT = 0.9f;

  enum Ground {
    BOX, HEIGHTFIELD, MESH
  }

  /** A static slope rising {@code rise} m per metre along +x, through the origin. */
  private static Entity slope(Ground kind, float rise) {
    final var e = new Entity("slope");
    switch (kind) {
      case BOX -> {
        final float t = (float) Math.atan(rise);
        // the top face (half thickness 0.5) through the origin
        e.transform().position().set((float) Math.sin(t) * 0.5f, -(float) Math.cos(t) * 0.5f, 0f);
        e.transform().setEulerDegrees(0f, 0f, (float) Math.toDegrees(t));
        e.add(new BoxCollider(20f, 0.5f, 10f));
      }
      case HEIGHTFIELD -> {
        final int columns = 41;
        final int rows = 21;
        final float[] heights = new float[columns * rows];
        for (int r = 0; r < rows; r++) {
          for (int c = 0; c < columns; c++) {
            heights[r * columns + c] = rise * (c - 20);
          }
        }
        e.transform().position().set(-20f, 0f, -10f);
        e.add(new HeightfieldCollider(columns, rows, 1f, heights));
      }
      case MESH -> e.add(new MeshCollider(new float[] {
          -20f, -20f * rise, -10f, //
          -20f, -20f * rise, 10f, //
          20f, 20f * rise, 10f, //
          20f, 20f * rise, -10f }, new int[] { 0, 1, 2, 0, 2, 3 }));
    }
    return e;
  }

  private record World(PhysicsSystem physics, Scene scene, Entity character, CharacterController controller) {
    void step() {
      this.physics.update(this.scene, DT);
    }
  }

  /** The character's capsule bottom {@code height} m above the slope at x = {@code x}, walking at (wx, wz). */
  private static World world(Ground kind, float rise, float x, float height, float wx, float wz) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    scene.add(slope(kind, rise));
    final var e = new Entity("character");
    e.transform().position().set(x, rise * x + FOOT + height, 0f);
    e.add(new CapsuleCollider(0.3f, 0.6f));
    final var c = e.add(new CharacterController());
    c.gravityScale = GRAVITY_SCALE;
    c.walk(wx, wz);
    scene.add(e);
    scene.flush();
    return new World(physics, scene, e, c);
  }

  /**
   * Falls from 0.5 m onto the slope walking at (wx, wz): grounded at the latest on the second step after the first
   * one with {@link CharacterController#BELOW}, never moving up while grounded, and still grounded 20 steps later.
   */
  private static void landsOnSlope(Ground kind, float wx, float wz) {
    final var w = world(kind, RISE, 0f, 0.5f, wx, wz);
    final var c = w.controller();
    final String what = kind + " walking (" + wx + ", " + wz + ")";
    int firstBelow = -1;
    int landed = -1;
    for (int step = 1; step <= 60; step++) {
      w.step();
      if (firstBelow < 0 && (c.collisionFlags() & CharacterController.BELOW) != 0) {
        firstBelow = step;
      }
      if (c.isGrounded()) {
        if (landed < 0) {
          landed = step;
        }
        assertTrue(c.velocity.y <= 0f, what + ": velocity.y " + c.velocity.y + " while grounded at step " + step);
      } else if (landed > 0 && step <= landed + 20) {
        fail(what + ": landed at step " + landed + " but airborne again at step " + step);
      }
      if (firstBelow > 0 && step == firstBelow + 2 && landed < 0) {
        final var p = w.character().transform().position();
        fail(what + ": touched the slope at step " + firstBelow + " but not grounded at step " + step + " (y "
            + p.y + " above slope " + (p.y - FOOT - RISE * p.x) + ", velocity.y " + c.velocity.y + ")");
      }
    }
    assertTrue(firstBelow > 0, what + ": never touched the slope");
    assertTrue(landed > 0, what + ": never landed");
  }

  @Test
  void landsWalkingUphillOnABoxRamp() {
    landsOnSlope(Ground.BOX, RUN, 0f);
  }

  @Test
  void landsWalkingUphillOnAHeightfield() {
    landsOnSlope(Ground.HEIGHTFIELD, RUN, 0f);
  }

  @Test
  void landsWalkingUphillOnAMesh() {
    landsOnSlope(Ground.MESH, RUN, 0f);
  }

  @Test
  void landsWalkingDownhillSidewaysOrStandingStill() {
    for (final var kind : Ground.values()) {
      landsOnSlope(kind, -RUN, 0f);
      landsOnSlope(kind, 0f, RUN);
      landsOnSlope(kind, 0f, -RUN);
      landsOnSlope(kind, 0f, 0f);
    }
  }

  /** Lands walking uphill, then waits until it has stood for a few steps. */
  private static World groundedUphill(Ground kind) {
    final var w = world(kind, RISE, -5f, 0.5f, RUN, 0f);
    int grounded = 0;
    for (int step = 0; step < 60 && grounded < 5; step++) {
      w.step();
      grounded = w.controller().isGrounded() ? grounded + 1 : 0;
    }
    assertTrue(grounded >= 5, kind + ": did not stand on the slope");
    return w;
  }

  @Test
  void jumpsOffTheSlopeFacingUphill() {
    for (final var kind : Ground.values()) {
      final var w = groundedUphill(kind);
      final var c = w.controller();
      c.jump(6f);
      w.step();
      assertFalse(c.isGrounded(), kind + ": still grounded after the jump step");
      assertTrue(c.velocity.y > 0f, kind + ": velocity.y " + c.velocity.y + " after the jump step");
      for (int step = 2; step < 60 && c.velocity.y > 0f; step++) {
        w.step();
        if (c.velocity.y > 0f) {
          assertFalse(c.isGrounded(), kind + ": grounded while rising at step " + step + " of the jump");
        }
      }
    }
  }

  /**
   * A small jump walking uphill: the slope rises faster (2.55 m/s) than the jump, so the capsule brushes it while it
   * still rises. It is not grounded in any step that started rising, and once the jump's rise is spent it lands within
   * a few steps instead of sliding on up the slope in the air.
   */
  @Test
  void risingCharacterBrushingTheSlopeIsNotGrounded() {
    for (final var kind : Ground.values()) {
      final var w = groundedUphill(kind);
      final var c = w.controller();
      c.jump(2f);
      boolean brushed = false;
      int riseSpent = -1;
      int landed = -1;
      float vy = 2f; // the jump step's vertical velocity before its slide
      for (int step = 1; step <= 60 && landed < 0; step++) {
        w.step();
        brushed |= (c.collisionFlags() & CharacterController.BELOW) != 0;
        if (vy > 1e-3f) {
          assertFalse(c.isGrounded(), kind + ": grounded at step " + step + " while rising (" + vy + " m/s)");
        } else if (riseSpent < 0) {
          riseSpent = step;
        }
        if (c.isGrounded()) {
          landed = step;
          assertTrue(c.velocity.y <= 0f, kind + ": velocity.y " + c.velocity.y + " while grounded");
        }
        vy = c.velocity.y + w.physics().gravity.y * GRAVITY_SCALE * DT;
      }
      assertTrue(brushed, kind + ": never touched the slope while rising");
      // 2 m/s against 9.81 * 2.6 m/s^2: the rise is spent after about 5 steps
      assertTrue(riseSpent > 0 && riseSpent <= 8, kind + ": still rising at step 8 (velocity.y " + c.velocity.y + ")");
      assertTrue(landed > 0 && landed <= riseSpent + 2,
          kind + ": rise spent at step " + riseSpent + " but landed at step " + landed + " (velocity.y "
              + c.velocity.y + ", flags " + c.collisionFlags() + ")");
    }
  }

  /** Steps a standing character on {@code kind} at {@code hz} until grounded 5 steps in a row. */
  private static void stand(PhysicsSystem physics, Scene scene, CharacterController c, float dt, String what) {
    int grounded = 0;
    for (int step = 0; step < 300 && grounded < 5; step++) {
      physics.update(scene, dt);
      grounded = c.isGrounded() ? grounded + 1 : 0;
    }
    assertTrue(grounded >= 5, what + ": did not stand");
  }

  /**
   * A small hop while running uphill on the slope, at 30, 60 and 144 Hz and two speeds: lands at the latest two steps
   * after the hop's rise is spent.
   */
  @Test
  void smallHopWhileRunningUphillLands() {
    for (final var kind : Ground.values()) {
      for (final int hz : new int[] { 30, 60, 144 }) {
        for (final float run : new float[] { 4f, RUN }) {
          for (final float hop : new float[] { 0.5f, 2f }) {
            final float dt = 1f / hz;
            final var w = world(kind, RISE, -5f, 0.05f, run, 0f);
            final var c = w.controller();
            final String what = kind + " " + hz + " Hz run " + run + " hop " + hop;
            stand(w.physics(), w.scene(), c, dt, what);
            assertTrue(c.jump(hop), what + ": jump refused");
            final float g = -w.physics().gravity.y * GRAVITY_SCALE;
            final int bound = (int) Math.ceil(hop / g / dt) + 3; // rise spent, then at most two steps
            int landed = -1;
            for (int step = 1; step <= hz && landed < 0; step++) {
              w.physics().update(w.scene(), dt);
              if (c.isGrounded()) {
                landed = step;
              }
            }
            assertTrue(landed > 0 && landed <= bound, what + ": landed at step " + landed + ", expected at most "
                + bound + " (velocity.y " + c.velocity.y + ")");
          }
        }
      }
    }
  }

  /**
   * Flat ground for x &lt; 0 and a ramp rising {@code rise} m per metre along +x from x = 0, its top surface through the
   * origin.
   */
  private static void rampFoot(Scene scene, Ground kind, float rise) {
    switch (kind) {
      case BOX -> {
        final var floor = new Entity("floor");
        floor.transform().position().set(-10f, -0.5f, 0f);
        floor.add(new BoxCollider(10f, 0.5f, 10f));
        scene.add(floor);
        scene.add(slope(Ground.BOX, rise)); // below the floor for x < 0
      }
      case HEIGHTFIELD -> {
        final int columns = 61;
        final int rows = 21;
        final float[] heights = new float[columns * rows];
        for (int r = 0; r < rows; r++) {
          for (int c = 0; c < columns; c++) {
            heights[r * columns + c] = rise * Math.max(0, c - 20);
          }
        }
        final var e = new Entity("ramp");
        e.transform().position().set(-20f, 0f, -10f);
        e.add(new HeightfieldCollider(columns, rows, 1f, heights));
        scene.add(e);
      }
      case MESH -> {
        final var e = new Entity("ramp");
        e.add(new MeshCollider(new float[] {
            -20f, 0f, -10f, //
            -20f, 0f, 10f, //
            0f, 0f, 10f, //
            0f, 0f, -10f, //
            40f, 40f * rise, 10f, //
            40f, 40f * rise, -10f }, new int[] { 0, 1, 2, 0, 2, 3, 3, 2, 4, 3, 4, 5 }));
        scene.add(e);
      }
    }
  }

  /**
   * Running at 8.5 m/s, a jump from flat ground just before the foot of an uphill ramp (several heights, 30, 60 and 144
   * Hz): lands on the ramp no later than the same jump on flat ground would (plus 0.1 s), instead of running up the
   * ramp in the air.
   */
  @Test
  void jumpJustBeforeTheFootOfARampLands() {
    final float g = 9.81f * GRAVITY_SCALE;
    for (final var kind : Ground.values()) {
      for (final int hz : new int[] { 30, 60, 144 }) {
        for (final float jump : new float[] { 3f, 4.5f, 6f }) {
          for (final float before : new float[] { 0f, 0.25f, 0.5f, 1f }) {
            final float dt = 1f / hz;
            final var physics = new PhysicsSystem(new MessageService());
            final var scene = new Scene();
            rampFoot(scene, kind, RISE);
            final var e = new Entity("character");
            e.transform().position().set(-6f, FOOT + 0.01f, 0f);
            e.add(new CapsuleCollider(0.3f, 0.6f));
            final var c = e.add(new CharacterController());
            c.gravityScale = GRAVITY_SCALE;
            scene.add(e);
            scene.flush();
            final String what = kind + " " + hz + " Hz jump " + jump + " at " + before + " m before the ramp";
            stand(physics, scene, c, dt, what);
            c.walk(RUN, 0f);
            final var p = e.transform().position();
            for (int step = 0; step < 300 && p.x < -before - 0.3f; step++) {
              physics.update(scene, dt);
            }
            assertTrue(c.isGrounded(), what + ": not running on the floor before the jump");
            assertTrue(c.jump(jump), what + ": jump refused");
            final float flat = 2f * jump / g + 0.1f;
            float air = 0f;
            boolean landed = false;
            for (int step = 0; step < 2 * hz && !landed; step++) {
              physics.update(scene, dt);
              landed = c.isGrounded();
              if (!landed) {
                air += dt;
              }
            }
            assertTrue(landed && air <= flat, what + ": airborne " + air + " s, a flat jump is " + (flat - 0.1f)
                + " s (x " + p.x + ", velocity.y " + c.velocity.y + ")");
            assertTrue(p.x > 0f, what + ": landed before the ramp at x " + p.x);
          }
        }
      }
    }
  }

  @Test
  void slidesDownASteepSlopeWhileWalkingIntoIt() {
    final float steep = (float) Math.tan(Math.toRadians(60.0)); // above maxSlopeDegrees = 50
    for (final var kind : Ground.values()) {
      final var w = world(kind, steep, 0f, 0f, RUN, 0f);
      final var c = w.controller();
      final var p = w.character().transform().position();
      p.set(-1.5f, FOOT, 0f); // 1.2 m in front of the slope's foot, its bottom at the height where it starts
      boolean touched = false;
      float lastY = p.y;
      for (int step = 1; step <= 40; step++) {
        w.step();
        touched |= (c.collisionFlags() & (CharacterController.SIDES | CharacterController.BELOW)) != 0;
        assertFalse(c.isGrounded(), kind + ": grounded on a 60 degree slope at step " + step);
        assertTrue(p.y < lastY, kind + ": did not move down at step " + step + " (y " + p.y + ")");
        lastY = p.y;
      }
      assertTrue(touched, kind + ": never touched the steep slope");
      assertTrue(p.x < 0f, kind + ": climbed the steep slope to x " + p.x);
    }
  }
}
