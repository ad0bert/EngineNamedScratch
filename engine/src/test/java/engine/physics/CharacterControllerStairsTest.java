package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * A character controller moved by code straight down and up QA's stairs of #67: a platform from x = 2 to 6 and
 * z = -2 to 2 with its top at y = 1, and five 0.5 m deep steps of 1/6 m down its south (+z) side to the floor.
 */
class CharacterControllerStairsTest {
  private static final double DT = 1.0 / 60.0;
  /** Capsule: radius 0.3, half height 0.6, so its lower end is 0.9 below the entity origin. */
  private static final float FEET = 0.9f;
  private static final float HEIGHT = 1f;
  private static final float RISE = 1f / 6f;
  private static final int STEPS = 5;
  /** The stair ends here; the floor beyond it. */
  private static final float STAIR_END = 2f + 0.5f * STEPS;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();

  private void box(float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity("box");
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
  }

  private void stairs() {
    box(0f, -0.5f, 0f, 10f, 0.5f, 10f); // the floor, top at y = 0
    box(4f, HEIGHT / 2f, 0f, 2f, HEIGHT / 2f, 2f);
    for (int i = 1; i <= STEPS; i++) {
      final float top = HEIGHT - i * RISE;
      box(4f, top / 2f, 2.25f + 0.5f * (i - 1), 2f, top / 2f, 0.25f);
    }
  }

  /** Height of the platform, step or floor under (4, z). */
  private static float surface(float z) {
    if (z <= 2f) {
      return HEIGHT;
    }
    if (z >= STAIR_END) {
      return 0f;
    }
    return HEIGHT - RISE * (float) Math.ceil((z - 2f) / 0.5f);
  }

  private CharacterController character(float z, float feetY) {
    final var e = new Entity("player");
    e.transform().position().set(4f, feetY + FEET + 0.02f, z);
    e.add(new CapsuleCollider(0.3f, 0.6f));
    final var c = e.add(new CharacterController());
    this.scene.add(e);
    this.scene.flush();
    for (int i = 0; i < 10; i++) { // settle on the ground
      this.physics.update(this.scene, DT);
    }
    assertTrue(c.isGrounded());
    return c;
  }

  /**
   * Walks it at {@code speed} m/s along z until it passes {@code endZ} or 3 s have passed; checks the feet against the
   * surface under the capsule's axis every step and returns the time taken.
   */
  private double walk(CharacterController c, float speed, float endZ) {
    c.walk(0f, speed);
    final var p = c.entity().transform().position();
    double t = 0;
    while ((speed > 0f ? p.z < endZ : p.z > endZ) && t < 3.0) {
      this.physics.update(this.scene, DT);
      t += DT;
      final float feet = p.y - FEET;
      final float under = surface(p.z);
      final String where = "at t = " + t + ", z = " + p.z + ": feet " + feet + ", surface " + under;
      assertTrue(feet >= under - 0.05f, "below the stair surface " + where);
      assertTrue(feet <= under + c.stepHeight + 0.05f, "too far above the stair surface " + where);
      assertEquals(4f, p.x, 1e-3f, "stays on its line");
    }
    assertTrue(speed > 0f ? p.z >= endZ : p.z <= endZ, "reached " + endZ + " within 3 s: at z = " + p.z);
    return t;
  }

  @Test
  void walksDownTheStairsAtThreeMetresASecond() {
    stairs();
    final var c = character(0f, HEIGHT);
    walk(c, 3f, STAIR_END + 1f);
    for (int i = 0; i < 10; i++) {
      this.physics.update(this.scene, DT);
    }
    assertTrue(c.isGrounded());
    assertEquals(0f, c.entity().transform().position().y - FEET, 0.05f, "on the floor at the bottom");
  }

  @Test
  void walksUpTheStairsAtThreeMetresASecond() {
    stairs();
    final var c = character(STAIR_END + 1f, 0f);
    walk(c, -3f, 0f);
    for (int i = 0; i < 10; i++) {
      this.physics.update(this.scene, DT);
    }
    assertTrue(c.isGrounded());
    assertEquals(HEIGHT, c.entity().transform().position().y - FEET, 0.05f, "on the platform at the top");
  }
}
