package engine.terrain;

/**
 * Where one terrain layer (grass, rock, sand, snow...) covers the ground in a {@link SplatMap}: a height range in
 * metres and a slope range in degrees (0 flat, 90 a vertical wall), each with a blend width for a soft edge. A limit
 * may be infinite (no limit on that side); the defaults of the factories are.
 *
 * <p>
 * The coverage at a sample is the product of its height and slope coverage. Each is 1 inside the range and 0 outside,
 * and changes linearly over a band of the blend width centred on each limit (so at the limit itself it is 0.5). A
 * blend width of 0 is a hard edge: the lower limit is inside the range, the upper one outside. A blend wider than the
 * range itself never reaches full coverage: the two bands overlap, so even the middle of the range is covered less
 * than 1 (a range of 1 m with a blend of 4 m covers its middle only 0.625). A NaN height or slope is outside every
 * range (coverage 0), so in a {@link SplatMap} such a sample goes to the first layer.
 *
 * <pre>{@code
 * SplatRule.height(Float.NEGATIVE_INFINITY, 1f, 0.5f)          // sand below 1 m
 * SplatRule.height(1f, 60f, 0.5f).withSlope(0f, 35f, 5f)       // grass above it, where it is not steep
 * SplatRule.slope(40f, 90f, 5f)                                // rock on steep slopes, at any height
 * }</pre>
 *
 * @param minHeight lowest height covered, metres
 * @param maxHeight highest height covered, metres
 * @param heightBlend width of the soft band round each height limit, metres (0: hard edge)
 * @param minSlope least slope covered, degrees
 * @param maxSlope steepest slope covered, degrees
 * @param slopeBlend width of the soft band round each slope limit, degrees (0: hard edge)
 */
public record SplatRule(float minHeight, float maxHeight, float heightBlend, float minSlope, float maxSlope,
    float slopeBlend) {

  /**
   * Checks the ranges.
   *
   * @throws IllegalArgumentException if a value is NaN, a blend width is negative or infinite, or a minimum is above
   *           its maximum (the message names the value)
   */
  public SplatRule {
    range("height", minHeight, maxHeight, heightBlend);
    range("slope", minSlope, maxSlope, slopeBlend);
  }

  /**
   * A rule by height alone ({@code min..max} metres, any slope).
   *
   * @throws IllegalArgumentException if a value is NaN, {@code blend} is negative or infinite, or {@code min > max}
   */
  public static SplatRule height(float min, float max, float blend) {
    return new SplatRule(min, max, blend, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 0f);
  }

  /**
   * A rule by slope alone ({@code min..max} degrees, any height).
   *
   * @throws IllegalArgumentException if a value is NaN, {@code blend} is negative or infinite, or {@code min > max}
   */
  public static SplatRule slope(float min, float max, float blend) {
    return new SplatRule(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 0f, min, max, blend);
  }

  /** A rule that covers everything (any height, any slope). */
  public static SplatRule everywhere() {
    return new SplatRule(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 0f, Float.NEGATIVE_INFINITY,
        Float.POSITIVE_INFINITY, 0f);
  }

  /**
   * This rule with the height range replaced.
   *
   * @throws IllegalArgumentException if a value is NaN, {@code blend} is negative or infinite, or {@code min > max}
   */
  public SplatRule withHeight(float min, float max, float blend) {
    return new SplatRule(min, max, blend, this.minSlope, this.maxSlope, this.slopeBlend);
  }

  /**
   * This rule with the slope range replaced.
   *
   * @throws IllegalArgumentException if a value is NaN, {@code blend} is negative or infinite, or {@code min > max}
   */
  public SplatRule withSlope(float min, float max, float blend) {
    return new SplatRule(this.minHeight, this.maxHeight, this.heightBlend, min, max, blend);
  }

  /** How much this rule covers a sample of {@code height} metres and {@code slope} degrees, 0..1. */
  public float coverage(float height, float slope) {
    return edges(height, this.minHeight, this.maxHeight, this.heightBlend)
        * edges(slope, this.minSlope, this.maxSlope, this.slopeBlend);
  }

  private static float edges(float x, float min, float max, float blend) {
    return Math.min(edge(x - min, blend, true), edge(max - x, blend, false));
  }

  /** 1 well inside the limit ({@code d} > 0), 0 well outside, linear over {@code blend}; NaN counts as outside. */
  private static float edge(float d, float blend, boolean inclusive) {
    if (Float.isNaN(d)) {
      return 0f;
    }
    if (blend == 0f || Float.isInfinite(d)) {
      return d > 0f || inclusive && d == 0f ? 1f : 0f;
    }
    return Math.max(0f, Math.min(1f, d / blend + 0.5f));
  }

  private static void range(String what, float min, float max, float blend) {
    if (Float.isNaN(min) || Float.isNaN(max)) {
      throw new IllegalArgumentException("splat rule " + what + " limits must not be NaN");
    }
    if (min > max) {
      throw new IllegalArgumentException("splat rule min " + what + " " + min + " is above max " + what + " " + max);
    }
    if (!(blend >= 0f) || Float.isInfinite(blend)) {
      throw new IllegalArgumentException("splat rule " + what + " blend width must be finite and >= 0, got " + blend);
    }
  }
}
