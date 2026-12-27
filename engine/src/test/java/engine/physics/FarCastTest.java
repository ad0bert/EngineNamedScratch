package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * Ray casts and the other queries from far away (a projectile that was never removed, a body that blew up, a bad
 * input): they always return quickly, and a ray cast finds what testing every collider finds.
 */
class FarCastTest {
  /** A static floor 20 m wide and 5 boxes resting on it (the scene of {@link FarBodyTest} without a far body). */
  private static Scene nearScene() {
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
      e.add(new BoxCollider(0.5f, 0.5f, 0.5f));
      e.add(new Rigidbody());
      scene.add(e);
    }
    scene.flush();
    return scene;
  }

  private static PhysicsSystem stepped(Scene scene) {
    final var physics = new PhysicsSystem(new MessageService());
    physics.update(scene, 1.0 / 60);
    return physics;
  }

  /** The distance of the hit or "miss" (several colliders can be at the same float distance far out). */
  private static String distance(Optional<RayHit> hit) {
    return hit.map(h -> Float.toString(h.distance())).orElse("miss");
  }

  /** The ray cast through the grid and testing every collider, as "grid | every". */
  private static String[] gridAndEvery(PhysicsSystem physics, Scene scene, Vector3f from, Vector3f dir, float max) {
    physics.bruteForceBroadphase = false;
    final String grid = distance(physics.raycast(scene, from, dir, max));
    physics.bruteForceBroadphase = true;
    final String every = distance(physics.raycast(scene, from, dir, max));
    physics.bruteForceBroadphase = false;
    return new String[] { grid, every };
  }

  private static float uniform(Random rnd, float lo, float hi) {
    return lo + rnd.nextFloat() * (hi - lo);
  }

  @Test
  void theRayFromQaThatUsedToWalkForMinutesReturnsWithinASecond() {
    final var scene = nearScene();
    final var physics = stepped(scene);
    final var from = new Vector3f(1.1579781e26f, 1.1579781e26f, 0f);
    final var dir = new Vector3f(-1f, -1f, 0f).normalize();
    final String[] r = assertTimeoutPreemptively(Duration.ofSeconds(1),
        () -> gridAndEvery(physics, scene, from, dir, Float.MAX_VALUE));
    assertEquals(r[1], r[0], "grid vs every collider");
  }

  /** Unit directions of one family: two equal components, {-1, 0, 1}^3, or random. */
  private static Vector3f direction(int family, Random rnd) {
    final var d = new Vector3f();
    switch (family) {
      case 0 -> { // two equal components, the third 0: (+-1, +-1, 0), (0, +-1, +-1), (+-1, 0, +-1)
        final int zero = rnd.nextInt(3);
        for (int a = 0; a < 3; a++) {
          d.setComponent(a, a == zero ? 0f : rnd.nextBoolean() ? 1f : -1f);
        }
      }
      case 1 -> { // {-1, 0, 1}^3 without (0, 0, 0)
        do {
          d.set(rnd.nextInt(3) - 1, rnd.nextInt(3) - 1, rnd.nextInt(3) - 1);
        } while (d.lengthSquared() == 0f);
      }
      default -> {
        do {
          d.set(uniform(rnd, -1f, 1f), uniform(rnd, -1f, 1f), uniform(rnd, -1f, 1f));
        } while (d.lengthSquared() < 0.01f || d.lengthSquared() > 1f);
      }
    }
    return d.normalize();
  }

  @Test
  void raysFrom1e20To1e38TowardsTheSceneReturnAndMatchTestingEveryCollider() {
    farRays(20f, 38f, 1290);
  }

  @Test
  void raysFrom1e6To1e20TowardsTheSceneReturnAndMatchTestingEveryCollider() {
    // across the switch to the double walk (2^20 m) and to testing every collider (2^31 m for this cell size)
    farRays(6f, 20f, 1300);
  }

  /**
   * 300 rays per direction family (two equal components, {-1, 0, 1}^3, random) from 10^lo to 10^hi m towards the
   * scene: all queries return, and the ray casts find what testing every collider finds.
   */
  private static void farRays(float lo, float hi, int seed) {
    final var scene = nearScene();
    final var physics = stepped(scene);
    final var particles = physics.particleCollider(scene, ~0);
    final float[] hit = new float[6];
    assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
      for (int family = 0; family < 3; family++) {
        final var rnd = new Random(seed + family);
        for (int i = 0; i < 300; i++) {
          final var dir = direction(family, rnd);
          final float dist = (float) Math.pow(10.0, uniform(rnd, lo, hi));
          // from far away along -dir, aimed at a point near the scene
          final var target = new Vector3f(uniform(rnd, -6f, 6f), uniform(rnd, 0f, 2f), uniform(rnd, -6f, 6f));
          final var from = new Vector3f(dir).mul(-dist).add(target);
          for (final float max : new float[] { Float.MAX_VALUE, 2f * dist }) {
            final String[] r = gridAndEvery(physics, scene, from, dir, max);
            assertEquals(r[1], r[0], "family " + family + " from " + from + " along " + dir + " max " + max);
          }
          // the other queries return too
          physics.sphereCast(scene, from, 0.3f, dir, Float.MAX_VALUE);
          physics.capsuleCast(scene, from, new Vector3f(from).add(0f, 1f, 0f), 0.3f, dir, Float.MAX_VALUE, c -> true);
          physics.overlapSphere(scene, from, 1f, c -> true);
          physics.overlapCapsule(scene, from, new Vector3f(from).add(0f, 1f, 0f), 1f, c -> true);
          particles.collide(from.x, from.y, from.z, target.x, target.y, target.z, hit);
        }
      }
    });
  }

  @Test
  void raysFrom1e7To1e9AimedAtTheFloorFindWhatTestingEveryColliderFinds() {
    // the float clip used to drop many of these before the walk (190 of 334 floor hits from 1e8 to 1e9 m)
    final var scene = nearScene();
    final var physics = stepped(scene);
    final var rnd = new Random(129);
    final int[] counts = new int[2]; // rays, hits
    assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
      for (int decade = 7; decade < 9; decade++) {
        for (int n = 0; n < 350;) { // rays per decade
          final float dist = (float) Math.pow(10.0, decade + rnd.nextDouble());
          final var target = new Vector3f(uniform(rnd, -9.5f, 9.5f), uniform(rnd, -1f, 0f),
              uniform(rnd, -9.5f, 9.5f));
          final var dir = direction(2, rnd);
          if (Math.abs(dir.x) < 0.05f || Math.abs(dir.y) < 0.05f || Math.abs(dir.z) < 0.05f) {
            continue; // not along an axis or a coordinate plane
          }
          final var from = new Vector3f(dir).mul(-dist).add(target);
          final String[] r = gridAndEvery(physics, scene, from, dir, Float.MAX_VALUE);
          assertEquals(r[1], r[0], "from " + from + " along " + dir);
          n++;
          counts[0]++;
          if (!r[0].equals("miss")) {
            counts[1]++;
          }
        }
      }
    });
    assertTrue(counts[1] > counts[0] / 2, "most rays hit the floor: " + counts[1] + " of " + counts[0]);
  }

  @Test
  void queriesFromInfiniteAndNanOriginsAndDirectionsReturn() {
    final var scene = nearScene();
    final var physics = stepped(scene);
    final float inf = Float.POSITIVE_INFINITY;
    final float nan = Float.NaN;
    final Vector3f[] points = { new Vector3f(inf, 0f, 0f), new Vector3f(-inf, inf, 0f), new Vector3f(nan, 0f, 0f),
        new Vector3f(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE), new Vector3f(0f, 3f, 0f) };
    final Vector3f[] dirs = { new Vector3f(-1f, 0f, 0f), new Vector3f(-1f, -1f, 0f), new Vector3f(nan, 0f, 0f),
        new Vector3f(inf, 1f, 0f) };
    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
      for (final var p : points) {
        for (final var d : dirs) {
          for (final float max : new float[] { Float.MAX_VALUE, inf, nan, 0f, -5f, 100f }) {
            physics.raycast(scene, p, d, max);
            physics.sphereCast(scene, p, 0.3f, d, max);
            physics.capsuleCast(scene, p, new Vector3f(p).add(0f, 1f, 0f), 0.3f, d, max, c -> true);
          }
        }
        physics.overlapSphere(scene, p, 1f, c -> true);
        physics.overlapCapsule(scene, p, new Vector3f(p).add(0f, 1f, 0f), 1f, c -> true);
      }
    });
  }

  @Test
  void theCellIsAtLeastHalfAMetreAndFollowsTheDynamicBodies() {
    // boxes with half extents 0.5 m: bounding radius sqrt(0.75)
    assertEquals(2.2f * (float) Math.sqrt(0.75), stepped(nearScene()).stats().cellSize, 1e-5f,
        "2.2 times the mean bounding radius");
    final var small = new Scene();
    for (int i = 0; i < 3; i++) {
      final var e = new Entity("s" + i);
      e.transform().position().set(i, 0f, 0f);
      e.add(new SphereCollider(0.05f));
      e.add(new Rigidbody());
      small.add(e);
    }
    small.flush();
    assertEquals(0.5f, stepped(small).stats().cellSize, 0f, "at least 0.5 m");
    final var none = new Scene();
    final var floor = new Entity("floor");
    floor.add(new BoxCollider(10f, 0.5f, 10f));
    none.add(floor);
    none.flush();
    assertEquals(4f, stepped(none).stats().cellSize, 0f, "4 m without dynamic bodies");
  }

  @Test
  void floatPositionsFarOutAreAsCoarseAsTheJavadocSays() {
    assertEquals(0.125f, Math.ulp(2e6f), 0f);
    assertEquals(8f, Math.ulp(1e8f), 0f);
    // the switch to testing every collider for 0.5 m cells: double resolves a millionth of a cell below 2^31 m
    assertTrue(Math.ulp(0x1p31 - 1.0) < 0.5 * 0x1p-20 && !(Math.ulp(0x1p31) < 0.5 * 0x1p-20));
  }

  @Test
  void aBodyBeyondTheGridIsStillSimulated() {
    final var scene = nearScene();
    final var far = new Entity("far");
    far.transform().position().set(1e12f, 0f, 0f);
    far.add(new SphereCollider(0.5f));
    far.add(new Rigidbody());
    scene.add(far);
    scene.flush();
    final var physics = new PhysicsSystem(new MessageService());
    for (int s = 0; s < 10; s++) {
      physics.update(scene, 1.0 / 60);
    }
    assertTrue(physics.stats().cellSize * (1 << 22) < 1e12f);
    assertTrue(far.transform().position().y < -0.01f, "falls: " + far.transform().position());
  }

  @Test
  void bodiesInCellsThatShareAListStillRestOnTheirFloors() {
    // cell 0.5 m: clusters 2^21 cells (1,048,576 m) apart share cell lists, which only adds candidates
    final var scene = new Scene();
    final List<Entity> balls = new ArrayList<>();
    for (final float c : new float[] { -5.2e5f, 5.28576e5f, 1.9e6f, 1.9e6f - 1048576f }) {
      final var floor = new Entity("floor");
      floor.transform().position().set(c, -0.5f, 0f);
      floor.add(new BoxCollider(3f, 0.5f, 3f));
      scene.add(floor);
      for (int i = 0; i < 10; i++) {
        final var e = new Entity("ball");
        e.transform().position().set(c + (i % 3) * 0.3f, 0.15f + i * 0.25f, 0f);
        e.add(new SphereCollider(0.1f));
        e.add(new Rigidbody());
        scene.add(e);
        balls.add(e);
      }
    }
    scene.flush();
    final var physics = new PhysicsSystem(new MessageService());
    for (int s = 0; s < 120; s++) {
      physics.update(scene, 1.0 / 60);
    }
    assertEquals(0.5f, physics.stats().cellSize, 0f);
    for (final var b : balls) {
      final var p = b.transform().position();
      assertTrue(p.y > 0.05f && p.y < 3f, "on its floor: " + p);
    }
    assertEquals(11, physics.overlapSphere(scene, new Vector3f(1.9e6f, 0.5f, 0f), 2f, c -> true).size());
  }
}
