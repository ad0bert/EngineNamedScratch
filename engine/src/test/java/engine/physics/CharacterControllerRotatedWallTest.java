package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * A character controller slides smoothly along walls that are not axis-aligned (#69): it stays outside the wall,
 * never jumps sideways and reports {@link CharacterController#SIDES} on every step it touches the wall. The cause was
 * GJK's distance between a capsule's segment and a box: when rounding made it take one more support point on the face
 * it was already on, the reduced simplex could be a box corner far off the face, and GJK returned that larger
 * distance. The sweep then moved the capsule by that too-large gap into the wall (or missed it), and the
 * depenetration at the next step pushed it out sideways.
 */
class CharacterControllerRotatedWallTest {
  private static final double DT = 1.0 / 60.0;
  private static final float SPEED = 3f;
  /** Capsule radius + half the wall's thickness. */
  private static final float CONTACT = 0.3f + 0.1f;
  private static final float WALL_HALF_LENGTH = 3f;

  /** Unit normal of the wall's +z face for a yaw (rotation about Y) of {@code degrees}. */
  private static Vector3f wallNormal(int degrees) {
    final double t = Math.toRadians(degrees);
    return new Vector3f((float) Math.sin(t), 0f, (float) Math.cos(t));
  }

  /**
   * QA's layout: a floor, a wall {@code BoxCollider(3, 1, 0.1)} at the origin turned by {@code yaw}, and a capsule
   * (radius 0.3, half height 0.6) on the floor 1.5 m off the wall along its normal and {@code start} m along it,
   * walking at 3 m/s at {@code approach} degrees to the normal into the wall for 2 s at 60 Hz. Returns a description
   * of the first failed check, or null.
   */
  private static String slideAlongWall(int yaw, float approach, float start) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(30f, 0.5f, 30f));
    scene.add(floor);
    final var wall = new Entity("wall");
    wall.add(new BoxCollider(WALL_HALF_LENGTH, 1f, 0.1f));
    wall.transform().setEulerDegrees(0f, yaw, 0f);
    scene.add(wall);

    final var n = wallNormal(yaw);
    final var along = new Vector3f(n.z, 0f, -n.x); // the wall's local +x
    final var e = new Entity("character");
    e.transform().position().set(n).mul(1.5f).fma(start, along).add(0f, 0.9f, 0f);
    e.add(new CapsuleCollider(0.3f, 0.6f));
    final var c = e.add(new CharacterController());
    final double a = Math.toRadians(approach);
    final var walk = new Vector3f(n).mul(-SPEED * (float) Math.cos(a)).fma(SPEED * (float) Math.sin(a), along);
    c.walk(walk.x, walk.z);
    scene.add(e);
    scene.flush();

    final var p = e.transform().position();
    final var before = new Vector3f();
    for (int step = 1; step <= (int) Math.round(2.0 / DT); step++) {
      before.set(p);
      physics.update(scene, DT);
      final float distanceBefore = before.dot(n);
      final float distance = p.dot(n);
      final float side = p.dot(along);
      final String at = "yaw " + yaw + ", approach " + approach + ", start " + start + ", step " + step + ": ";
      if (Math.abs(side) <= WALL_HALF_LENGTH && distance < CONTACT) {
        return at + "centre " + distance + " m from the wall plane";
      }
      final double sideways = Math.hypot(p.x - before.x, p.z - before.z);
      if (sideways > SPEED * DT + 0.05) {
        return at + "moved " + sideways + " m sideways";
      }
      // close enough before the step that walking into the wall touches it, and still in front of its face
      final boolean touching = distanceBefore < CONTACT + 0.04f && Math.abs(side) < WALL_HALF_LENGTH - 0.3f;
      if (touching && (c.collisionFlags() & CharacterController.SIDES) == 0) {
        return at + "touches the wall but collisionFlags() is " + c.collisionFlags();
      }
    }
    return null;
  }

  @Test
  void slidesAlongWallsAtEveryYawWithoutSinkingInOrJumpingSideways() {
    int failures = 0;
    String first = null;
    for (int yaw = 0; yaw <= 90; yaw++) {
      for (final float approach : new float[] { 20f, 40f, 60f }) {
        // from the middle of the wall (QA's layout) and from near its end, so the whole face is slid along
        for (final float start : new float[] { 0f, -2.4f }) {
          final String failure = slideAlongWall(yaw, approach, start);
          if (failure != null) {
            failures++;
            if (first == null) {
              first = failure;
            }
          }
        }
      }
    }
    assertEquals(0, failures, "runs that failed; the first: " + first);
  }

  @Test
  void theGapBetweenACapsuleAndATurnedBoxIsExact() {
    final var seg = new ConvexTests.SegmentShape();
    seg.r = 0.3f;
    final var normal = new Vector3f();
    final var point = new Vector3f();
    for (int yaw = 0; yaw <= 90; yaw++) {
      final var wall = new Entity("wall");
      final var box = wall.add(new BoxCollider(WALL_HALF_LENGTH, 1f, 0.1f));
      wall.transform().setEulerDegrees(0f, yaw, 0f);
      box.refresh();
      final var shape = ConvexTests.shapeOf(box, true);
      assertNotNull(shape);
      final var n = wallNormal(yaw);
      final var along = new Vector3f(n.z, 0f, -n.x);
      for (int i = 0; i < 270; i++) {
        final float side = i * 0.01f;
        for (int k = 0; k < 16; k++) {
          final float d = CONTACT + 0.001f + k * 0.013f;
          final var centre = new Vector3f(n).mul(d).fma(side, along);
          seg.a.set(centre).add(0f, -0.6f, 0f);
          seg.b.set(centre).add(0f, 0.6f, 0f);
          final float gap = ConvexTests.surfaceDistance(seg, shape, normal, point);
          final String at = "yaw " + yaw + ", " + side + " m along, " + d + " m off: ";
          assertEquals(d - CONTACT, gap, 1e-3f, at + "gap");
          assertTrue(normal.dot(n) < -0.999f, at + "normal " + normal + " points from the capsule into the wall");
        }
      }
    }
  }

  @Test
  void sweepsAlongTheSlideDirectionHitTurnedBoxesWhereTheyShould() {
    final var cast = new ShapeCast();
    final var a = new Vector3f();
    final var b = new Vector3f();
    for (int yaw = 0; yaw <= 90; yaw++) {
      final var wall = new Entity("wall");
      final var box = wall.add(new BoxCollider(WALL_HALF_LENGTH, 1f, 0.1f));
      wall.transform().setEulerDegrees(0f, yaw, 0f);
      final var n = wallNormal(yaw);
      final var along = new Vector3f(n.z, 0f, -n.x);
      for (int i = 0; i < 270; i++) {
        final float side = i * 0.01f;
        for (final float approach : new float[] { 20f, 40f, 60f, 80f }) {
          final double rad = Math.toRadians(approach);
          final var dir = new Vector3f(n).mul(-(float) Math.cos(rad)).fma((float) Math.sin(rad), along);
          final var centre = new Vector3f(n).mul(CONTACT + 0.02f).fma(side, along);
          cast.reset(a.set(centre).add(0f, -0.6f, 0f), b.set(centre).add(0f, 0.6f, 0f), 0.3f, 1f);
          cast.test(box, dir);
          final String at = "yaw " + yaw + ", " + side + " m along, approach " + approach + ": ";
          assertNotNull(cast.bestCollider, at + "missed the wall");
          assertEquals(0.02f / (float) Math.cos(rad), cast.best, 2e-3f, at + "distance to the wall");
        }
      }
    }
  }
}
