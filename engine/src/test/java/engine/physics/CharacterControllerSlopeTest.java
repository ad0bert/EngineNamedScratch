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
 * air". The probe now asks whether the character was rising before the slide (a jump, or rising in the air).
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
   * still rises. It is not grounded in any step that started rising.
   */
  @Test
  void risingCharacterBrushingTheSlopeIsNotGrounded() {
    for (final var kind : Ground.values()) {
      final var w = groundedUphill(kind);
      final var c = w.controller();
      c.jump(2f);
      boolean brushed = false;
      float vy = 2f; // the jump step's vertical velocity before its slide
      for (int step = 1; step <= 30 && vy > 1e-3f; step++) {
        w.step();
        brushed |= (c.collisionFlags() & CharacterController.BELOW) != 0;
        assertFalse(c.isGrounded(), kind + ": grounded at step " + step + " while rising (" + vy + " m/s)");
        vy = c.velocity.y + w.physics().gravity.y * GRAVITY_SCALE * DT;
      }
      assertTrue(brushed, kind + ": never touched the slope while rising");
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
