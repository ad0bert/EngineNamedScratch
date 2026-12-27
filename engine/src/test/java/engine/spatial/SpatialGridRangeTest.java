package engine.spatial;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Coordinates far outside the grid's cell range go to the large list instead of overflowing the cell loops. */
class SpatialGridRangeTest {
  private static final float[] EXTREMES = { Float.MAX_VALUE, -Float.MAX_VALUE, 1.5e10f, -1e12f, 1e30f,
      Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN };

  @Test
  void insertAndBoxQueriesAcceptAnyMagnitude() {
    for (final float cellSize : new float[] { 0.5f, 2f, 64f }) {
      final var grid = new SpatialGrid(cellSize);
      grid.insert(0, 1f, 1f, 1f, 0.2f); // a normal one, so the box queries have cells to visit
      int id = 1;
      for (final float v : EXTREMES) {
        for (int a = 0; a < 3; a++) {
          final float x = a == 0 ? v : 0f;
          final float y = a == 1 ? v : 0f;
          final float z = a == 2 ? v : 0f;
          final int i = id++;
          assertDoesNotThrow(() -> grid.insert(i, x, y, z, 0.3f), "at " + x + " " + y + " " + z);
          final int j = id++;
          assertDoesNotThrow(() -> grid.insert(j, x, y, z, Float.MAX_VALUE), "big at " + x + " " + y + " " + z);
          assertDoesNotThrow(() -> grid.forEachCellInBox(x - 1f, y - 1f, z - 1f, x + 1f, y + 1f, z + 1f,
              (ids, x0, y0, z0, x1, y1, z1) -> { }));
          assertDoesNotThrow(() -> grid.forEachCellInBox(x - Float.MAX_VALUE, y - Float.MAX_VALUE,
              z - Float.MAX_VALUE, x + Float.MAX_VALUE, y + Float.MAX_VALUE, z + Float.MAX_VALUE,
              (ids, x0, y0, z0, x1, y1, z1) -> { }));
        }
      }
      for (final float lo : EXTREMES) {
        for (final float hi : EXTREMES) {
          assertDoesNotThrow(() -> grid.forEachCellInBox(lo, lo, lo, hi, hi, hi, (ids, x0, y0, z0, x1, y1, z1) -> { }));
        }
      }
      // the normal one is still found, and every id is either in a cell or in the large list
      final Set<Integer> inCells = new HashSet<>();
      grid.forEachCellInBox(0f, 0f, 0f, 2f, 2f, 2f, (ids, x0, y0, z0, x1, y1, z1) -> {
        for (int k = 0; k < ids.size(); k++) {
          inCells.add(ids.get(k));
        }
      });
      assertTrue(inCells.contains(0));
      final Set<Integer> all = new HashSet<>();
      grid.forEachCell((ids, x0, y0, z0, x1, y1, z1) -> {
        for (int k = 0; k < ids.size(); k++) {
          all.add(ids.get(k));
        }
      });
      for (int k = 0; k < grid.large().size(); k++) {
        all.add(grid.large().get(k));
      }
      assertEquals(id, all.size());
      // the occupied extent stays small, so walking it stays cheap
      for (int a = 0; a < 3; a++) {
        assertTrue(grid.maxCell(a) - grid.minCell(a) < 4, "extent " + grid.minCell(a) + ".." + grid.maxCell(a));
      }
    }
  }

  @Test
  void spheresBeyondTheRangeGoToTheLargeListAndBackWhenTheyReturn() {
    final var grid = new SpatialGrid(1f);
    grid.insert(5, 0.5f, 4_000_000.5f, 0.5f, 0.2f); // within 2^22 cells: in the cells as before
    assertEquals(0, grid.large().size());
    assertEquals(1, grid.occupiedCells());
    grid.insert(5, 0.5f, 5_000_000.5f, 0.5f, 0.2f); // beyond: large list
    assertEquals(1, grid.large().size());
    assertEquals(0, grid.occupiedCells());
    grid.insert(5, 0.5f, 3.5f, 0.5f, 0.2f);
    assertEquals(0, grid.large().size());
    assertEquals(1, grid.occupiedCells());
    grid.remove(5);
    assertEquals(0, grid.large().size());
    assertEquals(0, grid.occupiedCells());
  }
}
