package engine.render;

/**
 * How a texture is stored and sampled, for {@link RenderBackend#createTexture(ImageData, TextureOptions)}.
 *
 * <ul>
 * <li>{@link #COLOR}: colour images (albedo, emissive), decoded from sRGB, repeating, mipmapped. What
 * {@code createTexture(image)} makes.</li>
 * <li>{@link #DATA}: data used as stored (normal, height, specular, roughness maps), repeating, mipmapped. What
 * {@code createTexture(image, false)} makes.</li>
 * <li>{@link #DATA_CLAMPED}: data that covers an area exactly once, such as a {@link engine.terrain.SplatMap}: used as
 * stored, clamped to the edge texels (nothing bleeds in from the opposite edge) and filtered linearly between texels
 * without mipmaps (no blur across texels in the distance).</li>
 * </ul>
 *
 * @param srgb decode from sRGB when sampled (colour images); false: used as stored
 * @param clamp clamp texture coordinates to the edge texels instead of repeating the image
 * @param mipmaps make mipmaps and filter between them in the distance; false: linear filtering of the full image only
 */
public record TextureOptions(boolean srgb, boolean clamp, boolean mipmaps) {
  /** A colour image: sRGB, repeating, mipmapped. */
  public static final TextureOptions COLOR = new TextureOptions(true, false, true);
  /** Data used as stored: linear, repeating, mipmapped. */
  public static final TextureOptions DATA = new TextureOptions(false, false, true);
  /** Data covering an area once: linear, clamped to the edge, no mipmaps. */
  public static final TextureOptions DATA_CLAMPED = new TextureOptions(false, true, false);
}
