package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageService;

/**
 * Character controllers that walk into each other, or press one another into a wall, stay on the floor: none is lifted
 * onto another capsule or onto the wall top, and none jumps sideways (#59). The cause was the crease case of the
 * controller's collide and slide: squeezed between two surfaces (a wall and a capsule, two capsules), it moved by the
 * whole crease direction (1 m, straight up when both surfaces are vertical) instead of by the part of the move along it.
 */
class CharacterControllerCrowdTest {
  private static final double DT = 1.0 / 60.0;
  /** Capsule: radius 0.3, straight part 1.2, so the feet are 0.9 below the entity origin. */
  private static final float FEET = 0.9f;
  private static final float SPEED = 3f;

  private final PhysicsSystem physics = new PhysicsSystem(new MessageService());
  private final Scene scene = new Scene();
  private final List<CharacterController> characters = new ArrayList<>();
  private int steps;

  private Entity box(String name, float x, float y, float z, float hx, float hy, float hz) {
    final var e = new Entity(name);
    e.transform().position().set(x, y, z);
    e.add(new BoxCollider(hx, hy, hz));
    this.scene.add(e);
    return e;
  }

  private void floor() {
    box("floor", 0f, -0.5f, 0f, 30f, 0.5f, 30f); // top at y = 0
  }

  /** A character standing on the floor at (x, z), walking at (vx, vz). */
  private CharacterController character(float x, float z, float vx, float vz) {
    final var e = new Entity("character " + this.characters.size());
    e.transform().position().set(x, FEET, z);
    e.add(new CapsuleCollider(0.3f, 0.6f));
    final var c = e.add(new CharacterController());
    c.walk(vx, vz);
    this.scene.add(e);
    this.characters.add(c);
    return c;
  }

  private static Vector3f pos(CharacterController c) {
    return c.entity().transform().position();
  }

  /**
   * Steps for {@code seconds}; after every step no capsule's feet are more than its step height + 0.05 m above the
   * floor, and none moved more than speed * dt + 0.05 m sideways.
   */
  private void simulateOnTheFloor(double seconds) {
    simulateOnTheFloor(seconds, () -> {
    });
  }

  /** {@link #simulateOnTheFloor(double)}, running {@code beforeStep} (steering) before every step. */
  private void simulateOnTheFloor(double seconds, Runnable beforeStep) {
    this.scene.flush();
    final List<Vector3f> before = new ArrayList<>();
    for (int i = 0; i < (int) Math.round(seconds / DT); i++) {
      before.clear();
      this.characters.forEach(c -> before.add(new Vector3f(pos(c))));
      beforeStep.run();
      this.physics.update(this.scene, DT);
      this.steps++;
      for (int k = 0; k < this.characters.size(); k++) {
        final var c = this.characters.get(k);
        final var p = pos(c);
        final var b = before.get(k);
        final String at = c.entity() + " at step " + this.steps + ", " + p;
        assertTrue(p.y - FEET <= c.stepHeight + 0.05f, at + ": lifted off the floor");
        final double sideways = Math.hypot(p.x - b.x, p.z - b.z);
        assertTrue(sideways <= SPEED * DT + 0.05, at + ": moved " + sideways + " m sideways in one step");
      }
    }
  }

  @Test
  void capsulesWalkingIntoEachOtherHeadOnStayOnTheFloor() {
    for (final float offset : new float[] { 0f, 0.05f, 0.2f, 0.4f }) {
      this.scene.clear();
      this.characters.clear();
      floor();
      final var left = character(-2f, 0f, SPEED, 0f);
      final var right = character(2f, offset, -SPEED, 0f);
      simulateOnTheFloor(3);
      for (final var c : List.of(left, right)) {
        assertEquals(0f, pos(c).y - FEET, 3 * c.skinWidth, "offset " + offset + ": " + c.entity() + " on the floor");
        assertTrue(c.isGrounded(), "offset " + offset + ": " + c.entity() + " grounded");
      }
    }
  }

  @Test
  void aCapsuleWalkingIntoAStandingOneFromTheSideStaysOnTheFloor() {
    for (final float offset : new float[] { 0f, 0.1f, 0.3f, 0.5f }) {
      this.scene.clear();
      this.characters.clear();
      floor();
      final var standing = character(0f, 0f, 0f, 0f);
      final var walker = character(offset, -2f, 0f, SPEED);
      simulateOnTheFloor(3);
      for (final var c : List.of(standing, walker)) {
        assertEquals(0f, pos(c).y - FEET, 3 * c.skinWidth, "offset " + offset + ": " + c.entity() + " on the floor");
      }
      assertEquals(0f, pos(standing).x, 1e-4f, "the standing one is not moved by a character");
      assertEquals(0f, pos(standing).z, 1e-4f, "the standing one is not moved by a character");
    }
  }

  @Test
  void aCapsuleWalkingIntoATooNarrowGapBetweenTwoStandingOnesStaysOnTheFloor() {
    // squeezed between two capsules (a crease of two round surfaces), from straight on and at angles
    for (final float vx : new float[] { 0f, 0.3f, -0.3f, 1f, -1f }) {
      this.scene.clear();
      this.characters.clear();
      floor();
      character(-0.4f, 0f, 0f, 0f);
      character(0.4f, 0f, 0f, 0f);
      final var walker = character(0f, -2f, vx, SPEED);
      simulateOnTheFloor(3);
      for (final var c : this.characters) {
        assertEquals(0f, pos(c).y - FEET, 3 * c.skinWidth, "walking (" + vx + ", 3): " + c.entity() + " on the floor");
      }
      if (vx == 0f) {
        assertTrue(pos(walker).z < -0.3f, "straight on: it does not get through, " + pos(walker));
      } // at an angle it may slide round the outside of one of them
    }
  }

  @Test
  void aCapsulePressedIntoAThinWallByOthersStaysOnTheFloor() {
    floor();
    box("wall", 0f, 1f, 0f, 0.1f, 1f, 3f); // 2 m high, 0.2 m thick, along z
    final var pressed = character(0.45f, 0f, -SPEED, 0f);
    // others walk into it from behind and at angles, so it is squeezed between them and the wall
    character(1.1f, 0f, -SPEED, 0f);
    character(1.05f, 0.65f, -SPEED * 0.8f, -SPEED * 0.6f);
    character(1.05f, -0.65f, -SPEED * 0.8f, SPEED * 0.6f);
    character(1.7f, 0.3f, -SPEED, -0.3f);
    character(1.7f, -0.3f, -SPEED, 0.3f);
    character(0.45f, 1.2f, -0.5f, -SPEED);
    character(0.45f, -1.2f, -0.5f, SPEED);
    simulateOnTheFloor(5);
    for (final var c : this.characters) {
      assertEquals(0f, pos(c).y - FEET, 3 * c.skinWidth, c.entity() + " on the floor, not on the wall top");
      assertTrue(pos(c).x > 0.1f, c.entity() + " stays east of the wall");
    }
    assertTrue(pos(pressed).x < 0.1f + 0.3f + 2f * pressed.skinWidth, "pressed against the wall");
  }

  @Test
  void eightCapsulesCrowdingToOnePointOnAnOpenFloorStayOnTheFloor() {
    // no walls: every crease is between two capsules; this crowd lifted capsules within 20 steps before #59
    final var target = new Vector3f(0.5f, 0f, -0.25f);
    final var to = new Vector3f();
    for (int seed = 0; seed < 20; seed++) {
      this.scene.clear();
      this.characters.clear();
      this.steps = 0;
      floor();
      final var random = new Random(seed);
      for (int i = 0; i < 8; i++) {
        final double angle = 2.0 * Math.PI * (i + 0.8 * random.nextDouble()) / 8.0;
        final double distance = 2.0 + 3.0 * random.nextDouble();
        character(target.x + (float) (distance * Math.cos(angle)), target.z + (float) (distance * Math.sin(angle)), 0f,
            0f);
      }
      simulateOnTheFloor(5, () -> {
        for (final var c : this.characters) {
          final var p = pos(c);
          to.set(target.x - p.x, 0f, target.z - p.z);
          if (to.length() < 0.05f) {
            c.walk(0f, 0f);
          } else {
            to.normalize(SPEED);
            c.walk(to.x, to.z);
          }
        }
      });
      for (final var c : this.characters) {
        assertEquals(0f, pos(c).y - FEET, 3 * c.skinWidth, "seed " + seed + ": " + c.entity() + " on the floor");
      }
    }
  }

  @Test
  void walksIntoANarrowCornerWithoutClimbingIt() {
    // two walls meeting at 60 degrees: walking into the corner squeezes the capsule between them (a crease); it stays
    // in the corner instead of moving 1 m along the vertical crease
    for (final float vz : new float[] { -1f, -0.3f, 0f, 0.3f, 1f }) {
      this.scene.clear();
      this.characters.clear();
      floor();
      for (final float degrees : new float[] { 30f, -30f }) {
        final var wall = box("wall " + degrees, 0f, 1f, 0f, 3f, 1f, 0.1f);
        final double a = Math.toRadians(degrees);
        wall.transform().position().set(-3f * (float) Math.cos(a), 1f, 3f * (float) Math.sin(a));
        wall.transform().setEulerDegrees(0f, degrees, 0f);
      }
      final var c = character(-3f, 0f, SPEED, vz);
      simulateOnTheFloor(3);
      assertEquals(0f, pos(c).y - FEET, 3 * c.skinWidth, "walking (3, " + vz + "): on the floor");
      assertTrue(c.isGrounded(), "walking (3, " + vz + "): grounded");
      assertTrue(pos(c).x < 0f && pos(c).x > -1.5f, "walking (3, " + vz + "): in the corner, " + pos(c));
    }
  }
}
