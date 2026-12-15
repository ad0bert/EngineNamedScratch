package engine.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.HeightfieldCollider;
import engine.physics.MeshCollider;
import engine.physics.PhysicsSystem;
import engine.render.Material;
import engine.render.NullRenderBackend;
import engine.resources.ResourceManager;

/** {@link Heightfield#collider} and the heightfield colliders {@link Terrain#build} gives its chunks. */
class TerrainHeightfieldColliderTest {
  /** 61 x 45 samples, 0.75 m apart: 60 x 44 cells, in 16-cell chunks 4 x 3 chunks, the last ones 12 cells. */
  private static Heightfield field() {
    return Heightfield.generate(61, 45, 0.75f, (x, z) -> 3f * Heightfield.fbm(x, z, 0.08f, 4, 5L) + 0.05f * x);
  }

  @Test
  void colliderHasTheFieldsGrid() {
    final var f = field();
    final var whole = f.collider();
    assertEquals(f.columns(), whole.columns());
    assertEquals(f.rows(), whole.rows());
    assertEquals(f.spacing(), whole.spacing());
    for (int r = 0; r < f.rows(); r++) {
      for (int c = 0; c < f.columns(); c++) {
        assertEquals(f.sample(c, r), whole.height(c, r), "sample " + c + ", " + r);
      }
    }
    // a piece: 12 x 8 cells from sample (48, 36), the last column and row of the field included
    final var piece = f.collider(48, 36, 12, 8);
    assertEquals(13, piece.columns());
    assertEquals(9, piece.rows());
    assertEquals(f.spacing(), piece.spacing());
    for (int r = 0; r < 9; r++) {
      for (int c = 0; c < 13; c++) {
        assertEquals(f.sample(48 + c, 36 + r), piece.height(c, r), "sample " + c + ", " + r);
      }
    }
    assertThrows(IllegalArgumentException.class, () -> f.collider(48, 36, 13, 8), "one column too many");
    assertThrows(IllegalArgumentException.class, () -> f.collider(0, 37, 1, 8), "one row too many");
    assertThrows(IllegalArgumentException.class, () -> f.collider(-1, 0, 1, 1));
    assertThrows(IllegalArgumentException.class, () -> f.collider(0, 0, 0, 1), "no cells");
  }

  @Test
  void physicsDoesNotDependOnTheTerrainPackage() throws IOException {
    final var dir = Path.of("src/main/java/engine/physics");
    assertTrue(Files.isDirectory(dir), "run from the engine module: " + dir.toAbsolutePath());
    try (var files = Files.list(dir)) {
      for (final var file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
        for (final var line : Files.readAllLines(file)) {
          assertTrue(!line.startsWith("import engine.terrain"), file + ": " + line);
        }
      }
    }
  }

  @Test
  void chunksCarryHeightfieldCollidersThatDownwardRaysHit() {
    final var f = field();
    final var scene = new Scene();
    final var settings = new Terrain.Settings();
    settings.chunkCells = 16;
    final var root = Terrain.build(scene, new ResourceManager(new NullRenderBackend()), f, new Material(), settings,
        "hills");
    root.transform().position().set(5f, -2f, -7f);
    scene.flush();
    assertEquals(0, scene.components(MeshCollider.class).size(), "no mesh colliders");
    final var colliders = scene.components(HeightfieldCollider.class);
    assertEquals(12, colliders.size(), "one per chunk");
    for (final var c : colliders) {
      // each covers exactly its chunk's cells, sharing the edge samples with its neighbours
      final var at = c.entity().transform().position();
      final int c0 = Math.round(at.x / f.spacing());
      final int r0 = Math.round(at.z / f.spacing());
      assertEquals(c0 == 48 ? 13 : 17, c.columns(), c.entity().name());
      assertEquals(r0 == 32 ? 13 : 17, c.rows(), c.entity().name());
      for (int r = 0; r < c.rows(); r++) {
        for (int col = 0; col < c.columns(); col++) {
          assertEquals(f.sample(c0 + col, r0 + r), c.height(col, r), c.entity().name());
        }
      }
    }

    final var physics = new PhysicsSystem(new MessageService());
    physics.syncQueries(scene);
    final float w = f.width();
    final float d = f.depth();
    final float seam = settings.chunkCells * f.spacing();
    final var rnd = new Random(79L);
    final List<float[]> points = new ArrayList<>(); // local (x, z)
    for (int i = 0; i < 600; i++) {
      points.add(new float[] { rnd.nextFloat() * w, rnd.nextFloat() * d });
    }
    for (int i = 0; i < 100; i++) { // on the seams between chunks, and on their corners
      points.add(new float[] { seam * (1 + rnd.nextInt(3)), rnd.nextFloat() * d });
      points.add(new float[] { rnd.nextFloat() * w, seam * (1 + rnd.nextInt(2)) });
    }
    for (int i = 0; i < 40; i++) {
      points.add(new float[] { seam * (1 + rnd.nextInt(3)), seam * (1 + rnd.nextInt(2)) });
    }
    for (int i = 0; i < 40; i++) { // on the outer edge
      points.add(new float[] { 0f, rnd.nextFloat() * d });
      points.add(new float[] { w, rnd.nextFloat() * d });
      points.add(new float[] { rnd.nextFloat() * w, 0f });
      points.add(new float[] { rnd.nextFloat() * w, d });
    }
    points.add(new float[] { 0f, 0f });
    points.add(new float[] { w, 0f });
    points.add(new float[] { 0f, d });
    points.add(new float[] { w, d });
    assertTrue(points.size() >= 1000, points.size() + " rays");
    final var down = new Vector3f(0f, -1f, 0f);
    for (final float[] p : points) {
      final var origin = new Vector3f(5f + p[0], 50f, -7f + p[1]);
      final var hit = physics.raycast(scene, origin, down, 100f);
      assertTrue(hit.isPresent(), "a downward ray at local (" + p[0] + ", " + p[1] + ") misses the terrain");
      assertEquals(-2f + f.heightAt(p[0], p[1]), hit.get().point().y, 1e-4f, "at local (" + p[0] + ", " + p[1] + ")");
    }
  }
}
