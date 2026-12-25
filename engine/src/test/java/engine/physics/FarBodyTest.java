package engine.physics;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * One body far from the origin (a projectile that was never removed, a body that blew up) must not crash the step or
 * the queries, nor change what happens to the bodies near the origin.
 */
class FarBodyTest {
  private static final float[] FAR = { 1.5e10f, 1e12f, -1e12f, 1e30f, Float.POSITIVE_INFINITY };

  /** A static floor, a stack of two boxes, two boxes side by side and one falling box; plus the far body if given. */
  private static Scene scene(Vector3f far, List<Entity> near) {
    final var scene = new Scene();
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(10f, 0.5f, 10f));
    scene.add(floor);
    final float[][] at = { { 0f, 0.5f, 0f }, { 0.1f, 1.52f, 0f }, { 3f, 0.5f, 0f }, { 4.02f, 0.5f, 0.2f },
        { -3f, 2f, 1f } };
    for (int i = 0; i < at.length; i++) {
      final var e = new Entity("box" + i);
      e.transform().position().set(at[i][0], at[i][1], at[i][2]);
      e.transform().setEulerDegrees(0f, 10f * i, 0f);
      e.add(new BoxCollider(0.5f, 0.5f, 0.5f));
      e.add(new Rigidbody());
      scene.add(e);
      near.add(e);
    }
    if (far != null) {
      final var e = new Entity("far");
      e.transform().position().set(far);
      e.add(new SphereCollider(0.5f));
      e.add(new Rigidbody());
      scene.add(e);
    }
    scene.flush();
    return scene;
  }

  private static Vector3f axis(int a, float v) {
    return new Vector3f(a == 0 ? v : 0f, a == 1 ? v : 0f, a == 2 ? v : 0f);
  }

  private static List<Vector3f> run(Vector3f far) {
    final List<Entity> near = new ArrayList<>();
    final var scene = scene(far, near);
    final var physics = new PhysicsSystem(new MessageService());
    for (int s = 0; s < 10; s++) {
      physics.update(scene, 1.0 / 60);
    }
    final List<Vector3f> out = new ArrayList<>();
    for (final var e : near) {
      out.add(new Vector3f(e.transform().position()));
    }
    return out;
  }

  @Test
  void aFarBodyDoesNotCrashTheStepNorMoveTheNearBodies() {
    final var expected = run(null);
    for (final float v : FAR) {
      for (int a = 0; a < 3; a++) {
        final var far = axis(a, v);
        final List<Vector3f>[] got = new List[1];
        assertDoesNotThrow(() -> got[0] = run(far), "far body at " + far);
        for (int i = 0; i < expected.size(); i++) {
          final var e = expected.get(i);
          final var g = got[0].get(i);
          assertTrue(e.distance(g) <= 1e-6f, "box" + i + " with far body at " + far + ": " + g + " vs " + e);
        }
      }
    }
  }

  @Test
  void queriesNearTheOriginAndAtTheFarBodyDoNotThrow() {
    for (final float v : FAR) {
      for (int axis = 0; axis < 3; axis++) {
        final int a = axis;
        final var far = axis(a, v);
        final var scene = scene(far, new ArrayList<>());
        final var physics = new PhysicsSystem(new MessageService());
        assertDoesNotThrow(() -> {
          physics.update(scene, 1.0 / 60);
          for (final var p : new Vector3f[] { new Vector3f(0f, 3f, 0f), far }) {
            for (final var d : new Vector3f[] { new Vector3f(0f, -1f, 0f), axis(a, 1f), new Vector3f(1f, 1f, 1f) }) {
              final var dir = new Vector3f(d).normalize();
              physics.raycast(scene, p, dir, 100f);
              physics.raycast(scene, p, dir, Float.MAX_VALUE);
              physics.sphereCast(scene, p, 0.3f, dir, 100f);
              physics.capsuleCast(scene, p, new Vector3f(p).add(0f, 1f, 0f), 0.3f, dir, 100f, c -> true);
            }
            physics.overlapSphere(scene, p, 1f, c -> true);
            physics.overlapCapsule(scene, p, new Vector3f(p).add(0f, 1f, 0f), 1f, c -> true);
          }
        }, "far body at " + far);
        // near the origin the queries still see the near bodies
        assertTrue(physics.raycast(scene, new Vector3f(0f, 3f, 0f), new Vector3f(0f, -1f, 0f), 10f).isPresent());
        assertEquals(1, physics.overlapSphere(scene, new Vector3f(-3f, 2f, 1f), 0.1f, c -> true).size());
      }
    }
  }

  @Test
  void bodiesBeyondTheGridStillCollideWithEachOther() {
    // 2e7 m is beyond the grid's range for this cell size; float spacing there is 2 m, so the spheres overlap by 1 m and approach
    final float[] velocities = new float[2];
    for (final boolean brute : new boolean[] { false, true }) {
      final var scene = new Scene();
      final List<Rigidbody> bodies = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        final var e = new Entity("far" + i);
        e.transform().position().set(2e7f + 2f * i, 0f, 0f);
        e.add(new SphereCollider(1.5f));
        final var b = new Rigidbody();
        b.useGravity = false;
        b.velocity.x = i == 0 ? 1f : -1f; // approaching
        e.add(b);
        bodies.add(b);
        scene.add(e);
      }
      scene.flush();
      final var physics = new PhysicsSystem(new MessageService());
      physics.bruteForceBroadphase = brute;
      physics.update(scene, 1.0 / 60);
      assertTrue(physics.stats().cellSize * (1 << 22) < 2e7f, "cell " + physics.stats().cellSize);
      velocities[brute ? 1 : 0] = bodies.get(1).velocity.x;
      // and queries still find them
      assertEquals(2, physics.overlapSphere(scene, new Vector3f(2e7f, 0f, 0f), 2f, c -> true).size());
      assertTrue(physics.raycast(scene, new Vector3f(2e7f, 10f, 0f), new Vector3f(0f, -1f, 0f), 20f).isPresent());
      assertTrue(bodies.get(0).velocity.x < 0.5f && bodies.get(1).velocity.x > -0.5f,
          "stopped by the contact: " + bodies.get(0).velocity + " " + bodies.get(1).velocity);
    }
    assertEquals(velocities[1], velocities[0], 0f, "same as testing every pair");
  }
}
