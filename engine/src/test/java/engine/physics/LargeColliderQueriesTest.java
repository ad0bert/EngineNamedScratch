package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.terrain.Heightfield;

/**
 * Raycasts and overlaps through the broadphase grid skip the large colliders (bigger than a grid cell) whose bounds are
 * far from the query without recomputing their shapes; they must still find exactly what testing every collider finds.
 */
class LargeColliderQueriesTest {
  @Test
  void gridQueriesFindWhatTestingEveryColliderFinds() {
    final var scene = new Scene();
    final var rnd = new Random(79L);
    for (int i = 0; i < 60; i++) { // large boxes, turned, some of them scaled
      final var e = new Entity("large" + i);
      e.transform().position().set(rnd.nextFloat() * 80f - 40f, rnd.nextFloat() * 10f - 5f,
          rnd.nextFloat() * 80f - 40f);
      e.transform().setEulerDegrees(rnd.nextFloat() * 90f, rnd.nextFloat() * 360f, 0f);
      if (i % 3 == 0) {
        e.transform().scale().set(1.5f, 0.5f, 1f);
      }
      e.add(new BoxCollider(2f + 3f * rnd.nextFloat(), 1f + 2f * rnd.nextFloat(), 2f + 3f * rnd.nextFloat()));
      scene.add(e);
    }
    for (int i = 0; i < 100; i++) { // small ones, in the grid's cells
      final var e = new Entity("small" + i);
      e.transform().position().set(rnd.nextFloat() * 80f - 40f, rnd.nextFloat() * 10f - 5f,
          rnd.nextFloat() * 80f - 40f);
      e.add(i % 2 == 0 ? new SphereCollider(0.3f + rnd.nextFloat()) : new CapsuleCollider(0.3f, 1f));
      scene.add(e);
    }
    final var ground = new Entity("ground");
    ground.transform().position().set(-50f, -8f, -50f);
    ground.add(Heightfield.generate(51, 51, 2f, (x, z) -> 3f * Heightfield.fbm(x, z, 0.05f, 3, 2L)).collider());
    scene.add(ground);
    scene.flush();

    final var grid = new PhysicsSystem(new MessageService());
    grid.syncQueries(scene);
    final var brute = new PhysicsSystem(new MessageService());
    brute.bruteForceBroadphase = true;
    brute.syncQueries(scene);
    assertTrue(grid.stats().cellSize < 4.5f, "large boxes are bigger than a cell: " + grid.stats().cellSize);

    int hits = 0;
    int overlaps = 0;
    for (int i = 0; i < 3000; i++) {
      final var o = new Vector3f(rnd.nextFloat() * 100f - 50f, rnd.nextFloat() * 30f - 10f,
          rnd.nextFloat() * 100f - 50f);
      final var d = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.7f, rnd.nextFloat() - 0.5f);
      final var a = grid.raycast(scene, o, d, 60f, c -> true);
      final var b = brute.raycast(scene, o, d, 60f, c -> true);
      assertEquals(b.isPresent(), a.isPresent(), "ray " + o + " " + d);
      if (a.isPresent()) {
        hits++;
        assertEquals(b.get().distance(), a.get().distance(), 1e-5f, "ray " + o + " " + d);
      }
      final float r = 0.05f + 3f * rnd.nextFloat();
      final var sa = new HashSet<>(grid.overlapSphere(scene, o, r, c -> true));
      final var sb = new HashSet<>(brute.overlapSphere(scene, o, r, c -> true));
      assertEquals(sb, sa, "sphere " + o + " " + r);
      final var top = new Vector3f(o).add(d.normalize(2f * rnd.nextFloat()));
      final var ca = new HashSet<>(grid.overlapCapsule(scene, o, top, r, c -> true));
      final var cb = new HashSet<>(brute.overlapCapsule(scene, o, top, r, c -> true));
      assertEquals(cb, ca, "capsule " + o + " " + top + " " + r);
      overlaps += sa.size() + ca.size();
    }
    assertTrue(hits > 1000 && overlaps > 1000, hits + " hits, " + overlaps + " overlaps");
  }
}
