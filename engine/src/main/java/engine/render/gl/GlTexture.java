package engine.render.gl;

import java.nio.ByteBuffer;
import java.util.function.Supplier;

import com.jogamp.opengl.GL3;

import engine.render.GpuTexture;
import engine.render.ImageData;
import engine.render.TextureOptions;

final class GlTexture implements GpuTexture {
  private final Supplier<GL3> glSupplier;
  private final int id;

  private final TextureOptions options;

  /** @param srgb decode from sRGB when sampled (colour images) */
  GlTexture(Supplier<GL3> glSupplier, ImageData image, boolean srgb) {
    this(glSupplier, image, srgb ? TextureOptions.COLOR : TextureOptions.DATA);
  }

  GlTexture(Supplier<GL3> glSupplier, ImageData image, TextureOptions options) {
    this.glSupplier = glSupplier;
    this.options = options;
    final var gl = glSupplier.get();
    final int[] ids = new int[1];
    gl.glGenTextures(1, ids, 0);
    this.id = ids[0];
    upload(gl, image);
    gl.glTexParameteri(GL3.GL_TEXTURE_2D, GL3.GL_TEXTURE_MIN_FILTER, minFilter(options));
    gl.glTexParameteri(GL3.GL_TEXTURE_2D, GL3.GL_TEXTURE_MAG_FILTER, GL3.GL_LINEAR);
    gl.glTexParameteri(GL3.GL_TEXTURE_2D, GL3.GL_TEXTURE_WRAP_S, wrap(options));
    gl.glTexParameteri(GL3.GL_TEXTURE_2D, GL3.GL_TEXTURE_WRAP_T, wrap(options));
  }

  /** The minification filter for {@code options}: trilinear with mipmaps, else linear. */
  static int minFilter(TextureOptions options) {
    return options.mipmaps() ? GL3.GL_LINEAR_MIPMAP_LINEAR : GL3.GL_LINEAR;
  }

  /** The wrap mode (both axes) for {@code options}. */
  static int wrap(TextureOptions options) {
    return options.clamp() ? GL3.GL_CLAMP_TO_EDGE : GL3.GL_REPEAT;
  }

  /** The internal format for {@code options}. */
  static int internalFormat(TextureOptions options) {
    return options.srgb() ? GL3.GL_SRGB8_ALPHA8 : GL3.GL_RGBA8;
  }

  /** Replaces the pixels (the size may change), e.g. after a font atlas gained glyphs. */
  void upload(GL3 gl, ImageData image) {
    gl.glBindTexture(GL3.GL_TEXTURE_2D, this.id);
    gl.glPixelStorei(GL3.GL_UNPACK_ALIGNMENT, 1);
    gl.glTexImage2D(GL3.GL_TEXTURE_2D, 0, internalFormat(this.options), image.width(), image.height(), 0,
        GL3.GL_RGBA, GL3.GL_UNSIGNED_BYTE, ByteBuffer.wrap(image.rgba()));
    if (this.options.mipmaps()) {
      gl.glGenerateMipmap(GL3.GL_TEXTURE_2D);
    }
  }

  void bind(GL3 gl, int unit) {
    gl.glActiveTexture(GL3.GL_TEXTURE0 + unit);
    gl.glBindTexture(GL3.GL_TEXTURE_2D, this.id);
  }

  @Override
  public void dispose() {
    this.glSupplier.get().glDeleteTextures(1, new int[] { this.id }, 0);
  }
}
