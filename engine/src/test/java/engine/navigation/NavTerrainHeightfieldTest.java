package engine.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;
import engine.physics.BoxCollider;
import engine.physics.HeightfieldCollider;
import engine.physics.MeshCollider;
import engine.physics.PhysicsSystem;
import engine.render.Material;
import engine.render.NullRenderBackend;
import engine.resources.ResourceManager;
import engine.terrain.Heightfield;
import engine.terrain.Terrain;

/**
 * A grid baked over a terrain from {@link Terrain#build} (heightfield chunk colliders) is the grid baked over the same
 * terrain with the chunk {@link MeshCollider}s it used to get: the same walkable floors at the same heights, the same
 * cells blocked by boxes, and two floors under a box floating over the ground.
 */
class NavTerrainHeightfieldTest {
  private static final float ROOT_X = -24f;
  private static final float ROOT_Y = -1f;
  private static final float ROOT_Z = -18f;

  /** 65 x 49 samples, 0.75 m apart (48 x 36 m), hilly, with some slopes too steep to walk. */
  private static Heightfield field() {
    return Heightfield.generate(65, 49, 0.75f, (x, z) -> 7f * Heightfield.fbm(x, z, 0.07f, 4, 17L));
  }

  /** The level: the terrain (heightfield chunks, or mesh chunks built the old way), boxes on it, one floating. */
  private static Scene level(Heightfield f, boolean meshes) {
    final var scene = new Scene();
    final var settings = new Terrain.Settings();
    settings.chunkCells = 16;
    settings.colliders = !meshes;
    final var root = Terrain.build(scene, new ResourceManager(new NullRenderBackend()), f, new Material(), settings,
        "hills");
    root.transform().position().set(ROOT_X, ROOT_Y, ROOT_Z);
    scene.flush();
    if (meshes) { // what Terrain.build did before: a mesh collider of the full-detail surface without skirts
      for (final var chunk : scene.entities()) {
        if (chunk.name().startsWith("hills-")) {
          final var at = chunk.transform().position();
          final int c0 = Math.round(at.x / f.spacing());
          final int r0 = Math.round(at.z / f.spacing());
          final int w = Math.min(settings.chunkCells, f.columns() - 1 - c0);
          final int d = Math.min(settings.chunkCells, f.rows() - 1 - r0);
          chunk.add(new MeshCollider(Terrain.chunkMesh(f, c0, r0, w, d, 1, settings.textureSize, 0f)));
        }
      }
    }
    // boxes standing on the ground, one across a chunk seam (x = 12 m local)
    box(scene, f, 6f, 6f, 1f, 1f, 0.6f, 0f);
    box(scene, f, 12f, 20f, 1.5f, 0.75f, 1f, 0f);
    box(scene, f, 30f, 10f, 0.5f, 2f, 0.4f, 0f);
    // a box floating over the ground (its bottom 3.25 m over the highest ground below it): floors on it and under it
    box(scene, f, 36f, 27f, 2f, 2f, 0.25f, 3.25f);
    scene.flush();
    return scene;
  }

  /** A box of half extents (hx, hy, hz) at local (x, z), its bottom {@code lift} m over the ground's highest corner. */
  private static Entity box(Scene scene, Heightfield f, float x, float z, float hx, float hz, float hy, float lift) {
    float ground = -Float.MAX_VALUE;
    for (int i = 0; i < 4; i++) {
      ground = Math.max(ground, f.heightAt(x + ((i & 1) == 0 ? -hx : hx), z + ((i & 2) == 0 ? -hz : hz)));
    }
    final var e = new Entity(lift > 0f ? "floating" : "box");
    e.transform().position().set(ROOT_X + x, ROOT_Y + ground + lift + hy - (lift > 0f ? 0f : 0.2f), ROOT_Z + z);
    e.add(new BoxCollider(hx, hy, hz));
    scene.add(e);
    return e;
  }

  /**
   * Bakes over the terrain, the cell centres at local x = 0.1 + 0.5 i and z = 0.2 + 0.5 j: never on an edge of the
   * field's triangles, where the two triangles give the same height but either normal (a crease's two slopes), so that
   * the slope test does not depend on which of them a collider reports.
   */
  private static NavGrid bake(Scene scene) {
    final var physics = new PhysicsSystem(new MessageService());
    return NavGrid.bake(physics, scene, new NavGrid.Settings(), ROOT_X - 0.15f, -8f, ROOT_Z - 0.05f, ROOT_X + 48f,
        10f, ROOT_Z + 36f);
  }

  private static Object field(NavGrid grid, String name) throws ReflectiveOperationException {
    final Field f = NavGrid.class.getDeclaredField(name);
    f.setAccessible(true);
    return f.get(grid);
  }

  @Test
  void heightfieldChunksBakeLikeMeshChunks() throws ReflectiveOperationException {
    final var f = field();
    final var hfScene = level(f, false);
    final var meshScene = level(f, true);
    assertEquals(12, hfScene.components(HeightfieldCollider.class).size());
    assertEquals(0, hfScene.components(MeshCollider.class).size());
    assertEquals(12, meshScene.components(MeshCollider.class).size());
    assertEquals(0, meshScene.components(HeightfieldCollider.class).size());

    final var hf = bake(hfScene);
    final var mesh = bake(meshScene);
    assertEquals(mesh.width(), hf.width());
    assertEquals(mesh.depth(), hf.depth());
    final int walkable = mesh.walkableCount();
    assertEquals(walkable, hf.walkableCount());

    final float[] hfHeights = (float[]) field(hf, "heights");
    final float[] meshHeights = (float[]) field(mesh, "heights");
    int floors = 0;
    for (int i = 0; i < meshHeights.length; i++) {
      final int cell = i / NavGrid.MAX_FLOORS;
      final String where = "cell " + cell % mesh.width() + ", " + cell / mesh.width() + ", floor "
          + i % NavGrid.MAX_FLOORS;
      assertEquals(Float.isNaN(meshHeights[i]), Float.isNaN(hfHeights[i]), where);
      if (!Float.isNaN(meshHeights[i])) {
        floors++;
        assertEquals(meshHeights[i], hfHeights[i], 1e-3f, where);
      }
    }
    assertEquals(walkable, floors);
    int bare = 0; // cells without a floor: steep slopes and under the boxes
    for (int i = 0; i < meshHeights.length; i += NavGrid.MAX_FLOORS) {
      bare += Float.isNaN(meshHeights[i]) ? 1 : 0;
    }
    final int cells = mesh.width() * mesh.depth();
    assertTrue(walkable > cells / 2 && bare > 100, walkable + " floors, " + bare + " cells without one, of " + cells);
    assertTrue(Arrays.equals((boolean[]) field(mesh, "blocked"), (boolean[]) field(hf, "blocked")));

    for (final var grid : new NavGrid[] { hf, mesh }) {
      // the boxes on the ground take their cells: no floor at the ground there, only on top of them (if any)
      final float g = ROOT_Y + f.heightAt(6f, 6f);
      assertFalse(grid.isWalkable(new Vector3f(ROOT_X + 6f, g, ROOT_Z + 6f)), "under the first box");
      final float seam = ROOT_Y + f.heightAt(12f, 20f);
      assertFalse(grid.isWalkable(new Vector3f(ROOT_X + 12f, seam, ROOT_Z + 20f)), "under the box on the seam");
      // two floors under the floating box: the ground and its top
      final var under = new Vector3f(ROOT_X + 36f, ROOT_Y + f.heightAt(36f, 27f), ROOT_Z + 27f);
      assertTrue(grid.isWalkable(under), "the ground under the floating box");
      final var floating = hfScene.entities().stream().filter(e -> e.name().equals("floating")).findFirst().get();
      final var top = new Vector3f(floating.transform().position()).add(0f, 0.25f, 0f);
      assertTrue(grid.isWalkable(top), "a floor on top of the floating box");
      assertEquals(top.y, grid.floorHeight(top), 0.01f);
    }
  }
}
