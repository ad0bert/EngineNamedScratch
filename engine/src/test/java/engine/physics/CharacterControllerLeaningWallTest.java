package engine.physics;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * A character controller walking on the ground keeps moving along a wall that leans a little, towards it or away from
 * it (#126). A sweep stops {@code skinWidth} short of a wall along the direction of the move, so a slanted approach
 * left the capsule closer than {@code skinWidth} to the wall along its normal, and stepping down beside a wall that
 * leans away brought it closer still. From there the sweeps along a leaning wall started touching it: the character
 * stopped dead with its walk velocity unchanged (QA's case on #121: a 5 degree wall turned 60 degrees), or the ground
 * probe hit the wall before the floor and the character lost the ground every few steps.
 */
class CharacterControllerLeaningWallTest {
  private static final float SKIN = new CharacterController().skinWidth;
  private static final int[] RATES = { 30, 60, 144 };

  /** One run: a floor, one wall (a box) and a default character walking for 2 s. */
  private static final class Run {
    final PhysicsSystem physics = new PhysicsSystem(new MessageService());
    final Scene scene = new Scene();
    /** Outward unit normal of the wall face the character walks along, and a point on that face. */
    final Vector3f n = new Vector3f();
    final Vector3f face = new Vector3f();
    /** Horizontal half length of the wall face, measured from {@link #centre} along {@link #along}. */
    float halfLength;
    final Vector3f centre = new Vector3f();
    final Vector3f along = new Vector3f();
    CharacterController character;

    Run() {
      final var floor = new Entity("floor");
      floor.transform().position().set(0f, -0.5f, 0f);
      floor.add(new BoxCollider(60f, 0.5f, 60f));
      this.scene.add(floor);
    }

    /**
     * A wall {@code BoxCollider(hx, hy, hz)} at {@code centre}, leaning {@code lean} degrees about its local Z (positive:
     * its +x face looks up, so it leans away from a character on that side) and then turned {@code yaw} degrees about
     * Y. {@code side} (+1 or -1) picks the face the character walks along.
     */
    void wall(Vector3f centre, float hx, float hy, float hz, float lean, float yaw, int side) {
      final var w = new Entity("wall");
      w.transform().position().set(centre);
      w.transform().setEulerDegrees(0f, yaw, lean);
      w.add(new BoxCollider(hx, hy, hz));
      this.scene.add(w);
      final double l = Math.toRadians(lean);
      final double y = Math.toRadians(yaw);
      this.n.set((float) (Math.cos(l) * Math.cos(y)), (float) Math.sin(l), (float) (-Math.cos(l) * Math.sin(y)))
          .mul(side);
      this.face.set(centre).fma(hx, this.n);
      this.centre.set(centre);
      this.along.set((float) Math.sin(y), 0f, (float) Math.cos(y));
      this.halfLength = hz;
    }

    CharacterController character(Vector3f position) {
      final var e = new Entity("character");
      e.transform().position().set(position);
      e.add(new CapsuleCollider(0.3f, 0.6f));
      this.character = e.add(new CharacterController());
      this.scene.add(e);
      this.scene.flush();
      return this.character;
    }

    Vector3f position() {
      return this.character.entity().transform().position();
    }

    /** Distance from the capsule (radius 0.3, segment 0.6 m above and below the centre) to the wall face's plane. */
    float gap() {
      final var p = position();
      final float low = (p.x - this.face.x) * this.n.x + (p.y - 0.6f - this.face.y) * this.n.y
          + (p.z - this.face.z) * this.n.z;
      final float high = low + 1.2f * this.n.y;
      return Math.min(low, high) - 0.3f;
    }

    /** Whether the character is beside the wall face, not past one of its ends. */
    boolean besideWall() {
      final var p = position();
      final float s = (p.x - this.centre.x) * this.along.x + (p.z - this.centre.z) * this.along.z;
      return Math.abs(s) < this.halfLength - 0.5f;
    }

    /**
     * Walks with {@code walk} for 2 s at {@code hz} after three standing steps and checks every step after the first
     * contact with the wall ({@link CharacterController#SIDES}): it covers at least half of {@code alongSpeed} * 0.25 s
     * horizontally in every 0.25 s window, stays grounded and does not sink into the wall by more than skinWidth.
     * {@code alongSpeed} 0 (walking straight into the wall) checks instead that it stops: after the first 0.25 s it
     * moves at most 1 mm a window, and it ends at most 2 skinWidth from the wall. Returns a description of
     * the first failed check, or null.
     */
    String walk(Vector3f walk, float alongSpeed, int hz) {
      final float dt = 1f / hz;
      for (int i = 0; i < 3; i++) {
        this.physics.update(this.scene, dt);
      }
      this.character.walk(walk.x, walk.z);
      final int window = Math.round(0.25f * hz);
      final var windowStart = new Vector3f();
      int contact = -1;
      for (int step = 1; step <= 2 * hz; step++) {
        this.physics.update(this.scene, dt);
        final var p = position();
        if (contact < 0) {
          if ((this.character.collisionFlags() & CharacterController.SIDES) == 0) {
            continue;
          }
          contact = step;
          windowStart.set(p);
        }
        final String at = hz + " Hz, step " + step + " at " + p + ": ";
        if (!this.character.isGrounded()) {
          return at + "not grounded";
        }
        if (besideWall() && gap() < -SKIN) {
          return at + "sank " + -gap() + " m into the wall";
        }
        if ((step - contact) % window == 0 && step > contact) {
          final float moved = (float) Math.hypot(p.x - windowStart.x, p.z - windowStart.z);
          if (alongSpeed > 0f && moved < 0.5f * alongSpeed * 0.25f) {
            return at + "moved only " + moved + " m in 0.25 s, along the wall it walks " + alongSpeed + " m/s";
          }
          if (alongSpeed == 0f && step - contact > window && moved > 1e-3f) {
            return at + "walking straight into the wall it moved " + moved + " m in 0.25 s";
          }
          windowStart.set(p);
        }
      }
      if (contact < 0) {
        return hz + " Hz: never touched the wall";
      }
      if (alongSpeed == 0f && gap() > 2f * SKIN) {
        return hz + " Hz: walking straight into the wall it stopped " + gap() + " m from it";
      }
      return null;
    }
  }

  /** QA's case on #121: walking (5, 0) from (3.502, 0.016, 1.729) along a 5 degree wall turned 60 degrees. */
  @Test
  void keepsWalkingAlongQasLeaningWallAtAnyFrameRate() {
    for (final int hz : RATES) {
      final var run = new Run();
      // QA's wall: BoxCollider(0.2, 3, 6) at (2, 3, 0), setEulerDegrees(0, 60, -5); the character is on its -x side,
      // which leans 5 degrees away from it
      run.wall(new Vector3f(2f, 3f, 0f), 0.2f, 3f, 6f, -5f, 60f, -1);
      run.character(new Vector3f(3.502f, 0.9f + 0.016f, 1.729f));
      final var walk = new Vector3f(5f, 0f, 0f);
      final float alongSpeed = Math.abs(walk.dot(run.along));
      assertNull(run.walk(walk, alongSpeed, hz));
    }
  }

  /**
   * A wall leaning {@code lean} degrees (negative: towards the character) turned {@code yaw} degrees, the character
   * {@code start} m from it (at its closest point) and {@code offset} m along it, walking 5 m/s at {@code approach}
   * degrees off the wall's normal into it.
   */
  private static String alongWall(float lean, float yaw, float approach, int hz, float start, float offset) {
    final var run = new Run();
    // its foot buried in the floor whatever the lean, 30 m long on either side
    run.wall(new Vector3f(0f, 3.5f, 0f), 0.1f, 4f, 30f, lean, yaw, 1);
    final var nh = new Vector3f(run.n.x, 0f, run.n.z).normalize();
    final var t = new Vector3f(nh.z, 0f, -nh.x);
    final var p = new Vector3f(0f, 0.9f + 0.01f, 0f);
    final float low = new Vector3f(p).sub(0f, 0.6f, 0f).sub(run.face).dot(run.n);
    final float high = new Vector3f(p).add(0f, 0.6f, 0f).sub(run.face).dot(run.n);
    p.fma((start - (Math.min(low, high) - 0.3f)) / nh.dot(run.n), nh).fma(offset, t);
    run.character(p);
    final double a = Math.toRadians(approach);
    final var walk = new Vector3f(nh).mul(-5f * (float) Math.cos(a)).fma(5f * (float) Math.sin(a), t);
    final String failed = run.walk(walk, 5f * (float) Math.sin(a), hz);
    return failed == null ? null
        : "lean " + lean + ", yaw " + yaw + ", approach " + approach + ", start " + start + " m: " + failed;
  }

  @Test
  void keepsWalkingAlongWallsLeaningTowardsOrAwayFromIt() {
    final List<String> failed = new ArrayList<>();
    for (final float lean : new float[] { 0f, 5f, 10f, 20f, -5f, -10f, -20f }) {
      for (final float yaw : new float[] { 0f, 30f, 45f, 60f, 90f }) {
        for (float approach = 10f; approach <= 80f; approach += 10f) {
          for (final int hz : RATES) {
            // walking up to the wall, and starting right against it (where QA's character stopped dead)
            for (final float start : new float[] { 0.8f, 1e-4f }) {
              final String f = alongWall(lean, yaw, approach, hz, start, 0.37f);
              if (f != null) {
                failed.add(f);
              }
            }
          }
        }
      }
    }
    assertTrue(failed.isEmpty(), failed.size() + " cases failed, first: " + (failed.isEmpty() ? "" : failed.get(0)));
  }

  @Test
  void walkingStraightIntoALeaningWallStillStops() {
    for (final float lean : new float[] { 0f, 5f, 10f, 20f, -5f, -10f, -20f }) {
      for (final float yaw : new float[] { 0f, 30f, 45f, 60f, 90f }) {
        for (final int hz : RATES) {
          assertNull(alongWall(lean, yaw, 0f, hz, 0.8f, 0f));
        }
      }
    }
  }
}
