package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * A character controller in the air slides down a slope too steep to stand on at the same speed at any frame rate
 * (#118). The slide used to lose the speed it built up along the slope every step (the horizontal velocity was reset
 * to the walk velocity), so it was slow and slower the higher the frame rate.
 */
class CharacterControllerSteepSlideTest {
  private static final float DEGREES = 60f; // steeper than the default maxSlopeDegrees = 50
  private static final float RISE = (float) Math.tan(Math.toRadians(DEGREES)); // metres per metre, along +x
  private static final float RADIUS = 0.3f;
  private static final float HALF = 0.6f; // half the segment: from the entity's position to the lower sphere's centre
  private static final float WALK = 4f;
  private static final int[] RATES = { 30, 60, 144 };

  enum Ground {
    BOX, HEIGHTFIELD, MESH
  }

  /** Normal of the slope (rising along +x). */
  private static final Vector3f N = new Vector3f(-RISE, 1f, 0f).normalize();

  /**
   * A static slope rising {@link #RISE} m per metre along +x from x = 0, its top surface through the origin; with
   * {@code foot}, flat ground at y = 0 for x &lt; 0.
   */
  private static void slope(Scene scene, Ground kind, boolean foot) {
    switch (kind) {
      case BOX -> {
        final float t = (float) Math.atan(RISE);
        final var e = new Entity("slope");
        e.transform().position().set((float) Math.sin(t) * 0.5f, -(float) Math.cos(t) * 0.5f, 0f);
        e.transform().setEulerDegrees(0f, 0f, DEGREES);
        e.add(new BoxCollider(20f, 0.5f, 10f));
        scene.add(e);
        if (foot) {
          final var floor = new Entity("floor");
          floor.transform().position().set(-10f, -0.5f, 0f);
          floor.add(new BoxCollider(10f, 0.5f, 10f));
          scene.add(floor);
        }
      }
      case HEIGHTFIELD -> {
        final int columns = 41;
        final int rows = 21;
        final float[] heights = new float[columns * rows];
        for (int r = 0; r < rows; r++) {
          for (int c = 0; c < columns; c++) {
            heights[r * columns + c] = RISE * (foot ? Math.max(0, c - 20) : c - 20);
          }
        }
        final var e = new Entity("slope");
        e.transform().position().set(-20f, 0f, -10f);
        e.add(new HeightfieldCollider(columns, rows, 1f, heights));
        scene.add(e);
      }
      case MESH -> {
        final var e = new Entity("slope");
        if (foot) {
          e.add(new MeshCollider(new float[] {
              -20f, 0f, -10f, //
              -20f, 0f, 10f, //
              0f, 0f, 10f, //
              0f, 0f, -10f, //
              20f, 20f * RISE, 10f, //
              20f, 20f * RISE, -10f }, new int[] { 0, 1, 2, 0, 2, 3, 3, 2, 4, 3, 4, 5 }));
        } else {
          e.add(new MeshCollider(new float[] {
              -20f, -20f * RISE, -10f, //
              -20f, -20f * RISE, 10f, //
              20f, 20f * RISE, 10f, //
              20f, 20f * RISE, -10f }, new int[] { 0, 1, 2, 0, 2, 3 }));
        }
        scene.add(e);
      }
    }
  }

  private record World(PhysicsSystem physics, Scene scene, Entity character, CharacterController controller) {
    Vector3f position() {
      return this.character.transform().position();
    }

    /** Gap between the capsule and the slope's plane (its lower sphere is the closest part on a slope this steep). */
    float gap() {
      final var p = position();
      return p.x * N.x + (p.y - HALF) * N.y - RADIUS;
    }
  }

  /**
   * A character at rest in the air, its capsule {@code skinWidth} from the slope at x = {@code x} of the surface,
   * walking at (wx, wz).
   */
  private static World world(Ground kind, boolean foot, float x, float wx, float wz) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    slope(scene, kind, foot);
    final var e = new Entity("character");
    e.add(new CapsuleCollider(RADIUS, HALF));
    final var c = e.add(new CharacterController());
    final float d = RADIUS + c.skinWidth;
    e.transform().position().set(x + N.x * d, RISE * x + N.y * d + HALF, 0f);
    c.walk(wx, wz);
    scene.add(e);
    scene.flush();
    return new World(physics, scene, e, c);
  }

  /** Descent in 1 s at {@code hz}, checking criterion 3 on every step. */
  private static float slide(Ground kind, int hz, float wx, String what) {
    final var w = world(kind, false, 5f, wx, 0f);
    final var c = w.controller();
    final float dt = 1f / hz;
    final float y0 = w.position().y;
    float lastY = y0;
    for (int step = 1; step <= hz; step++) {
      w.physics().update(w.scene(), dt);
      final float y = w.position().y;
      final float gap = w.gap();
      assertFalse(c.isGrounded(), what + ": grounded at step " + step);
      assertTrue(y <= lastY, what + ": moved up at step " + step + " (" + lastY + " -> " + y + ")");
      assertTrue(gap >= -1e-3f, what + ": " + -gap + " m into the slope at step " + step);
      assertTrue(gap <= c.skinWidth + 0.01f, what + ": left the slope by " + gap + " m at step " + step);
      lastY = y;
    }
    return y0 - lastY;
  }

  private static void slidesAtAnyFrameRate(float wx) {
    for (final var kind : Ground.values()) {
      final float[] descent = new float[RATES.length];
      float most = 0f;
      for (int i = 0; i < RATES.length; i++) {
        final String what = kind + " " + RATES[i] + " Hz walk " + wx;
        descent[i] = slide(kind, RATES[i], wx, what);
        assertTrue(descent[i] >= 2.4f, what + ": descended only " + descent[i] + " m in 1 s");
        most = Math.max(most, descent[i]);
      }
      for (int i = 0; i < RATES.length; i++) {
        assertTrue(most - descent[i] <= 0.1f * most, kind + " walk " + wx + ": descents " + descent[0] + " / "
            + descent[1] + " / " + descent[2] + " m at 30 / 60 / 144 Hz differ by more than 10 %");
      }
    }
  }

  @Test
  void slidesDownASteepSlopeWalkingIntoItAtAnyFrameRate() {
    slidesAtAnyFrameRate(WALK);
  }

  @Test
  void slidesDownASteepSlopeStandingStillAtAnyFrameRate() {
    slidesAtAnyFrameRate(0f);
  }

  /**
   * Slides off the foot of the steep slope onto flat ground: grounded at the latest two steps after it first touches
   * the ground, and 0.2 s after landing it moves at its walk velocity, not with the slide's speed.
   */
  @Test
  void landsAtTheFootAndWalksAgain() {
    final float[][] walks = { { 0f, 0f }, { 0f, WALK }, { -WALK, 0f }, { 0f, -WALK } };
    for (final var kind : Ground.values()) {
      for (final int hz : RATES) {
        for (final float[] walk : walks) {
          final float dt = 1f / hz;
          final var w = world(kind, true, 1.5f, walk[0], walk[1]);
          final var c = w.controller();
          final String what = kind + " " + hz + " Hz walk (" + walk[0] + ", " + walk[1] + ")";
          int touched = -1;
          int landed = -1;
          for (int step = 1; step <= 2 * hz && landed < 0; step++) {
            w.physics().update(w.scene(), dt);
            if (touched < 0 && w.position().y - HALF - RADIUS < c.skinWidth + 0.01f) {
              touched = step; // the capsule's bottom reached the flat ground
            }
            if (c.isGrounded()) {
              landed = step;
            }
          }
          assertTrue(landed > 0, what + ": never landed");
          assertTrue(touched > 0 && landed <= touched + 2, what + ": reached the ground at step " + touched
              + " but grounded at step " + landed);
          final int settle = (int) Math.ceil(0.2f / dt);
          for (int step = 0; step < settle; step++) {
            w.physics().update(w.scene(), dt);
          }
          final var before = new Vector3f(w.position());
          w.physics().update(w.scene(), dt);
          final var moved = new Vector3f(w.position()).sub(before).div(dt);
          assertTrue(c.isGrounded(), what + ": not grounded 0.2 s after landing");
          assertEquals(walk[0], moved.x, 0.05f, what + ": x speed 0.2 s after landing");
          assertEquals(walk[1], moved.z, 0.05f, what + ": z speed 0.2 s after landing");
          assertEquals(walk[0], c.velocity.x, 1e-4f, what + ": velocity.x 0.2 s after landing");
          assertEquals(walk[1], c.velocity.z, 1e-4f, what + ": velocity.z 0.2 s after landing");
        }
      }
    }
  }

  /** A flat floor (top at y = 0) and a character standing on it at the origin, not walking. */
  private static World standing(Entity... ceiling) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(50f, 0.5f, 50f));
    scene.add(floor);
    for (final var e : ceiling) {
      scene.add(e);
    }
    final var e = new Entity("character");
    e.add(new CapsuleCollider(RADIUS, HALF));
    final var c = e.add(new CharacterController());
    e.transform().position().set(0f, HALF + RADIUS + 0.01f, 0f);
    scene.add(e);
    scene.flush();
    return new World(physics, scene, e, c);
  }

  /** Settles on the floor, jumps straight up at {@code speed} and returns how far from the origin it lands. */
  private static float jumpAndLand(World w, int hz, float speed, String what) {
    final float dt = 1f / hz;
    for (int step = 0; step < hz / 4; step++) {
      w.physics().update(w.scene(), dt);
    }
    assertTrue(w.controller().isGrounded(), what + ": not standing before the jump");
    assertTrue(w.controller().jump(speed), what + ": jump refused");
    boolean left = false;
    for (int step = 0; step < 3 * hz; step++) {
      w.physics().update(w.scene(), dt);
      if (!w.controller().isGrounded()) {
        left = true;
      } else if (left) {
        final var p = w.position();
        return (float) Math.hypot(p.x, p.z);
      }
    }
    throw new AssertionError(what + ": never landed");
  }

  /**
   * Jumping straight up into the edge of an overhang (its underside at y = 2.1, starting at x = {@code edge}) bumps the
   * head and lands where it took off. Only a steep slope below builds up slide speed: a ceiling's edge must not turn
   * the jump into a sideways flight (#116 lands within 0.06 m; with the slide kept from every surface it was 3 m).
   */
  @Test
  void standingJumpIntoAnOverhangEdgeLandsWhereItTookOff() {
    for (final float edge : new float[] { 0.1f, 0.25f }) {
      for (final int hz : RATES) {
        final var overhang = new Entity("overhang");
        overhang.transform().position().set(edge + 5f, 2.3f, 0f);
        overhang.add(new BoxCollider(5f, 0.2f, 5f));
        final String what = "edge at x = " + edge + ", " + hz + " Hz";
        final float away = jumpAndLand(standing(overhang), hz, 7f, what);
        assertTrue(away <= 0.1f, what + ": landed " + away + " m from where it took off");
      }
    }
  }

  /**
   * Jumping straight up into a ceiling tilted 30 / 50 / 70 degrees deflects the character along it during the contact,
   * as before (#116: up to 0.04 / 0.24 / 0.55 m), but keeps no sideways speed from it (it was 1.8 / 3.9 / 4.0 m).
   */
  @Test
  void standingJumpIntoATiltedCeilingLandsWhereItTookOff() {
    final float[] tilts = { 30f, 50f, 70f };
    final float[] bounds = { 0.1f, 0.3f, 0.6f };
    for (int i = 0; i < tilts.length; i++) {
      for (final int hz : RATES) {
        final var roof = new Entity("roof");
        roof.transform().position().set(0f, 2.6f, 0f);
        roof.transform().setEulerDegrees(0f, 0f, tilts[i]);
        roof.add(new BoxCollider(5f, 0.2f, 5f));
        final String what = "ceiling tilted " + tilts[i] + " degrees, " + hz + " Hz";
        final float away = jumpAndLand(standing(roof), hz, 8f, what);
        assertTrue(away <= bounds[i], what + ": landed " + away + " m from where it took off");
      }
    }
  }

  /**
   * {@link CharacterController#restore} in the middle of a steep slide, then the same steps again, replays the same
   * path: the slide speed is taken back from the saved velocity less the saved walk velocity (networked prediction).
   * It replays to within 1e-4 m on the box and the mesh, and within 0.005 m on the heightfield walking along the slope
   * (contacts on its grid lines); restarting from no slide speed was 0.1 m off after 0.1 s.
   */
  @Test
  void restoreMidSlideReplaysTheSamePath() {
    final float[][] walks = { { 0f, 0f }, { WALK, 0f }, { 0f, WALK }, { -WALK, 0f } };
    for (final var kind : Ground.values()) {
      for (final int hz : RATES) {
        for (final float[] walk : walks) {
          final String what = kind + " " + hz + " Hz walk (" + walk[0] + ", " + walk[1] + ")";
          final float dt = 1f / hz;
          final var w = world(kind, false, 5f, walk[0], walk[1]);
          final var c = w.controller();
          for (int step = 0; step < hz / 2; step++) {
            w.physics().update(w.scene(), dt);
          }
          final var saved = c.save(new CharacterController.State());
          final int steps = hz / 2;
          final var path = new Vector3f[steps];
          for (int step = 0; step < steps; step++) {
            w.physics().update(w.scene(), dt);
            path[step] = new Vector3f(w.position());
          }
          c.restore(saved);
          for (int step = 0; step < steps; step++) {
            w.physics().update(w.scene(), dt);
            final float off = path[step].distance(w.position());
            assertTrue(off <= 0.01f, what + ": replay " + off + " m off the first run at step " + step);
          }
        }
      }
    }
  }
}
