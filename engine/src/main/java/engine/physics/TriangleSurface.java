package engine.physics;

import org.joml.Matrix3f;
import org.joml.Vector3f;

import engine.spatial.SpatialGrid;

/**
 * A static surface made of triangles ({@link MeshCollider}, {@link HeightfieldCollider}): the narrow phase, the
 * queries and the shape casts test it triangle by triangle, on the triangles a query box selects. Triangles are
 * counter-clockwise seen from the front; a one-sided surface is solid from the front only. Valid after
 * {@link #refresh()}.
 */
abstract class TriangleSurface extends Collider {
  /** Whether the triangles push things out of both sides. */
  abstract boolean isTwoSided();

  /** World position of a corner (0, 1, 2) of a triangle. */
  abstract void vertex(int triangle, int corner, Vector3f dest);

  /** World unit normal of a triangle (its front). */
  abstract void normal(int triangle, Vector3f dest);

  /** Adds (at least) the triangles whose boxes overlap the given world box to {@code out}. */
  abstract void candidates(float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
      SpatialGrid.IntList out);

  /**
   * Nearest triangle hit by the ray (normalized direction) within {@code maxDistance}: {distance, triangle} or null.
   */
  abstract float[] ray(Vector3f o, Vector3f d, float maxDistance);

  @Override
  float cachedInnerRadius() {
    return 0f; // a surface has no inside
  }

  @Override
  float cachedVolume() {
    return 0f; // not part of a body's mass
  }

  @Override
  void addCachedInertia(float mass, Matrix3f dest) {
  }
}
