package engine.physics;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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

  /** "collider name @ distance" or "miss". */
  private static String describe(Optional<RayHit> hit) {
    return hit.map(h -> h.collider().entity().name() + " @ " + h.distance()).orElse("miss");
  }

  /**
   * The distance of the hit or "miss", to compare a grid query with the same query testing every collider. Not the
   * collider: that far out several colliders are at the same float distance, and which of those wins depends on the
   * order they are tested in.
   */
  private static String distance(Optional<RayHit> hit) {
    return hit.map(h -> Float.toString(h.distance())).orElse("miss");
  }

  /** The distances of the ray, sphere and capsule casts from {@code from} along {@code dir} that skip {@code skip}. */
  private static String casts(PhysicsSystem physics, Scene scene, Vector3f from, Vector3f dir, float length,
      Entity skip) {
    final var top = new Vector3f(from).add(0f, 1f, 0f);
    return distance(physics.raycast(scene, from, dir, Float.MAX_VALUE, c -> c.entity() != skip)) + " | "
        + distance(physics.raycast(scene, from, dir, length, c -> c.entity() != skip)) + " | "
        + distance(physics.sphereCast(scene, from, 0.3f, dir, Float.MAX_VALUE, c -> c.entity() != skip)) + " | "
        + distance(physics.capsuleCast(scene, from, top, 0.3f, dir, length, c -> c.entity() != skip));
  }

  @Test
  void castsFromTheFarBodyTowardsTheSceneReturnAndMatchTestingEveryCollider() {
    // a projectile's or character's ray skips its own body: from far away the grid walk used to never end
    assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
      for (final float v : FAR) {
        for (int a = 0; a < 3; a++) {
          final var at = axis(a, v);
          final var scene = scene(at, new ArrayList<>());
          final var physics = new PhysicsSystem(new MessageService());
          physics.update(scene, 1.0 / 60);
          final Entity far = scene.stream().filter(e -> e.name().equals("far")).findFirst().orElseThrow();
          final var from = new Vector3f(far.transform().position());
          // towards the origin, and towards the box stack from straight above or beside it
          for (final var target : new Vector3f[] { new Vector3f(), new Vector3f(0f, 0.5f, 0f) }) {
            final var dir = new Vector3f(target).sub(from);
            if (!Float.isFinite(dir.lengthSquared()) || dir.lengthSquared() == 0f) {
              dir.set(at).negate().normalize();
            } else {
              dir.normalize();
            }
            if (!dir.isFinite()) {
              continue; // from an infinite position there is no direction to the scene
            }
            final float length = 2f * Math.abs(v);
            physics.bruteForceBroadphase = false;
            final String grid = casts(physics, scene, from, dir, length, far);
            physics.bruteForceBroadphase = true;
            final String every = casts(physics, scene, from, dir, length, far);
            assertEquals(every, grid, "far body at " + at + " towards " + target);
          }
          if (a == 1 && Float.isFinite(v) && v > 0f && v < 1e20f) {
            // straight down onto the stack: the ray finds the top box
            physics.bruteForceBroadphase = false;
            final var hit = physics.raycast(scene, from, new Vector3f(0f, -1f, 0f), Float.MAX_VALUE,
                c -> c.entity() != far);
            assertTrue(hit.isPresent() && hit.get().collider().entity().name().startsWith("box"),
                "far body at " + at + ": " + describe(hit));
          }
        }
      }
    });
  }

  @Test
  void raysFromFarAwayWithoutAFarBodyReturn() {
    assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
      final var scene = scene(null, new ArrayList<>());
      final var physics = new PhysicsSystem(new MessageService());
      physics.update(scene, 1.0 / 60);
      for (final float d : new float[] { 1e7f, 3.3e7f, 1e8f, 1.5e10f, 1e12f, 1e30f }) {
        // straight down: hits the floor or a box (the floor is 20 m wide)
        final var down = physics.raycast(scene, new Vector3f(0f, d, 0f), new Vector3f(0f, -1f, 0f), Float.MAX_VALUE);
        if (d < 1e20f) {
          assertTrue(down.isPresent(), "from (0, " + d + ", 0): " + describe(down));
        }
        // diagonal from (d, d, d) towards the origin: returns, and the grid finds what testing every collider finds
        final var from = new Vector3f(d, d, d);
        final var dir = new Vector3f(-1f, -1f, -1f).normalize();
        physics.bruteForceBroadphase = false;
        final String grid = distance(physics.raycast(scene, from, dir, Float.MAX_VALUE));
        physics.bruteForceBroadphase = true;
        final String every = distance(physics.raycast(scene, from, dir, Float.MAX_VALUE));
        physics.bruteForceBroadphase = false;
        assertEquals(every, grid, "diagonal from " + from);
      }
    });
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
