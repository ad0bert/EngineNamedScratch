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
    // hit distances tie for colliders 2 m apart from about 1.7e7 m (just above 2^24 m)
    assertEquals(1f, Math.ulp(1.6e7f), 0f);
    assertEquals(2f, Math.ulp(1.7e7f), 0f);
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

  @Test
  void aRayBetweenTwoPointsFarOutHitsTheBallItPassesThrough() {
    // QA round 3 (B5): origin and ball both at 1.5e6 m; the ray passes 0.406 m from the centre of a 0.433 m ball
    final var scene = new Scene();
    final var ball = new Entity("ball");
    ball.transform().position().set(1500014.9f, 3.234726f, 9.2243805f);
    ball.add(new SphereCollider(0.43281645f));
    scene.add(ball);
    scene.flush();
    final var physics = stepped(scene);
    final var from = new Vector3f(1500014.6f, 2.4849172f, 13.158771f);
    final var dir = new Vector3f(-0.030175371f, 0.22741671f, -0.97332984f);
    for (final float max : new float[] { Float.MAX_VALUE, 100f }) {
      final var hit = physics.raycast(scene, from, dir, max);
      assertTrue(hit.isPresent(), "max " + max);
      assertEquals(3.8416822, hit.get().distance(), 1e-3, "max " + max);
    }
  }

  @Test
  void raysWithinAPlayAreaAt1point5e6MetresFindTheNearestBall() {
    localRays(1.5e6, 1501);
  }

  @Test
  void raysWithinAPlayAreaAt8e6MetresFindTheNearestBall() {
    localRays(8e6, 8001);
  }

  /**
   * 80 small balls in a 30 m play area at {@code offset} m on x, and 3,000 rays 2 to 27 m long from inside it: each
   * finds the ball that a double-precision calculation finds, at that distance to within 1 cm (rays that pass within
   * 1 cm of a ball's surface are left out). Before QA round 3's fix, about a quarter of these were wrong.
   */
  private static void localRays(double offset, int seed) {
    final var scene = new Scene();
    final var rnd = new Random(seed);
    final List<Entity> balls = new ArrayList<>();
    for (int i = 0; i < 80; i++) {
      final var e = new Entity("s" + i);
      e.transform().position().set((float) (offset + rnd.nextDouble() * 30 - 15), (float) (rnd.nextDouble() * 10),
          (float) (rnd.nextDouble() * 30 - 15));
      e.add(new SphereCollider(0.1f + rnd.nextFloat() * 0.4f));
      if (i % 2 == 0) {
        final var b = new Rigidbody();
        b.useGravity = false;
        e.add(b);
      }
      scene.add(e);
      balls.add(e);
    }
    scene.flush();
    final var physics = stepped(scene);
    for (final var e : balls) { // the queries run against where the balls are now
      final var b = e.findOrNull(Rigidbody.class);
      if (b != null) {
        b.velocity.zero();
      }
    }
    physics.syncQueries(scene);
    int rays = 0;
    int hits = 0;
    for (int i = 0; i < 3000; i++) {
      final var t = balls.get(rnd.nextInt(balls.size())).transform().position();
      final var dir = new Vector3f((float) rnd.nextGaussian(), (float) rnd.nextGaussian(), (float) rnd.nextGaussian())
          .normalize();
      final float back = 2 + rnd.nextFloat() * 25;
      final var from = new Vector3f(t.x - dir.x * back + (rnd.nextFloat() - 0.5f),
          t.y - dir.y * back + (rnd.nextFloat() - 0.5f), t.z - dir.z * back + (rnd.nextFloat() - 0.5f));
      final double[] want = nearestBall(balls, from, dir);
      if (want[2] < 0.01) {
        continue; // grazing
      }
      rays++;
      final var hit = physics.raycast(scene, from, dir, Float.MAX_VALUE);
      final String expected = want[0] < 0 ? "miss" : balls.get((int) want[0]).name() + "@" + (float) want[1];
      final String actual = hit.map(h -> h.collider().entity().name() + "@" + h.distance()).orElse("miss");
      if (want[0] < 0) {
        assertEquals(expected, actual, "from " + from + " along " + dir);
      } else {
        hits++;
        assertTrue(hit.isPresent() && hit.get().collider().entity() == balls.get((int) want[0])
            && Math.abs(hit.get().distance() - want[1]) <= 0.01, "from " + from + " along " + dir + ": expected "
                + expected + ", got " + actual);
      }
    }
    assertTrue(rays > 2500 && hits > rays / 5, rays + " rays, " + hits + " hits");
  }

  /** In double: {index of the nearest ball hit or -1, its distance, the smallest |miss distance - radius| of all}. */
  private static double[] nearestBall(List<Entity> balls, Vector3f from, Vector3f dir) {
    final double len = Math.sqrt((double) dir.x * dir.x + (double) dir.y * dir.y + (double) dir.z * dir.z);
    final double dx = dir.x / len;
    final double dy = dir.y / len;
    final double dz = dir.z / len;
    double best = Double.MAX_VALUE;
    int index = -1;
    double margin = Double.MAX_VALUE;
    for (int i = 0; i < balls.size(); i++) {
      final var p = balls.get(i).transform().position();
      final double r = balls.get(i).findOrNull(SphereCollider.class).boundingRadius();
      final double ox = (double) from.x - p.x;
      final double oy = (double) from.y - p.y;
      final double oz = (double) from.z - p.z;
      final double b = ox * dx + oy * dy + oz * dz;
      final double px = ox - dx * b;
      final double py = oy - dy * b;
      final double pz = oz - dz * b;
      final double perp = Math.sqrt(px * px + py * py + pz * pz);
      margin = Math.min(margin, Math.abs(perp - r));
      if (perp > r || b > 0) {
        continue;
      }
      final double t = Math.max(0.0, -b - Math.sqrt(r * r - perp * perp));
      if (t < best) {
        best = t;
        index = i;
      }
    }
    return new double[] { index, best, margin };
  }

  @Test
  void aFastContinuousBallFarOutStopsOnAMeshAsAtTheOrigin() {
    // QA round 3 (B5): at 8,388,608 m the sweep tunnelled through the quad in 4 of these 72 cases
    for (final double offset : new double[] { 0.0, 8388608.0 }) {
      for (final float radius : new float[] { 0.3f, 0.6f, 1f, 2f }) {
        for (final float angle : new float[] { 5f, 10f, 15f, 20f, 45f, 80f }) {
          for (final float cross : new float[] { -2.75f, -2f, 0f }) {
            final var scene = new Scene();
            final var mesh = new Entity("mesh");
            mesh.transform().position().set((float) offset, 0f, 0f);
            mesh.add(new MeshCollider(new float[] { -3, 0, -3, 3, 0, -3, 3, 0, 3, -3, 0, 3 },
                new int[] { 0, 2, 1, 0, 3, 2 }));
            scene.add(mesh);
            final var ball = new Entity("ball");
            ball.transform().position().set((float) offset, 50f, 0f);
            ball.add(new SphereCollider(radius));
            final var body = new Rigidbody();
            body.useGravity = false;
            body.continuous = true;
            ball.add(body);
            scene.add(ball);
            scene.flush();
            final var physics = stepped(scene);
            // 10 m per step, from above the quad to below it, crossing it near its edge
            final double a = Math.toRadians(angle);
            final float speed = 600f;
            final double s = speed / 60.0 * 0.6;
            ball.transform().position().set((float) (offset + cross - Math.cos(a) * s), (float) (Math.sin(a) * s), 0f);
            body.velocity.set((float) (Math.cos(a) * speed), (float) (-Math.sin(a) * speed), 0f);
            physics.update(scene, 1.0 / 60);
            assertTrue(ball.transform().position().y >= 0f, "offset " + offset + " radius " + radius + " angle "
                + angle + " cross " + cross + ": " + ball.transform().position());
          }
        }
      }
    }
  }
}
