package engine.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import engine.render.ImageData;

class SplatMapTest {
  private static final float INF = Float.POSITIVE_INFINITY;

  private static final SplatRule SAND = SplatRule.height(-INF, 1f, 0f);
  private static final SplatRule GRASS = SplatRule.height(1f, INF, 0f);
  private static final SplatRule ROCK = SplatRule.slope(40f, 90f, 0f);

  private static int weight(ImageData map, int c, int r, int layer) {
    return map.rgba()[(r * map.width() + c) * 4 + layer] & 0xFF;
  }

  private static void assertSumsTo255(ImageData map) {
    for (int r = 0; r < map.height(); r++) {
      for (int c = 0; c < map.width(); c++) {
        int sum = 0;
        for (int k = 0; k < 4; k++) {
          sum += weight(map, c, r, k);
        }
        assertEquals(255, sum, 2, "weights of texel (" + c + ", " + r + ")");
      }
    }
  }

  @Test
  void oneTexelPerSample() {
    final var field = Heightfield.generate(7, 5, 2f, (x, z) -> 0f);
    final var map = SplatMap.build(field, SAND, GRASS);
    assertEquals(7, map.width());
    assertEquals(5, map.height());
    assertEquals(7 * 5 * 4, map.rgba().length);
  }

  @Test
  void flatFieldBelowOneMetreIsAllSand() {
    final var field = Heightfield.generate(9, 9, 1f, (x, z) -> 0f);
    final var map = SplatMap.build(field, SAND, GRASS);
    for (int r = 0; r < 9; r++) {
      for (int c = 0; c < 9; c++) {
        assertEquals(255, weight(map, c, r, 0));
        assertEquals(0, weight(map, c, r, 1));
        assertEquals(0, weight(map, c, r, 2));
        assertEquals(0, weight(map, c, r, 3));
      }
    }
  }

  @Test
  void sixtyDegreeSlopeIsAllRock() {
    final float tan60 = (float) Math.tan(Math.toRadians(60));
    final var field = Heightfield.generate(9, 9, 1f, (x, z) -> x * tan60);
    final var map = SplatMap.build(field, SAND, GRASS, ROCK);
    for (int r = 0; r < 9; r++) {
      for (int c = 0; c < 9; c++) {
        assertEquals(255, weight(map, c, r, 2), "rock at (" + c + ", " + r + ")");
      }
    }
  }

  @Test
  void onlyTheSlopedPartIsRock() {
    final float tan60 = (float) Math.tan(Math.toRadians(60));
    // flat for x < 8, a 60 degree slope from there
    final var field = Heightfield.generate(17, 5, 1f, (x, z) -> Math.max(0f, x - 8f) * tan60);
    final var map = SplatMap.build(field, SAND, GRASS, ROCK);
    for (int r = 0; r < 5; r++) {
      for (int c = 0; c < 7; c++) {
        assertEquals(255, weight(map, c, r, 0), "sand on the flat at (" + c + ", " + r + ")");
      }
      for (int c = 9; c < 17; c++) {
        assertEquals(255, weight(map, c, r, 2), "rock on the slope at (" + c + ", " + r + ")");
      }
    }
    assertSumsTo255(map);
  }

  @Test
  void slopeIsMeasuredFromTheNormal() {
    final float tan30 = (float) Math.tan(Math.toRadians(30));
    final var field = Heightfield.generate(5, 5, 0.5f, (x, z) -> z * tan30);
    assertEquals(30f, SplatMap.slope(field, 2, 2, new org.joml.Vector3f()), 0.01f);
    assertEquals(0f, SplatMap.slope(Heightfield.generate(3, 3, 1f, (x, z) -> 4f), 1, 1, new org.joml.Vector3f()),
        1e-4f);
  }

  @Test
  void uncoveredSamplesGoToTheFirstLayer() {
    final var field = Heightfield.generate(4, 4, 1f, (x, z) -> 50f);
    final var map = SplatMap.build(field, SplatRule.height(0f, 1f, 0f), SplatRule.height(2f, 3f, 0f));
    assertEquals(255, weight(map, 2, 2, 0));
    final var none = SplatMap.build(field);
    assertEquals(255, weight(none, 1, 1, 0));
    assertSumsTo255(none);
  }

  @Test
  void laterRulesAreDrawnOverEarlierOnes() {
    final var field = Heightfield.generate(4, 4, 1f, (x, z) -> 5f);
    final var map = SplatMap.build(field, SplatRule.everywhere(), SplatRule.everywhere().withHeight(0f, 10f, 0f),
        SplatRule.height(4f, 6f, 0f), SplatRule.height(100f, 200f, 0f));
    assertEquals(0, weight(map, 1, 1, 0));
    assertEquals(0, weight(map, 1, 1, 1));
    assertEquals(255, weight(map, 1, 1, 2));
    assertEquals(0, weight(map, 1, 1, 3));
  }

  @Test
  void weightsSumTo255OnRoughTerrain() {
    final var field = Heightfield.generate(65, 65, 1f, (x, z) -> 30f * Heightfield.fbm(x, z, 0.05f, 5, 7L));
    final var map = SplatMap.build(field, SplatRule.height(-INF, 0f, 3f), SplatRule.height(0f, INF, 3f),
        SplatRule.slope(25f, 90f, 10f), SplatRule.height(15f, INF, 4f).withSlope(0f, 35f, 10f));
    assertSumsTo255(map);
    // each layer appears somewhere: the rules overlap and blend
    for (int k = 0; k < 4; k++) {
      boolean seen = false;
      for (int i = k; i < map.rgba().length; i += 4) {
        seen |= (map.rgba()[i] & 0xFF) > 0;
      }
      assertTrue(seen, "layer " + (k + 1));
    }
  }

  @Test
  void heightBlendIsSmoothAlongARamp() {
    // 0..10 m over 101 samples: 0.1 m per sample (about 5.7 degrees, no slope rule here)
    final var field = Heightfield.generate(101, 2, 1f, (x, z) -> x * 0.1f);
    final float blend = 2f;
    final var map = SplatMap.build(field, SplatRule.height(-INF, 5f, blend), SplatRule.height(5f, INF, blend));
    final float maxStep = 255f * 0.1f / blend + 2f; // the change w allows per sample, plus rounding
    int blended = 0;
    for (int c = 1; c < 101; c++) {
      final int sand = weight(map, c, 0, 0);
      final int grass = weight(map, c, 0, 1);
      final int prevSand = weight(map, c - 1, 0, 0);
      final int prevGrass = weight(map, c - 1, 0, 1);
      assertTrue(sand <= prevSand, "sand falls monotonically at " + c);
      assertTrue(grass >= prevGrass, "grass rises monotonically at " + c);
      assertTrue(grass - prevGrass <= maxStep, "grass step " + (grass - prevGrass) + " at " + c);
      assertTrue(prevSand - sand <= maxStep, "sand step " + (prevSand - sand) + " at " + c);
      if (sand > 0 && grass > 0) {
        blended++;
      }
    }
    assertEquals(255, weight(map, 0, 0, 0));
    assertEquals(255, weight(map, 100, 0, 1));
    // the band is 2 m wide: about 20 samples are mixed (the limit at 5 m is half and half)
    assertTrue(blended >= 18 && blended <= 21, "blended samples: " + blended);
    assertEquals(128, weight(map, 50, 0, 1), 1);
    assertSumsTo255(map);
  }

  @Test
  void zeroBlendIsAHardEdge() {
    final var field = Heightfield.generate(101, 2, 1f, (x, z) -> x * 0.1f);
    final var map = SplatMap.build(field, SplatRule.height(-INF, 5f, 0f), SplatRule.height(5f, INF, 0f));
    for (int c = 0; c < 101; c++) {
      final int grass = weight(map, c, 0, 1);
      assertTrue(grass == 0 || grass == 255, "hard edge at " + c);
    }
  }

  @Test
  void slopeBlendIsSmooth() {
    final var rule = SplatRule.slope(40f, 90f, 10f);
    assertEquals(0f, rule.coverage(0f, 34.9f));
    assertEquals(0.5f, rule.coverage(0f, 40f), 1e-6f);
    assertEquals(1f, rule.coverage(0f, 45.1f));
    float last = 0f;
    for (float s = 30f; s <= 50f; s += 0.5f) {
      final float cover = rule.coverage(0f, s);
      assertTrue(cover >= last && cover - last <= 0.5f / 10f + 1e-5f);
      last = cover;
    }
  }

  @Test
  void invalidInputIsRejected() {
    final var field = Heightfield.generate(3, 3, 1f, (x, z) -> 0f);
    final var tooMany = SplatMap.MAX_LAYERS + 1;
    final List<SplatRule> five = new ArrayList<>();
    for (int i = 0; i < tooMany; i++) {
      five.add(SplatRule.everywhere());
    }
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatMap.build(field, five)).getMessage()
        .contains("at most 4"));
    assertTrue(assertThrows(NullPointerException.class, () -> SplatMap.build(null, SAND)).getMessage()
        .contains("field"));
    assertTrue(assertThrows(NullPointerException.class, () -> SplatMap.build(field, (List<SplatRule>) null))
        .getMessage().contains("rules"));
    assertTrue(assertThrows(NullPointerException.class, () -> SplatMap.build(field, SAND, null)).getMessage()
        .contains("rule 2"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatRule.height(0f, 1f, -1f)).getMessage()
        .contains("blend"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatRule.slope(0f, 90f, -0.5f)).getMessage()
        .contains("slope blend"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatRule.height(Float.NaN, 1f, 0f)).getMessage()
        .contains("NaN"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatRule.slope(0f, Float.NaN, 0f)).getMessage()
        .contains("NaN"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatRule.height(0f, 1f, Float.NaN)).getMessage()
        .contains("blend"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SplatRule.height(2f, 1f, 0f)).getMessage()
        .contains("above"));
  }

  @Test
  void terrainBuildIsUnchanged() {
    // the splat map is separate: chunk meshes keep their vertex layout
    final var field = Heightfield.generate(5, 5, 1f, (x, z) -> x);
    final var mesh = Terrain.chunkMesh(field, 0, 0, 4, 4, 1, 4f, 0f);
    assertEquals(25 * engine.render.MeshData.FLOATS_PER_VERTEX, mesh.vertices().length);
  }
}
