package engine.terrain;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.joml.Vector3f;

import engine.render.ImageData;

/**
 * Computes how much of each of up to four terrain layers covers each sample of a {@link Heightfield}, by height and
 * slope ({@link SplatRule}), packed into an RGBA image: R, G, B and A are the weights of layers 1 to 4, 0..255, and
 * add up to 255 in every texel. {@link Terrain.Settings#splat} computes it and blends the layers' textures with the
 * built-in splat shader; a shader of your own can use it too (pass the image as a texture made with
 * {@link engine.render.TextureOptions#DATA_CLAMPED} in {@code Material.params}).
 *
 * <p>
 * <b>Weights.</b> Rules are applied in order, each drawn over the ones before it: layer {@code i} gets its coverage
 * times what the later layers leave uncovered ({@code w[i] = cover[i] * (1 - cover[i+1]) * ... * (1 - cover[n])}),
 * and whatever no rule covers goes to the <b>first layer</b> (also a sample with a NaN height, which no rule
 * covers). So put the base ground (sand, grass) first and what
 * should win where it applies (rock on steep slopes, snow on peaks) last. Layers without a rule get 0.
 *
 * <p>
 * <b>Slope</b> is the angle in degrees between a sample's smooth normal ({@link Heightfield#normal}, the one the
 * terrain mesh uses) and straight up: 0 flat, 90 vertical.
 *
 * <p>
 * <b>Texels.</b> The image is {@code columns x rows}, one texel per sample: texel (c, r), at byte offset
 * {@code (r * columns + c) * 4}, holds the weights of {@link Heightfield#sample(int, int) sample(c, r)}, which is at
 * local (x, z) = (c * spacing, r * spacing) of the terrain (its root entity's space). {@link ImageData} rows are
 * stored bottom-to-top, so texel row r is at texture v = (r + 0.5) / rows: the texture coordinate of local (x, z) is
 * {@code ((x / spacing + 0.5) / columns, (z / spacing + 0.5) / rows)}. From a {@link Terrain} chunk's uv (metres
 * divided by {@code Settings.textureSize}) that is, in GLSL:
 *
 * <pre>{@code
 * vec2 splatUv = (vUv * uTextureSize / uSpacing + 0.5) / vec2(uColumns, uRows);
 * vec4 w = texture(uSplat, splatUv);   // w.r + w.g + w.b + w.a == 1 (filtered linearly, still sums to 1)
 * }</pre>
 */
public final class SplatMap {
  /** The most layers (and rules) a map holds: one per RGBA channel. */
  public static final int MAX_LAYERS = 4;

  private SplatMap() {
  }

  /** Like {@link #build(Heightfield, List)}. */
  public static ImageData build(Heightfield field, SplatRule... rules) {
    Objects.requireNonNull(rules, "rules");
    return build(field, Arrays.asList(rules));
  }

  /**
   * The splat map of {@code field}: one texel per sample, R, G, B, A the weights of the layers of {@code rules} 1 to 4
   * (see the class comment for how they are computed and how texels map to the terrain).
   *
   * @param rules one rule per layer, in layer order; none gives the first layer everywhere
   * @throws NullPointerException if {@code field}, {@code rules} or a rule is null (the message names it)
   * @throws IllegalArgumentException if there are more than {@value #MAX_LAYERS} rules
   */
  public static ImageData build(Heightfield field, List<SplatRule> rules) {
    Objects.requireNonNull(field, "field");
    Objects.requireNonNull(rules, "rules");
    if (rules.size() > MAX_LAYERS) {
      throw new IllegalArgumentException("a splat map has at most " + MAX_LAYERS + " layers, got " + rules.size()
          + " rules");
    }
    for (int i = 0; i < rules.size(); i++) {
      Objects.requireNonNull(rules.get(i), "rule " + (i + 1));
    }
    final int columns = field.columns();
    final int rows = field.rows();
    final byte[] rgba = new byte[columns * rows * 4];
    final float[] w = new float[MAX_LAYERS];
    final int[] out = new int[MAX_LAYERS];
    final var n = new Vector3f();
    for (int r = 0; r < rows; r++) {
      for (int c = 0; c < columns; c++) {
        weights(rules, field.sample(c, r), slope(field, c, r, n), w);
        quantize(w, out);
        final int o = (r * columns + c) * 4;
        for (int k = 0; k < MAX_LAYERS; k++) {
          rgba[o + k] = (byte) out[k];
        }
      }
    }
    return new ImageData(columns, rows, rgba);
  }

  /** The slope at sample (c, r) in degrees: 0 flat, 90 vertical. */
  static float slope(Heightfield field, int c, int r, Vector3f scratch) {
    field.normal(c, r, scratch);
    return (float) Math.toDegrees(Math.acos(Math.max(-1f, Math.min(1f, scratch.y))));
  }

  /** The layer weights (0..1, summing to 1) of a sample of {@code height} and {@code slope} into {@code dest}. */
  static void weights(List<SplatRule> rules, float height, float slope, float[] dest) {
    Arrays.fill(dest, 0f);
    float uncovered = 1f; // what the later rules leave for this one
    for (int i = rules.size() - 1; i >= 0; i--) {
      final float cover = rules.get(i).coverage(height, slope);
      dest[i] = cover * uncovered;
      uncovered *= 1f - cover;
    }
    dest[0] += uncovered;
  }

  /** Rounds weights summing to 1 to bytes summing to exactly 255 (largest remainders get the leftover units). */
  static void quantize(float[] w, int[] out) {
    int sum = 0;
    for (int k = 0; k < MAX_LAYERS; k++) {
      out[k] = (int) Math.floor(w[k] * 255f);
      sum += out[k];
    }
    while (sum < 255) {
      int best = 0;
      float bestRest = Float.NEGATIVE_INFINITY;
      for (int k = 0; k < MAX_LAYERS; k++) {
        final float rest = w[k] * 255f - out[k];
        if (rest > bestRest) {
          bestRest = rest;
          best = k;
        }
      }
      out[best]++;
      sum++;
    }
    while (sum > 255) { // float error only
      int k = 0;
      while (out[k] == 0) {
        k++;
      }
      out[k]--;
      sum--;
    }
  }
}
