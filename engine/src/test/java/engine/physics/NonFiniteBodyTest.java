package engine.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Function;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import engine.ecs.Entity;
import engine.ecs.Scene;
import engine.messaging.MessageQueue;
import engine.messaging.MessageService;

/**
 * One body that goes NaN or infinite (set by game code or reached in a step) must stay a local problem: it is put back
 * to its last finite pose at rest, and no other body sees its broken values.
 */
class NonFiniteBodyTest {
  private static final double DT = 1.0 / 60;

  private ListAppender<ILoggingEvent> logged;
  private Logger physicsLog;

  @BeforeEach
  void captureLog() {
    this.physicsLog = (Logger) LoggerFactory.getLogger(PhysicsSystem.class);
    this.logged = new ListAppender<>();
    this.logged.start();
    this.physicsLog.addAppender(this.logged);
  }

  @AfterEach
  void releaseLog() {
    this.physicsLog.detachAppender(this.logged);
  }

  private static boolean finite(Entity e) {
    final var t = e.transform();
    final var rb = e.get(Rigidbody.class);
    return t.position().isFinite() && t.rotation().isFinite() && rb.velocity.isFinite()
        && rb.angularVelocity.isFinite();
  }

  private static Entity floor(Scene scene, float half) {
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(half, 0.5f, half));
    scene.add(floor);
    return floor;
  }

  private static Entity body(Scene scene, String name, Collider c, float x, float y, float z) {
    final var e = new Entity(name);
    e.transform().position().set(x, y, z);
    e.add(c);
    e.add(new Rigidbody());
    scene.add(e);
    return e;
  }

  // ---- criterion 1 ----

  /** Floor, a 1 m crate at rest 25 m out, and (if {@code corrupt} is not null) a box hit by it after step 50. */
  private static Vector3f crateRun(Consumer<Rigidbody> corrupt) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    floor(scene, 50f);
    final var crate = body(scene, "crate", new BoxCollider(0.5f, 0.5f, 0.5f), 25f, 0.5f, 0f);
    final var bad = corrupt != null ? body(scene, "bad", new BoxCollider(0.5f, 0.5f, 0.5f), 0f, 3f, 0f) : null;
    scene.flush();
    for (int s = 1; s <= 300; s++) {
      physics.update(scene, DT);
      assertTrue(finite(crate), "crate finite at step " + s);
      if (bad != null) {
        assertTrue(finite(bad), "the broken body is reset by the end of step " + s);
        if (s == 50) {
          corrupt.accept(bad.get(Rigidbody.class));
        }
      }
    }
    return new Vector3f(crate.transform().position());
  }

  @Test
  void aCorruptedBodyDoesNotReachACrate25mAway() {
    final var clean = crateRun(null);
    final List<Consumer<Rigidbody>> corruptions = List.of(
        rb -> rb.velocity.set(Float.NaN, Float.NaN, Float.NaN),
        rb -> rb.velocity.y = Float.NaN,
        rb -> rb.entity().transform().position().set(Float.NaN, Float.NaN, Float.NaN),
        rb -> rb.entity().transform().position().x = Float.NaN,
        rb -> {
          rb.velocity.set(Float.POSITIVE_INFINITY);
          rb.angularVelocity.set(Float.POSITIVE_INFINITY);
        },
        rb -> rb.entity().transform().rotation().set(Float.NaN, 0f, 0f, 1f));
    for (int i = 0; i < corruptions.size(); i++) {
      final var end = crateRun(corruptions.get(i));
      assertTrue(end.distance(clean) <= 1e-5f, "corruption " + i + ": crate ends at " + end + ", clean " + clean);
    }
  }

  // ---- criterion 2 ----

  @Test
  void aBrokenBodyIsPutBackAtRestAndSimulatedOnWithOneWarning() {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    floor(scene, 50f);
    final var faller = body(scene, "faller", new SphereCollider(0.5f), 0f, 30f, 0f);
    faller.transform().setEulerDegrees(0f, 30f, 10f);
    scene.flush();
    final var rb = faller.get(Rigidbody.class);
    for (int s = 0; s < 50; s++) {
      physics.update(scene, DT);
    }
    final var last = new Vector3f(faller.transform().position());
    final var lastRotation = new Quaternionf(faller.transform().rotation());
    assertTrue(last.y > 10f, "still falling");

    rb.velocity.set(Float.NaN, 0f, 0f);
    rb.angularVelocity.set(1f, Float.POSITIVE_INFINITY, 0f);
    physics.update(scene, DT);
    // reset to the last finite pose with zero velocity, then one ordinary step of gravity from there
    final float dt = (float) DT;
    final float v = -9.81f * dt * (1f - rb.linearDamping * dt);
    assertEquals(0f, rb.velocity.x, 1e-6f);
    assertEquals(v, rb.velocity.y, 1e-6f);
    assertEquals(0f, rb.velocity.z, 1e-6f);
    assertEquals(0f, rb.angularVelocity.length(), 1e-6f);
    assertTrue(faller.transform().position().distance(last.x, last.y + v * dt, last.z) < 1e-5f,
        "simulated on from " + last + ": " + faller.transform().position());
    assertTrue(faller.transform().rotation().equals(lastRotation, 1e-6f), "rotation kept");

    // broken again every step for a while: still only one warning, naming the entity
    for (int s = 0; s < 10; s++) {
      faller.transform().position().set(Float.NaN, Float.NaN, Float.NaN);
      physics.update(scene, DT);
      assertTrue(finite(faller));
    }
    final var warnings = this.logged.list.stream().filter(ev -> ev.getFormattedMessage().contains("non-finite"))
        .toList();
    assertEquals(1, warnings.size(), "one warning: " + warnings);
    assertTrue(warnings.get(0).getFormattedMessage().contains("faller"), warnings.get(0).getFormattedMessage());
    assertEquals("WARN", warnings.get(0).getLevel().toString());

    // and it keeps being simulated: it falls and lands on the floor
    for (int s = 0; s < 300; s++) {
      physics.update(scene, DT);
    }
    assertEquals(0.5f, faller.transform().position().y, 0.05f);
  }

  @Test
  void aBodyThatWasNeverFiniteGetsFiniteCoordinates() {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    floor(scene, 50f);
    final var e = body(scene, "born-broken", new SphereCollider(0.5f), 3f, Float.NaN, 4f);
    final var far = body(scene, "born-far", new SphereCollider(0.5f), Float.NEGATIVE_INFINITY, 1f, 0f);
    e.transform().rotation().set(Float.NaN, Float.NaN, Float.NaN, Float.NaN);
    scene.flush();
    physics.update(scene, DT);
    assertTrue(finite(e));
    assertEquals(3f, e.transform().position().x, 1e-6f);
    assertEquals(4f, e.transform().position().z, 1e-6f);
    assertTrue(e.transform().rotation().equals(new Quaternionf(), 1e-6f));
    assertTrue(finite(far));
    assertEquals(-Float.MAX_VALUE, far.transform().position().x); // still a far body
    final var warnings = this.logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    assertEquals(2, warnings.size(), warnings.toString());
    assertTrue(warnings.stream().allMatch(w -> w.contains("never finite") && !w.contains("last finite")),
        warnings.toString());
  }

  // ---- broken by game code inside a step (rework of #132 after QA round 1) ----

  /**
   * A collision event receiver runs inside {@link PhysicsSystem#update}: NaN it writes into a body must not become the
   * body's "last finite pose". The body is put back at the start of the next step and lands; nothing else breaks.
   */
  @Test
  void nanWrittenByACollisionReceiverIsPutBackInTheNextStep() {
    final List<Consumer<Rigidbody>> corruptions = List.of(
        rb -> rb.entity().transform().position().set(Float.NaN, Float.NaN, Float.NaN),
        rb -> rb.entity().transform().rotation().lookAlong(new Vector3f(), new Vector3f(0f, 1f, 0f)), // zero dir: NaN
        rb -> rb.velocity.set(new Vector3f().normalize().mul(5f)), // zero-length knockback: NaN
        rb -> {
          rb.entity().transform().position().set(Float.NaN, Float.NaN, Float.NaN);
          rb.entity().transform().rotation().set(Float.NaN, Float.NaN, Float.NaN, Float.NaN);
          rb.velocity.set(Float.NaN, Float.NaN, Float.NaN);
        });
    for (int c = 0; c < corruptions.size(); c++) {
      this.logged.list.clear();
      final var messages = new MessageService();
      final var physics = new PhysicsSystem(messages);
      final var scene = new Scene();
      floor(scene, 50f);
      final var bad = body(scene, "bad", new BoxCollider(0.5f, 0.5f, 0.5f), 0f, 3f, 0f);
      final var neighbour = body(scene, "neighbour", new BoxCollider(0.5f, 0.5f, 0.5f), 0.3f, 6f, 0.2f);
      final var crate = body(scene, "crate", new BoxCollider(0.5f, 0.5f, 0.5f), 25f, 0.5f, 0f);
      scene.flush();
      final var corrupt = corruptions.get(c);
      final int[] brokenAt = { -1 };
      final int[] step = { 0 };
      messages.register(m -> {
        final var ev = (CollisionEvent) m.getPayload();
        if (brokenAt[0] < 0 && ev.started() && (ev.a() == bad || ev.b() == bad)) {
          brokenAt[0] = step[0];
          corrupt.accept(bad.get(Rigidbody.class));
        }
      }, MessageQueue.COLLISION);
      for (step[0] = 1; step[0] <= 300; step[0]++) {
        physics.update(scene, DT);
        final int s = step[0];
        assertTrue(finite(neighbour) && finite(crate), "corruption " + c + ": others finite at step " + s);
        if (brokenAt[0] >= 0 && s > brokenAt[0]) {
          assertTrue(finite(bad), "corruption " + c + ": put back by the end of step " + s);
        }
      }
      assertTrue(brokenAt[0] > 0, "the receiver ran");
      assertEquals(0.5f, bad.transform().position().y, 0.05f, "corruption " + c + ": landed");
      assertTrue(crate.transform().position().distance(25f, 0.5f, 0f) < 0.01f, crate.transform().position().toString());
      final var warnings = this.logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
      assertEquals(1, warnings.size(), "corruption " + c + ": " + warnings);
      assertTrue(warnings.get(0).contains("bad") && warnings.get(0).contains("last finite position"),
          warnings.get(0));
    }
  }

  /**
   * Two links hanging from the world, joined by joints made by {@code joint(body, connected, worldPoint)}; link B's
   * mass is broken for two steps (NaN breaks the joint impulse, a tiny mass gives an infinite inverse mass). Once
   * the mass is fixed, the chain must swing on (not be held still by a NaN impulse the joint warm-starts every step).
   */
  private static void brokenMassInAChain(Function<Entity[], Joint> joint, float badMass) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    floor(scene, 50f);
    final var a = body(scene, "linkA", new BoxCollider(0.5f, 0.1f, 0.1f), 1f, 4f, 0f);
    final var b = body(scene, "linkB", new BoxCollider(0.5f, 0.1f, 0.1f), 2.2f, 4f, 0f);
    final var ja = joint.apply(new Entity[] { a, null });
    final var jb = joint.apply(new Entity[] { b, a });
    scene.flush();
    for (int s = 0; s < 50; s++) {
      physics.update(scene, DT);
    }
    final var rb = b.get(Rigidbody.class);
    rb.mass = badMass;
    physics.update(scene, DT);
    physics.update(scene, DT);
    rb.mass = 1f;
    final var previous = new Vector3f(a.transform().position());
    int still = 0;
    for (int s = 0; s < 120; s++) {
      physics.update(scene, DT);
      assertTrue(finite(a) && finite(b), "mass " + badMass + ": finite at step " + s);
      if (a.transform().position().equals(previous)) {
        still++;
      }
      previous.set(a.transform().position());
    }
    assertTrue(still < 5, "mass " + badMass + ": link A held still in " + still + " of 120 steps");
    assertTrue(ja.isEnabled() && jb.isEnabled());
  }

  @Test
  void aJointAttachedToAResetBodyForgetsItsBrokenImpulse() {
    for (final float badMass : new float[] { Float.NaN, 1e-40f }) {
      brokenMassInAChain(ab -> { // anchors at the left end of each link
        final var j = ab[0].add(new BallJoint());
        j.connected = ab[1];
        j.setWorldAnchor(ab[0].transform().position().add(-0.6f, 0f, 0f, new Vector3f()));
        return j;
      }, badMass);
      brokenMassInAChain(ab -> {
        final var j = ab[0].add(new HingeJoint());
        j.connected = ab[1];
        j.setWorldAnchor(ab[0].transform().position().add(-0.6f, 0f, 0f, new Vector3f()));
        j.setWorldAxis(new Vector3f(0f, 0f, 1f));
        return j;
      }, badMass);
      brokenMassInAChain(ab -> { // a rod from the link's centre to the last link's centre (or 1.2 m left of it)
        final var j = ab[0].add(new DistanceJoint(1.2f, 1.2f));
        j.connected = ab[1];
        final var p = ab[0].transform().position();
        j.setWorldAnchors(p, ab[1] != null ? ab[1].transform().position() : p.add(-1.2f, 0f, 0f, new Vector3f()));
        return j;
      }, badMass);
    }
  }

  @Test
  void aSleepingBodyWithABrokenVelocityIsReset() {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    floor(scene, 50f);
    final var crate = body(scene, "crate", new BoxCollider(0.5f, 0.5f, 0.5f), 0f, 0.5f, 0f);
    final var other = body(scene, "other", new BoxCollider(0.5f, 0.5f, 0.5f), 0f, 1.5f, 0f);
    scene.flush();
    final var rb = crate.get(Rigidbody.class);
    for (int s = 0; s < 120; s++) {
      physics.update(scene, DT);
    }
    assertTrue(rb.isSleeping());
    final var at = new Vector3f(crate.transform().position());
    rb.velocity.set(Float.NaN, Float.NaN, Float.NaN);
    for (int s = 0; s < 60; s++) {
      physics.update(scene, DT);
      assertTrue(finite(crate) && finite(other), "step " + s);
    }
    assertTrue(crate.transform().position().distance(at) < 1e-3f);
    assertEquals(1.5f, other.transform().position().y, 0.02f);
  }

  // ---- criterion 3 ----

  private static final float[] HULL = { -0.4f, 0f, -0.4f, 0.4f, 0f, -0.4f, 0f, 0f, 0.45f, 0f, 0.7f, 0f, 0.1f, -0.2f,
      0.1f };

  /** 400 boxes, spheres and hulls dropped on a floor, seeded; the scene's bodies in creation order. */
  private static List<Entity> mixedScene(Scene scene, long seed) {
    final var rnd = new Random(seed);
    floor(scene, 60f);
    final List<Entity> out = new ArrayList<>();
    for (int i = 0; i < 400; i++) {
      final Collider c = switch (i % 3) {
        case 0 -> new BoxCollider(0.3f + rnd.nextFloat() * 0.2f, 0.3f, 0.4f);
        case 1 -> new SphereCollider(0.3f + rnd.nextFloat() * 0.2f);
        default -> new ConvexHullCollider(HULL);
      };
      final var e = body(scene, "b" + i, c, (i % 20 - 10f) * 1.5f, 0.6f + rnd.nextFloat() * 3f,
          (i / 20 - 10f) * 1.5f);
      e.transform().rotation().set(new Quaternionf().rotateXYZ(rnd.nextFloat() * 3, rnd.nextFloat() * 3,
          rnd.nextFloat() * 3));
      e.get(Rigidbody.class).velocity.set(rnd.nextFloat() - 0.5f, 0f, rnd.nextFloat() - 0.5f);
      out.add(e);
    }
    scene.flush();
    return out;
  }

  /** Runs the mixed scene; marks in {@code near} the bodies that come within 2 m of body {@code bad}. */
  private static Vector3f[] mixedRun(long seed, int bad, boolean corrupt, boolean[] near) {
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    final var bodies = mixedScene(scene, seed);
    final var badBody = bodies.get(bad);
    for (int s = 1; s <= 300; s++) {
      physics.update(scene, DT);
      final var p = badBody.transform().position();
      for (int i = 0; i < bodies.size(); i++) {
        final var e = bodies.get(i);
        if (i != bad) {
          assertTrue(finite(e), "body " + i + " finite at step " + s);
        }
        if (e.transform().position().distance(p) < 2f) {
          near[i] = true;
        }
      }
      if (corrupt && s == 100) {
        badBody.get(Rigidbody.class).velocity.set(Float.NaN, Float.NaN, Float.NaN);
      }
    }
    final var end = new Vector3f[bodies.size()];
    for (int i = 0; i < end.length; i++) {
      end[i] = new Vector3f(bodies.get(i).transform().position());
    }
    return end;
  }

  @Test
  void oneCorruptedBodyIn400DoesNotChangeTheBodiesAwayFromIt() {
    final int bad = 10 * 20 + 10; // near the middle
    final var near = new boolean[400];
    final var clean = mixedRun(3L, bad, false, near);
    final var broken = mixedRun(3L, bad, true, near);
    int compared = 0;
    for (int i = 0; i < clean.length; i++) {
      if (!near[i]) {
        compared++;
        assertTrue(broken[i].distance(clean[i]) <= 1e-5f, "body " + i + ": " + broken[i] + " vs " + clean[i]);
      }
    }
    assertTrue(compared > 350, "compared " + compared + " bodies");
  }

  // ---- criterion 4 ----

  /**
   * QA's Contagion128 (#132): a needle-shaped box (4.82 m by 7.5e-4 m, the 45th of the needles drawn from seed 11)
   * dropped from 12 m, and a 1 m crate 25 m away on the same floor.
   */
  @Test
  void contagion128CrateStaysFinite() {
    final var rnd = new Random(11);
    float len = 0f;
    float width = 0f;
    Quaternionf rotation = null;
    for (int t = 0; t <= 44; t++) {
      len = (float) Math.pow(10, -1 + 2 * rnd.nextDouble());
      width = (float) (Math.pow(10, -4 + 2 * rnd.nextDouble()) * len);
      rotation = new Quaternionf().rotateAxis((float) (rnd.nextDouble() * 2 * Math.PI),
          new Vector3f(rnd.nextFloat() - .5f, rnd.nextFloat() - .5f, rnd.nextFloat() - .5f).normalize());
    }
    assertEquals(4.817489f, len, 1e-5f);
    assertEquals(7.4727734e-4f, width, 1e-9f);
    assertNotNull(rotation);

    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    floor(scene, 50f);
    final var needle = body(scene, "needle", new BoxCollider(len / 2, width / 2, width / 2), 0f, 12f, 0f);
    needle.transform().rotation().set(rotation);
    final var crate = body(scene, "crate", new BoxCollider(0.5f, 0.5f, 0.5f), 25f, 0.5f, 0f);
    scene.flush();
    for (int s = 0; s < 300; s++) {
      physics.update(scene, DT);
      assertTrue(finite(crate), "crate at step " + s);
      assertTrue(finite(needle), "the needle is reset if it breaks, step " + s);
    }
    assertTrue(crate.transform().position().distance(25f, 0.5f, 0f) < 0.01f, crate.transform().position().toString());
  }

  /**
   * A smaller version of QA's Crowd132 (#132): 60 needles from the same distribution (seed 11) dropped among 100
   * crates. Without containment a broken needle spreads NaN to the crates it touches (171 non-finite crate
   * observations from step 129 on before #132); with it no crate ever sees a broken value.
   */
  @Test
  void needlesDroppedAmongCratesNeverBreakACrate() {
    final var rnd = new Random(11);
    final var physics = new PhysicsSystem(new MessageService());
    final var scene = new Scene();
    final var floor = new Entity("floor");
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(80f, 0.5f, 80f));
    scene.add(floor);
    final List<Entity> needles = new ArrayList<>();
    for (int t = 0; t < 60; t++) {
      final float len = (float) Math.pow(10, -1 + 2 * rnd.nextDouble());
      final float width = (float) (Math.pow(10, -4 + 2 * rnd.nextDouble()) * len);
      final var rotation = new Quaternionf().rotateAxis((float) (rnd.nextDouble() * 2 * Math.PI),
          new Vector3f(rnd.nextFloat() - .5f, rnd.nextFloat() - .5f, rnd.nextFloat() - .5f).normalize());
      final var n = body(scene, "needle" + t, new BoxCollider(len / 2, width / 2, width / 2), (t % 8 - 4) * 2.5f,
          4f + t / 8, (t / 8 - 4) * 2.5f);
      n.transform().rotation().set(rotation);
      needles.add(n);
    }
    final List<Entity> crates = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      crates.add(body(scene, "crate" + i, new BoxCollider(0.5f, 0.5f, 0.5f), (i % 20 - 10) * 1.6f, 0.5f,
          (i / 20 % 5 - 2.5f) * 1.6f * 3));
    }
    scene.flush();
    for (int s = 0; s < 300; s++) {
      physics.update(scene, DT);
      for (final var c : crates) {
        assertTrue(finite(c), c.name() + " finite at step " + s);
      }
      for (final var n : needles) {
        assertTrue(finite(n), n.name() + " put back by the end of step " + s);
      }
    }
  }
}
