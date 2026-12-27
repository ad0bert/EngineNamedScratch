package engine.physics;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import engine.ecs.Component;
import engine.ecs.Entity;
import engine.ecs.Scene;

/**
 * A walking body for players and NPCs: moved by sweeping its capsule instead of by forces, so it never bounces,
 * tips over or slides down gentle slopes. Needs an upright {@link CapsuleCollider} on the same entity and no
 * {@link Rigidbody}. Game code sets where it wants to go ({@link #walk}) and asks for {@link #jump jumps}; the
 * {@link PhysicsSystem} moves it at the start of each step:
 *
 * <ul>
 * <li>collide and slide: the capsule moves until it touches something, then along it (up to four surfaces a step,
 * creases between two walls included);</li>
 * <li>steps up ledges up to {@link #stepHeight}, walks up slopes up to {@link #maxSlopeDegrees} and treats steeper
 * ones as walls;</li>
 * <li>stays on the ground walking down slopes and steps (up to {@link #snapDistance}), falls with the system's gravity
 * otherwise;</li>
 * <li>in the air, slides down slopes too steep to stand on as down a frictionless slope, at a speed that does not
 * depend on the frame rate, whether it walks into them or not; walking into them does not climb them. The speed the
 * slide builds up along the ground stays with it in the air until it lands, then it walks at its {@link #walk}
 * velocity again. Only such slopes below it build up that speed: bumping into a ceiling, an overhang's edge or a wall
 * in the air does not send it sideways;</li>
 * <li>rides what it stands on (kinematic or dynamic bodies, static colliders moved by code) and pushes dynamic bodies
 * out of its way as if it weighed {@link #mass} kilograms;</li>
 * <li>is pushed out of colliders that move into it.</li>
 * </ul>
 *
 * <p>
 * Other bodies see it as a static collider moved by code, so they collide with it, rest on it and are carried by it.
 * Its capsule stays upright: turn the entity only about Y.
 */
public class CharacterController extends Component {
  private static final Logger log = LoggerFactory.getLogger(CharacterController.class);
  private static final int MAX_SLIDES = 4;
  private static final int MAX_DEPENETRATION = 4;
  // least upward part of a normal that counts as a steep slope below (sin 1 degree): a vertical wall's normal comes
  // back from a sweep with y of a few 1e-7 to 1e-6 from rounding and must not build up slide speed (#118)
  private static final float STEEP_MIN_UP = (float) Math.sin(Math.toRadians(1.0));
  // least upward part of a wall's normal (about 0.06 degrees from vertical) for which walking always keeps skinWidth
  // from it along the normal (#126); a vertical wall's normal comes back with y of a few 1e-7 to 1e-6
  private static final float LEAN_MIN = 1e-3f;
  // keepOffWall: a sweep stalls along a wall when it moves along it (|dir . n| below this) and still hits it at once
  private static final float STALL_ALONG = 0.01f;
  // keepOffWall: how far the ray that tells a leaning face from a box's edge starts from the contact (m)
  private static final float FACE_PROBE = 0.02f;
  // rebuildSlide: a saved velocity less walk counts as a walk turned by an edge when (d . walk + |d|^2) is within this
  // share of |walk|^2, and as no slide when it moves away from the slope faster than this factor times what the fall
  // can explain, plus this many m/s (#118)
  private static final float TURNED_WALK_TOLERANCE = 0.05f;
  private static final float SLIDE_AWAY_FACTOR = 3f;
  private static final float SLIDE_AWAY_TOLERANCE = 0.2f;

  /** Collision flags of the last step: touched the ground, a wall, a ceiling. */
  public static final int BELOW = 1;
  public static final int SIDES = 2;
  public static final int ABOVE = 4;

  /** Highest ledge it walks up without jumping, in metres. */
  public float stepHeight = 0.35f;
  /** Steepest slope it walks on; steeper ones are walls (it slides down them when falling). */
  public float maxSlopeDegrees = 50f;
  /**
   * Gap kept between the capsule and everything, so it never starts a move touching a surface. Must be greater than 0:
   * with no gap, sweeps start touching what it slides along, and sliding down a steep slope in the air depends on the
   * frame rate.
   */
  public float skinWidth = 0.02f;
  /** How far down it follows the ground while walking (down slopes and steps) instead of starting to fall. */
  public float snapDistance = 0.3f;
  /** Multiplies the physics system's gravity. */
  public float gravityScale = 1f;
  /** Fastest it falls, in m/s. */
  public float maxFallSpeed = 50f;
  /** A jump asked for this long after walking off a ledge still works, in seconds. */
  public float coyoteTime = 0.1f;
  /** Weight for pushing dynamic bodies, in kg; 0 does not push them. */
  public float mass = 80f;
  /** Moves along with the ground it stands on. */
  public boolean rideMovingGround = true;
  /** Layers that block it ({@link Collider#layer}). */
  public int layerMask = ~0;

  /**
   * Current velocity; its horizontal part is replaced by {@link #walk} every step (plus, in the air, what sliding down a
   * slope too steep to stand on has built up), its vertical part by gravity.
   */
  public final Vector3f velocity = new Vector3f();

  private final Vector3f walkVelocity = new Vector3f();
  // horizontal speed built up sliding down slopes too steep to stand on, kept in the air until it lands (#118)
  private final Vector3f slideVelocity = new Vector3f();
  // horizontal direction out of the steep slope touched in the last step (zero: none), so walking into it does not
  // cancel the slide
  private final Vector3f slideWall = new Vector3f();
  // restore() in the air: slideVelocity holds the saved velocity less the saved walk until the next step checks it
  private boolean restoredSlide;
  private final Vector3f restoredWalk = new Vector3f();
  private float jumpSpeed;
  private boolean jumpRequested;
  private boolean grounded;
  private float airTime = Float.MAX_VALUE;
  private int flags;
  private Collider ground;
  private final Vector3f groundNormal = new Vector3f(0f, 1f, 0f);
  private final Vector3f groundPoint = new Vector3f();
  // where it stands on the ground, in the ground entity's local space (riding)
  private final Vector3f groundLocal = new Vector3f();
  private final Matrix4f groundMatrix = new Matrix4f();
  private boolean hasGroundPose;
  private boolean warned;
  /** Set by {@link PhysicsSystem#replayCharacter}: no riding, no pushing bodies. */
  boolean replaying;

  /**
   * What a character carries from one step to the next: enough to put it back to an earlier moment and step it again
   * (networked prediction). The position is the entity's (local) position, so use it on root entities.
   */
  public static final class State {
    public final Vector3f position = new Vector3f();
    public final Vector3f velocity = new Vector3f();
    public final Vector3f walk = new Vector3f();
    public boolean grounded;
    public float airTime = Float.MAX_VALUE;

    public State set(State other) {
      this.position.set(other.position);
      this.velocity.set(other.velocity);
      this.walk.set(other.walk);
      this.grounded = other.grounded;
      this.airTime = other.airTime;
      return this;
    }
  }

  /** Copies the current state into {@code dest}. */
  public State save(State dest) {
    dest.position.set(entity().transform().position());
    dest.velocity.set(this.velocity);
    dest.walk.set(this.walkVelocity);
    dest.grounded = this.grounded;
    dest.airTime = this.airTime;
    return dest;
  }

  /**
   * Puts the character back to a saved state: position, velocity, walking, on the ground or not. A pending jump is
   * dropped, and it does not ride its old ground at the next step (the ground is found again). In the air beside a slope
   * too steep to stand on (within about 0.1 m of it), the next step takes the speed it was sliding down that slope from
   * the saved velocity less the saved walk velocity, unless that difference is only the walk turned by an edge or corner
   * and moves away from the slope far faster than a slide down it could.
   *
   * <p>
   * Known limitation: {@link State} does not hold the slide speed itself, so a replay from a state saved in the air can
   * differ from the first run until the character lands:
   * <ul>
   * <li>Saved in the air after a slide, away from the steep slope (more than about 0.1 m from it, for example after
   * sliding off its end or steering away from it), the slide speed is lost, with or without walk input. The replay
   * drifts by roughly the lost horizontal slide speed times the time since the save, so the error grows with how long
   * and fast the character slid. Measured 0.2 s after the save (worst of 30, 60 and 144 Hz): with no input, after
   * sliding off the end of a plain 60 degree slope, about 0.68 m (3 m long slope), 0.93 m (6 m), 1.27 m (10 m) and
   * 1.61 m (16 m); up to 1.09 m in a cluttered scene (a wedge between a steep slope and a roof). Holding the slide
   * speed in {@link State} is planned in issue #124.</li>
   * <li>Saved within about 0.1 m of a steep surface where its edge or end turned the walk (leaving a steep slope over
   * its side end, jumping along a slightly leaning wall past its end), the saved velocity less the walk can be taken
   * for slide speed the first run did not have, or for the wrong slide speed. Within 0.2 s: up to about 0.13 m beside
   * an 85 to 88.9 degree face (a wall 1 to 5 degrees off vertical); up to about 0.38 m at 30 Hz at a 76 to 84 degree
   * face (0.31 m when jumping beside a 78 degree face at 60 Hz); up to about 0.7 m at 30 Hz and 0.5 m at 60 and 144 Hz
   * at the side end of a 50 to 75 degree slope.</li>
   * <li>If game code sets {@code velocity.y} upward during a slide, a replay can be off by a little more (up to about
   * 0.027 m measured).</li>
   * </ul>
   * A state saved on the ground replays exactly.
   */
  public void restore(State state) {
    entity().transform().position().set(state.position);
    this.velocity.set(state.velocity);
    this.walkVelocity.set(state.walk);
    this.grounded = state.grounded;
    this.airTime = state.airTime;
    this.jumpRequested = false;
    this.ground = null;
    this.hasGroundPose = false;
    this.slideWall.zero();
    if (state.grounded) {
      this.slideVelocity.zero();
      this.restoredSlide = false;
    } else {
      // rebuilt at the next step if a steep slope is beside it (rebuildSlide)
      this.slideVelocity.set(state.velocity.x - state.walk.x, 0f, state.velocity.z - state.walk.z);
      this.restoredWalk.set(state.walk.x, 0f, state.walk.z);
      this.restoredSlide = this.slideVelocity.lengthSquared() > 1e-8f;
      if (!this.restoredSlide) {
        this.slideVelocity.zero();
      }
    }
  }

  // scratch
  private final ShapeCast cast = new ShapeCast();
  private final List<Collider> nearby = new ArrayList<>();
  private final Vector3f a = new Vector3f();
  private final Vector3f b = new Vector3f();
  private float r;
  private final Vector3f delta = new Vector3f();
  private final Vector3f dir = new Vector3f();
  private final Vector3f remaining = new Vector3f();
  private final Vector3f normal = new Vector3f();
  private final Vector3f lastPlane = new Vector3f();
  private final Vector3f wall = new Vector3f();
  private final Vector3f tmp = new Vector3f();
  private final Vector3f start = new Vector3f();
  private final Vector3f shift = new Vector3f();
  // the slide's own velocity during the air move: slideVelocity plus the vertical velocity, without walking (#118)
  private final Vector3f slideU = new Vector3f();
  private final Vector3f steepNormal = new Vector3f();
  private final Vector3f outward = new Vector3f();
  private boolean touchedSteep;
  // walking: the last slide ran into a wall leaning over the character, and where the stepped-up slide ended (#126)
  private boolean overhang;
  private final Vector3f stepped = new Vector3f();
  private boolean airMove;
  private final Matrix4f matrix = new Matrix4f();
  private Entity self;
  private final Predicate<Collider> blocks = c -> !c.trigger && c.entity() != this.self
      && (this.layerMask & c.layerBit()) != 0;

  /**
   * Walks with this velocity (m/s; the vertical part is ignored) from the next step on, until changed. Zero stands
   * still.
   */
  public void walk(Vector3f horizontalVelocity) {
    this.walkVelocity.set(horizontalVelocity.x, 0f, horizontalVelocity.z);
  }

  public void walk(float x, float z) {
    this.walkVelocity.set(x, 0f, z);
  }

  public Vector3f walkVelocity(Vector3f dest) {
    return dest.set(this.walkVelocity);
  }

  /**
   * Jumps at the next step with this upward speed (m/s) if it is on the ground then, or left it less than
   * {@link #coyoteTime} ago. Returns whether it can jump now.
   *
   * <p>
   * A jump slower than the ground rises under a running character (for example {@code jump(2f)} at 8.5 m/s up a slope
   * rising 0.3 m per metre, which rises 2.55 m/s) hugs the slope and lands on it again after a few steps.
   */
  public boolean jump(float speed) {
    this.jumpSpeed = speed;
    this.jumpRequested = true;
    return canJump();
  }

  public boolean canJump() {
    return this.grounded || this.airTime <= this.coyoteTime;
  }

  /** Standing on walkable ground after the last step. */
  public boolean isGrounded() {
    return this.grounded;
  }

  /** What it stands on, or null in the air. */
  public Collider ground() {
    return this.grounded ? this.ground : null;
  }

  /** Normal of the ground it stands on (up in the air). */
  public Vector3f groundNormal(Vector3f dest) {
    return dest.set(this.groundNormal);
  }

  /** {@link #BELOW}, {@link #SIDES} and {@link #ABOVE} for what it touched in the last step. */
  public int collisionFlags() {
    return this.flags;
  }

  /** Moves it to {@code position} (its entity's world position) without sweeping, and stops it. */
  public void teleport(Vector3f position) {
    final var t = entity().transform();
    t.translateWorld(t.worldPosition(this.tmp).negate().add(position));
    this.velocity.zero();
    this.slideVelocity.zero();
    this.slideWall.zero();
    this.restoredSlide = false;
    this.grounded = false;
    this.hasGroundPose = false;
    this.airTime = Float.MAX_VALUE;
  }

  private boolean walkable(Vector3f n) {
    return n.y >= (float) Math.cos(Math.toRadians(this.maxSlopeDegrees)) - 1e-4f;
  }

  /**
   * Whether {@code n} is a slope too steep to stand on that still faces up (at least 1 degree from vertical), so that
   * sliding down it builds up slide speed. Vertical walls, ceilings and overhangs are not.
   */
  private boolean steepUp(Vector3f n) {
    return !walkable(n) && n.y > STEEP_MIN_UP;
  }

  /**
   * Whether the last sweep's hit is ground to stand on. A capsule resting on the edge of a step or a box touches it
   * with a tilted normal; then the surface just beyond the edge (away from the capsule's axis) decides, and its
   * normal becomes the hit's.
   */
  private boolean walkableHit(PhysicsSystem physics, Scene scene) {
    final var n = this.cast.bestNormal;
    if (walkable(n)) {
      return true;
    }
    if (n.y <= 0f) {
      return false;
    }
    final var p = this.cast.bestPoint;
    float hx = p.x - this.a.x;
    float hz = p.z - this.a.z;
    final float len = (float) Math.sqrt(hx * hx + hz * hz);
    if (len < 1e-4f) {
      return false;
    }
    hx /= len;
    hz /= len;
    final float probe = 0.02f;
    this.probeOrigin.set(p.x + hx * probe, p.y + probe, p.z + hz * probe);
    final var hit = physics.raycast(scene, this.probeOrigin, DOWN, 3f * probe, this.blocks);
    if (hit.isEmpty() || hit.get().distance() <= 1e-5f || !walkable(hit.get().normal())) { // inside: a slope
      return false;
    }
    n.set(hit.get().normal());
    return true;
  }

  private static final Vector3f DOWN = new Vector3f(0f, -1f, 0f);
  private final Vector3f probeOrigin = new Vector3f();

  /** One step: called by {@link PhysicsSystem} before it integrates the bodies. */
  void step(PhysicsSystem physics, Scene scene, float dt) {
    final var e = entity();
    final var capsule = e.findOrNull(CapsuleCollider.class);
    if (capsule == null || !capsule.isEnabled() || e.has(Rigidbody.class)) {
      if (!this.warned) {
        this.warned = true;
        log.warn("{}: a CharacterController needs a CapsuleCollider and no Rigidbody; it does not move", e);
      }
      return;
    }
    this.self = e;
    final var shape = capsule.world();
    this.a.set(shape.a);
    this.b.set(shape.b);
    this.r = shape.r;
    this.flags = 0;
    final boolean wasGrounded = this.grounded;

    if (wasGrounded && this.rideMovingGround && !this.replaying) {
      ride(physics, scene);
    }
    depenetrate(physics, scene);

    final boolean jumping = this.jumpRequested && canJump();
    this.jumpRequested = false;
    if (jumping) {
      this.velocity.y = this.jumpSpeed;
      this.airTime = Float.MAX_VALUE; // one jump per take-off
    } else if (wasGrounded) {
      this.velocity.y = 0f;
    } else {
      this.velocity.y += physics.gravity.y * this.gravityScale * dt;
      this.velocity.y = Math.max(this.velocity.y, -this.maxFallSpeed);
    }
    if (this.restoredSlide) {
      this.restoredSlide = false;
      if (!wasGrounded && !jumping) {
        rebuildSlide(physics, scene);
      }
    }
    if (wasGrounded || jumping) {
      this.slideVelocity.zero();
      this.slideWall.zero();
    }
    this.velocity.x = this.walkVelocity.x;
    this.velocity.z = this.walkVelocity.z;
    final float walkIntoSlope = this.velocity.dot(this.slideWall);
    if (walkIntoSlope < 0f) {
      this.velocity.fma(-walkIntoSlope, this.slideWall); // walking into the steep slope it slides down: blocked (#118)
    }
    this.velocity.add(this.slideVelocity.x, 0f, this.slideVelocity.z);

    // rising before the move (a jump, or still going up in the air): the slide can turn a fall into a velocity up a
    // walkable slope, which must not count as rising (#110)
    final boolean rising = this.velocity.y > 1e-3f;
    this.grounded = false;
    if (wasGrounded && !jumping) {
      walkOnGround(physics, scene, dt);
    } else {
      final float vyBefore = this.velocity.y;
      this.slideU.set(this.slideVelocity.x, vyBefore, this.slideVelocity.z);
      this.touchedSteep = false;
      this.airMove = true;
      slide(physics, scene, this.delta.set(this.velocity).mul(dt), false, dt);
      this.airMove = false;
      // in the air, sliding along a slope must not add upward speed: otherwise brushing an uphill slope while rising
      // turns the walk into a climb that keeps the character "rising" and it never lands (#110)
      this.velocity.y = Math.min(this.velocity.y, Math.max(vyBefore, 0f));
      // the slide's own velocity, along the surfaces it touched, is kept for the next step: resetting it to the walk
      // velocity every step lost the speed built up along a steep slope and made the slide depend on the frame rate
      // (#118)
      this.slideVelocity.set(this.slideU.x, 0f, this.slideU.z);
      if (this.touchedSteep) {
        this.velocity.y = Math.min(this.velocity.y, this.slideU.y);
        this.slideWall.set(this.steepNormal.x, 0f, this.steepNormal.z).normalize();
      } else if (this.slideWall.lengthSquared() > 0f && !nearSteep(physics, scene)) {
        this.slideWall.zero(); // left the steep slope: walking towards it again moves it there
      }
    }
    probeGround(physics, scene, rising, wasGrounded && !jumping);
    if (this.grounded) {
      this.slideVelocity.zero(); // landed: walks at its walk velocity again
      this.slideWall.zero();
      this.airTime = 0f;
      this.velocity.y = 0f; // standing: also drops what sliding onto a slope turned upwards
    } else if (this.airTime != Float.MAX_VALUE) {
      this.airTime += dt;
    }
    rememberGround();
  }

  /** Follows the ground's motion since the last step at the point it stands on. */
  private void ride(PhysicsSystem physics, Scene scene) {
    if (this.ground == null || !this.hasGroundPose || this.ground.entity() == null) {
      return;
    }
    final var m = this.ground.entity().transform().worldMatrix(this.matrix);
    if (m.equals(this.groundMatrix)) {
      return;
    }
    m.transformPosition(this.tmp.set(this.groundLocal)).sub(this.groundPoint);
    if (this.tmp.lengthSquared() > 1e-12f) {
      slide(physics, scene, this.delta.set(this.tmp), false, 0f);
    }
  }

  private void rememberGround() {
    if (!this.grounded || this.ground == null || this.ground.entity() == null) {
      this.hasGroundPose = false;
      return;
    }
    this.groundPoint.set(this.a).sub(0f, this.r, 0f); // under the lower end of the segment
    this.ground.entity().transform().worldMatrix(this.groundMatrix);
    this.groundMatrix.invert(this.matrix).transformPosition(this.groundLocal.set(this.groundPoint));
    this.hasGroundPose = true;
  }

  /** Up by the step height, along, then down again onto the ground (a step up or down, or flat ground). */
  private void walkOnGround(PhysicsSystem physics, Scene scene, float dt) {
    final float hx = this.velocity.x * dt;
    final float hz = this.velocity.z * dt;
    if (hx * hx + hz * hz < 1e-12f) {
      snap(physics, scene, this.snapDistance);
      return;
    }
    this.start.set(this.a);
    float up = 0f;
    if (this.stepHeight > 0f) {
      up = this.stepHeight;
      if (sweep(physics, scene, this.dir.set(0f, 1f, 0f), up + this.skinWidth)) {
        up = Math.max(0f, this.cast.best - this.skinWidth);
      }
      translate(0f, up, 0f);
    }
    this.overhang = false;
    slide(physics, scene, this.delta.set(hx, 0f, hz), true, dt);
    if (up > 0f && this.overhang) {
      // stepped up, the head ran into a wall leaning over it, which stops it further out the higher it is: walk
      // without the step, unless that gets less far (a step up under a slanted roof) (#126)
      this.stepped.set(this.a);
      translate(this.start.x - this.a.x, this.start.y - this.a.y, this.start.z - this.a.z);
      slide(physics, scene, this.delta.set(hx, 0f, hz), true, dt);
      final float flat = horizontalDistanceSquared(this.a, this.start);
      if (flat + 1e-8f >= horizontalDistanceSquared(this.stepped, this.start)) {
        up = 0f;
      } else {
        translate(this.stepped.x - this.a.x, this.stepped.y - this.a.y, this.stepped.z - this.a.z);
      }
    }
    final float down = up + this.snapDistance + this.skinWidth;
    if (groundBelow(physics, scene, down)) {
      translate(0f, -Math.max(0f, this.cast.best - this.skinWidth), 0f);
      return;
    }
    if (this.cast.bestCollider != null) {
      // landed on something too steep: no step, just walk into it
      translate(this.start.x - this.a.x, this.start.y - this.a.y, this.start.z - this.a.z);
      slide(physics, scene, this.delta.set(hx, 0f, hz), true, dt);
      return;
    }
    translate(0f, -up, 0f); // walked off a ledge: back to the height it was at, and fall from there
  }

  /**
   * Walking: sweeps down by {@code distance} and returns whether it hit walkable ground. If a wall is hit first because
   * the capsule is closer than skinWidth to it (stepping down beside a wall that leans away, or touching a vertical one),
   * moves out to skinWidth from the wall ({@link #keepOffWall}) and sweeps again (#126).
   */
  private boolean groundBelow(PhysicsSystem physics, Scene scene, float distance) {
    if (sweep(physics, scene, this.dir.set(0f, -1f, 0f), distance) && walkableHit(physics, scene)) {
      return true;
    }
    final var hit = this.cast.bestCollider;
    if (hit == null) {
      return false;
    }
    final var n = this.normal.set(this.cast.bestNormal);
    if (!keepOffWall(physics, scene, hit, n, this.cast.best * Math.max(0f, n.y),
        this.cast.best < this.skinWidth && Math.abs(n.y) < STALL_ALONG)) {
      // the hit is left in cast for the caller
      return false;
    }
    return sweep(physics, scene, this.dir.set(0f, -1f, 0f), distance) && walkableHit(physics, scene);
  }

  /** Moves down onto walkable ground up to {@code distance} below, if there is any. */
  private void snap(PhysicsSystem physics, Scene scene, float distance) {
    if (sweep(physics, scene, this.dir.set(0f, -1f, 0f), distance + this.skinWidth)
        && walkableHit(physics, scene)) {
      translate(0f, -Math.max(0f, this.cast.best - this.skinWidth), 0f);
    }
  }

  /**
   * Looks just below the capsule for walkable ground, unless it was {@code rising} before this step's move. Whether
   * it rises is decided before the slide, not after it: landing on a slope while walking up it leaves a velocity
   * pointing up the slope, and that is a landing, not a take-off (#110). {@code walking}: it walked on the ground in
   * this step.
   */
  private void probeGround(PhysicsSystem physics, Scene scene, boolean rising, boolean walking) {
    if (rising) {
      this.ground = null; // going up: not standing on anything
      return;
    }
    final boolean found = walking ? groundBelow(physics, scene, 2f * this.skinWidth)
        : sweep(physics, scene, this.dir.set(0f, -1f, 0f), 2f * this.skinWidth) && walkableHit(physics, scene);
    if (found) {
      this.grounded = true;
      this.ground = this.cast.bestCollider;
      this.groundNormal.set(this.cast.bestNormal);
      this.flags |= BELOW;
    } else {
      this.ground = null;
      this.groundNormal.set(0f, 1f, 0f);
    }
  }

  /**
   * Collide and slide: moves by {@code move} until something is in the way, then along its surface. With
   * {@code steepAsWalls} (walking) slopes too steep to walk on block like vertical walls instead of being climbed.
   */
  private void slide(PhysicsSystem physics, Scene scene, Vector3f move, boolean steepAsWalls, float dt) {
    this.remaining.set(move);
    boolean hasPlane = false;
    for (int i = 0; i < MAX_SLIDES; i++) {
      final float len = this.remaining.length();
      if (len < 1e-6f) {
        return;
      }
      this.dir.set(this.remaining).div(len);
      if (!sweep(physics, scene, this.dir, len + this.skinWidth)) {
        translate(this.remaining.x, this.remaining.y, this.remaining.z);
        return;
      }
      final float travel = Math.max(0f, this.cast.best - this.skinWidth);
      final float approachGap = this.cast.best;
      translate(this.dir.x * travel, this.dir.y * travel, this.dir.z * travel);
      final var hit = this.cast.bestCollider;
      final var n = this.normal.set(this.cast.bestNormal);
      if (walkable(n)) {
        this.flags |= BELOW;
      } else if (n.y < -0.7f) {
        this.flags |= ABOVE;
      } else {
        this.flags |= SIDES;
      }
      if (dt > 0f) {
        push(hit, n, dt);
      }
      if (steepAsWalls && !walkable(n) && n.y >= -0.7f) {
        // walking on the ground into a wall: keep skinWidth from it along its normal (#126)
        keepOffWall(physics, scene, hit, n, (approachGap - travel) * Math.max(0f, -this.dir.dot(n)),
            approachGap < this.skinWidth && Math.abs(this.dir.dot(n)) < STALL_ALONG);
      }
      // walking on the ground, a wall, steep slope or overhang (not a ceiling) blocks only horizontally: climbing a steep
      // slope is not walking, and sliding down along a wall that leans over the character pushed it into the floor
      // until it stuck in the crease (#126)
      if (steepAsWalls && !walkable(n) && n.y >= -0.7f && n.y != 0f) {
        if (n.y <= -LEAN_MIN) {
          this.overhang = true;
        }
        n.y = 0f;
        if (n.lengthSquared() < 1e-8f) {
          return;
        }
        n.normalize();
      }
      // what is left of the move, along the surface
      this.remaining.set(this.dir).mul(len - travel);
      if (!steepAsWalls && !walkable(n) && n.y > 0f && this.wall.set(n.x, 0f, n.z).lengthSquared() > 1e-8f) {
        // too steep to stand on, in the air: the horizontal part of the move and velocity stops as at a wall, only
        // what is left slides along the slope, so walking into it does not climb it (#110)
        this.wall.normalize();
        final float moveIntoWall = this.remaining.dot(this.wall);
        if (moveIntoWall < 0f) {
          this.remaining.fma(-moveIntoWall, this.wall);
        }
        final float intoWall = this.velocity.dot(this.wall);
        if (intoWall < 0f) {
          this.velocity.fma(-intoWall, this.wall);
        }
        final float moveInto = this.remaining.dot(n);
        if (moveInto < 0f) {
          this.remaining.fma(-moveInto, n);
        }
      } else {
        this.remaining.fma(-this.remaining.dot(n), n);
      }
      final float into = this.velocity.dot(n);
      if (into < 0f) {
        this.velocity.fma(-into, n); // stop moving into it (landing, hitting the head, walls)
      }
      if (this.airMove) {
        final boolean steepBelow = steepUp(n) && this.wall.lengthSquared() > 1e-8f;
        final float slideInto = this.slideU.dot(n);
        if (slideInto < 0f) {
          final float before = this.slideU.x * this.slideU.x + this.slideU.z * this.slideU.z;
          this.slideU.fma(-slideInto, n); // the slide's velocity goes on along the surface (#118)
          final float after = this.slideU.x * this.slideU.x + this.slideU.z * this.slideU.z;
          if (!steepBelow && after > before) {
            // only a steep slope below builds up slide speed: a ceiling, an overhang's edge or a wall may take
            // horizontal speed away but must not turn a jump or a fall into a sideways one (#118)
            final float keep = before > 0f ? (float) Math.sqrt(before / after) : 0f;
            this.slideU.x *= keep;
            this.slideU.z *= keep;
          }
        }
        if (steepBelow) {
          this.touchedSteep = true;
          this.steepNormal.set(n);
          keepSkin(physics, scene, n, (approachGap - travel) * Math.max(0f, -this.dir.dot(n)));
        }
      }
      if (hasPlane && this.remaining.dot(this.lastPlane) < 0f) {
        // squeezed between two surfaces: along their crease, or stop in a corner
        this.tmp.set(this.lastPlane).cross(n);
        if (this.tmp.lengthSquared() < 1e-8f) {
          return;
        }
        this.tmp.normalize();
        // the part of the move along the crease (read before remaining is overwritten: #59)
        final float along = this.remaining.dot(this.tmp);
        this.remaining.set(this.tmp).mul(along);
      }
      this.lastPlane.set(n);
      hasPlane = true;
    }
  }

  /**
   * Moves the capsule horizontally out of the steep slope {@code n} (in {@link #wall}) until it is {@link #skinWidth}
   * from it again, {@code gap} being how far it is now. The move stops {@link #skinWidth} short of the slope along its
   * direction, which leaves it closer than that to the slope's surface when it slides along it; so close, the next
   * sweeps along the slope start touching it and the slide stalls (#118). Going out horizontally does not lift it.
   */
  private void keepSkin(PhysicsSystem physics, Scene scene, Vector3f n, float gap) {
    final float out = this.wall.dot(n);
    if (gap >= this.skinWidth || out < 1e-3f) {
      return;
    }
    float d = (this.skinWidth - gap) / out;
    this.outward.set(this.wall);
    if (sweep(physics, scene, this.outward, d + this.skinWidth)) {
      d = Math.min(d, Math.max(0f, this.cast.best - this.skinWidth));
    }
    translate(this.outward.x * d, 0f, this.outward.z * d);
  }

  /**
   * Walking on the ground: if the last sweep hit {@code hit} on the face of a wall (normal {@code n}), moves the capsule
   * horizontally out of it until it is {@link #skinWidth} from it again, {@code gap} being how far it is now; returns
   * whether it did (#126).
   *
   * <ul>
   * <li>A wall that leans away from the character ({@code n} looks up): always when closer than skinWidth. A sweep stops
   * skinWidth short of the wall along its direction, so a slanted approach leaves the capsule only
   * {@code skinWidth * cos(angle)} from it, and stepping down beside it brings the capsule closer still: then the sweeps
   * along it and the ground probe hit the wall, and the character stops or loses the ground. Not the edge of a box,
   * which touches the capsule with a tilted normal too: a short horizontal ray at the contact, moved a little towards
   * the capsule's axis, must hit a face that leans.</li>
   * <li>A vertical wall or one leaning towards the character: only when the sweep {@code stalled} along it (it moved
   * along the wall and still hit it closer than skinWidth, so it did not move at all), as it does starting the step
   * touching the wall. Otherwise the sweeps along it do not close in on it, and walking into a wall that leans towards
   * the character must still stop where it did: stepping up under it leaves the head close to it, and pushing it out
   * there and stepping down again would move the character a little further out every step.</li>
   * <li>Other characters are not walls.</li>
   * </ul>
   */
  private boolean keepOffWall(PhysicsSystem physics, Scene scene, Collider hit, Vector3f n, float gap,
      boolean stalled) {
    if (gap >= this.skinWidth || isCharacter(hit) || this.wall.set(n.x, 0f, n.z).lengthSquared() <= 1e-8f) {
      return false;
    }
    if (n.y < LEAN_MIN) {
      if (!stalled) {
        return false;
      }
      this.wall.normalize();
      keepSkin(physics, scene, n, gap);
      return true;
    }
    this.wall.normalize();
    final var p = this.cast.bestPoint;
    float y = p.y;
    if (p.y < this.a.y) {
      y = Math.min(this.a.y, p.y + FACE_PROBE);
    } else if (p.y > this.b.y) {
      y = Math.max(this.b.y, p.y - FACE_PROBE);
    }
    this.probeOrigin.set(p.x, y, p.z).fma(FACE_PROBE, this.wall);
    final var face = physics.raycast(scene, this.probeOrigin, this.outward.set(this.wall).negate(), 3f * FACE_PROBE,
        this.blocks);
    if (face.isEmpty() || face.get().collider() != hit || face.get().normal().y < LEAN_MIN
        || walkable(face.get().normal())) {
      return false;
    }
    keepSkin(physics, scene, n, gap);
    return true;
  }

  private static float horizontalDistanceSquared(Vector3f p, Vector3f q) {
    final float dx = p.x - q.x;
    final float dz = p.z - q.z;
    return dx * dx + dz * dz;
  }

  private static boolean isCharacter(Collider c) {
    return c.entity() != null && c.entity().has(CharacterController.class);
  }

  /**
   * After {@link #restore} in the air: {@link #slideVelocity} holds the saved velocity less the saved walk velocity.
   * That is the slide's speed only beside a slope too steep to stand on, found by looking a little way against it; the
   * part of the saved walk that went into that slope was blocked, so it is given back. Anywhere else (a ceiling or a
   * wall turned the saved velocity, or it slid away from the slope) it starts from no slide speed (#118). A vertical
   * wall is not a steep slope ({@link #steepUp}), even with the few 1e-7 of upward normal a sweep gives it. Neither is
   * a difference that is only the saved walk turned by an edge or corner (the end of a steep slope, a wall a few
   * degrees off vertical) and moves away from the slope far faster than a slide down it could.
   */
  private void rebuildSlide(PhysicsSystem physics, Scene scene) {
    this.dir.set(this.slideVelocity).normalize().negate();
    if (!sweep(physics, scene, this.dir, 3f * this.skinWidth + 0.05f)) {
      this.slideVelocity.zero();
      return;
    }
    final var n = this.cast.bestNormal;
    if (!steepUp(n) || this.wall.set(n.x, 0f, n.z).lengthSquared() <= 1e-8f) {
      this.slideVelocity.zero();
      return;
    }
    this.wall.normalize();
    // the saved walk with a part taken away along some surface's normal, and nothing else: velocity less walk is
    // then minus that part, so (velocity - walk) . walk = -|velocity - walk|^2
    final float removed = this.slideVelocity.dot(this.restoredWalk) + this.slideVelocity.lengthSquared();
    final float walk2 = this.restoredWalk.lengthSquared();
    final boolean walkTurned = walk2 > 1e-4f && Math.abs(removed) <= TURNED_WALK_TOLERANCE * walk2;
    final float walkInto = this.restoredWalk.dot(this.wall);
    if (walkInto < 0f) {
      this.slideVelocity.fma(walkInto, this.wall);
    }
    // sliding down this slope, the slide moves away from it at most as fast as the fall pushes it along the slope
    // (fall speed * n.y / horizontal length of n); far more than that, while the difference is only a turned walk, came
    // from an edge or corner that turned the walk (a slope's end, a wall a few degrees off vertical), not from a slide
    final float away = this.slideVelocity.dot(this.wall);
    final float slideAway = Math.max(0f, -this.velocity.y) * n.y / (float) Math.sqrt(n.x * n.x + n.z * n.z);
    if (walkTurned && away > SLIDE_AWAY_FACTOR * slideAway + SLIDE_AWAY_TOLERANCE) {
      this.slideVelocity.zero();
      return;
    }
    this.steepNormal.set(n);
    this.slideWall.set(this.wall);
  }

  /**
   * Whether a slope too steep to stand on is still just beside the capsule (it slid along it without touching it in
   * this step), on the side of {@link #slideWall}.
   */
  private boolean nearSteep(PhysicsSystem physics, Scene scene) {
    if (!sweep(physics, scene, this.dir.set(this.steepNormal).negate(), 2f * this.skinWidth)) {
      return false;
    }
    final var n = this.cast.bestNormal;
    if (!steepUp(n) || this.wall.set(n.x, 0f, n.z).lengthSquared() <= 1e-8f) {
      return false;
    }
    this.steepNormal.set(n);
    this.slideWall.set(this.wall).normalize();
    return true;
  }

  /** Gives a dynamic body in the way the momentum of an inelastic collision with the character. */
  private void push(Collider hit, Vector3f n, float dt) {
    if (this.mass <= 0f || this.replaying) {
      return;
    }
    final var body = hit.entity().findOrNull(Rigidbody.class);
    if (body == null || body.kinematic || body.inverseMass() <= 0f) {
      return;
    }
    final float mine = -this.velocity.dot(n); // speed into the surface
    final float theirs = -body.velocity.dot(n);
    if (mine <= theirs) {
      return;
    }
    final float bodyMass = 1f / body.inverseMass();
    final float change = this.mass * (mine - theirs) / (this.mass + bodyMass);
    body.velocity.fma(-change, n);
    body.wakeUp();
  }

  /** Pushes the capsule out of colliders it overlaps (that moved into it). */
  private void depenetrate(PhysicsSystem physics, Scene scene) {
    for (int it = 0; it < MAX_DEPENETRATION; it++) {
      physics.near(scene, this.a, this.b, this.r, this.nearby);
      float deepest = 0f;
      this.cast.reset(this.a, this.b, this.r, 0f);
      for (int i = 0; i < this.nearby.size(); i++) {
        final var c = this.nearby.get(i);
        if (!c.isEnabled() || !this.blocks.test(c)) {
          continue;
        }
        final float depth = this.cast.penetration(c, this.tmp);
        if (depth > deepest) {
          deepest = depth;
          this.normal.set(this.tmp);
        }
      }
      this.nearby.clear();
      if (deepest <= 1e-4f) {
        return;
      }
      final float d = deepest + this.skinWidth * 0.5f;
      translate(this.normal.x * d, this.normal.y * d, this.normal.z * d);
    }
  }

  private boolean sweep(PhysicsSystem physics, Scene scene, Vector3f direction, float distance) {
    return physics.cast(scene, this.cast, this.a, this.b, this.r, direction, distance, this.blocks);
  }

  private void translate(float x, float y, float z) {
    if (x == 0f && y == 0f && z == 0f) {
      return;
    }
    this.a.add(x, y, z);
    this.b.add(x, y, z);
    entity().transform().translateWorld(this.shift.set(x, y, z));
  }
}
