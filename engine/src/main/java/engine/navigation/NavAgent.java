package engine.navigation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.joml.Vector3f;

import engine.ecs.Component;
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;

/**
 * Walks its entity to a destination along a {@link NavGrid} path. With a {@link CharacterController} on the entity it
 * steers that (so it collides, climbs steps and falls like a player); without one it moves the entity's position
 * along the path itself, at the floor's height. It turns to face where it goes (about Y) when {@link #turn} is set.
 * It plans again when the destination changes, when it has made no progress for {@link #stuckTime} seconds, and
 * every {@link #repathInterval} seconds if that is above zero (for targets that move).
 *
 * <p>
 * With {@link #avoidOthers} (the default) it steps around the other agents of the same grid instead of walking into
 * them: each update it tries directions and speeds around the one to its next waypoint and takes the one that keeps
 * clear of its neighbours (those within {@link #avoidanceRange}) for longest while turning least, sharing the effort
 * with neighbours that avoid too (each takes half). It never steps closer to another agent than the two
 * {@link #radius radii} together, nor onto a cell the grid does not report as walkable. Agents that have arrived, or
 * do not avoid themselves, are still avoided by the others; a disabled agent, or one whose entity left the scene, is
 * not. Neighbours are found through buckets of the grid's agents, not by looking at every agent, and only the ten
 * nearest count. Avoidance is per grid: agents of different grids ignore each other.
 *
 * <p>
 * Agents sent to the same spot gather round it: one that comes within {@link #stopDistance} of the edge of an agent
 * that has already arrived there (and stands nearer the spot) has arrived too, so a group meeting at a point stops
 * instead of circling the first one forever. Without {@link #avoidOthers} it only arrives at the spot itself.
 *
 * <p>
 * Positions are those of the entity's origin; {@link #footOffset} is how far its feet are below it (for a character
 * controller's capsule, its half height plus radius: set automatically on the first update).
 */
public class NavAgent extends Component {
  private final NavGrid grid;
  public float speed = 3f;
  /** Distance to a waypoint (on the XZ plane) at which it heads for the next one. */
  public float waypointRadius = 0.3f;
  /** Distance to the destination at which it stops (or to the edge of an agent that arrived there before it). */
  public float stopDistance = 0.2f;
  /** Plans again this often while walking (seconds); 0 only when needed. */
  public float repathInterval;
  /** Plans again after this long without getting closer to the next waypoint. */
  public float stuckTime = 1f;
  /** Faces the direction it walks. */
  public boolean turn = true;
  /** How far the feet are below the entity origin; negative: work it out from a character controller's capsule. */
  public float footOffset = -1f;
  /**
   * Steers around the other agents of the same {@link NavGrid} (see the class description). False walks the path as
   * if there were no other agents (the behaviour before avoidance existed); the others still avoid this one.
   */
  public boolean avoidOthers = true;
  /**
   * Its size on the XZ plane for avoidance, in metres; negative: work it out on the first update, from the
   * {@link CapsuleCollider} of a {@link CharacterController} on the entity, else the grid's
   * {@link NavGrid.Settings#agentRadius}.
   */
  public float radius = -1f;
  /** Other agents nearer than this (between their edges, on the XZ plane) are steered around, in metres. */
  public float avoidanceRange = 2f;

  private final Vector3f destination = new Vector3f();
  private boolean hasDestination;
  private boolean arrived;
  private boolean needsPath;
  private final List<Vector3f> path = new ArrayList<>();
  private int next;
  private float sinceRepath;
  private float sinceProgress;
  private float bestDistance = Float.MAX_VALUE;
  /** Seconds it has stood still because of others since it last got closer to a waypoint. */
  private float waited;
  private final Vector3f feet = new Vector3f();
  private final Vector3f move = new Vector3f();
  /** Its velocity on the XZ plane chosen at the last update (zero when standing). */
  private final Vector3f velocity = new Vector3f();
  private final List<NavAgent> neighbours = new ArrayList<>();
  private final Vector3f other = new Vector3f();
  /** Positions of {@link #neighbours} on the XZ plane, taken once per update. */
  private float[] nearX = new float[8];
  private float[] nearZ = new float[8];
  private final Vector3f probe = new Vector3f();
  /** Way round standing agents, planned when stuck among them; empty when not detouring. */
  private final List<Vector3f> detour = new ArrayList<>();
  private int detourNext;
  private boolean needsDetour;
  private Detour detourPlanner;
  // bookkeeping of the grid's AgentIndex
  int indexRound = Integer.MIN_VALUE;
  long indexKey;
  boolean indexed;

  public NavAgent(NavGrid grid) {
    this.grid = grid;
  }

  /**
   * Walks to {@code target} (planned at the next update). A target with an infinite or NaN coordinate, or far outside
   * the grid, is unreachable: the agent stands still and {@link #isPathBlocked()} is true.
   */
  public void setDestination(Vector3f target) {
    this.destination.set(target);
    this.hasDestination = true;
    this.needsPath = true;
    this.arrived = false;
    this.waited = 0f;
    this.detour.clear();
  }

  /** Stops where it is and forgets the destination. */
  public void stop() {
    this.hasDestination = false;
    this.path.clear();
    this.detour.clear();
    halt();
  }

  public boolean hasDestination() {
    return this.hasDestination;
  }

  /**
   * True once it got within {@link #stopDistance} of the destination, or (with {@link #avoidOthers}) within
   * {@link #stopDistance} of the edge of an agent that arrived at the same destination before it and stands nearer to
   * it; true until a new destination is set.
   */
  public boolean hasArrived() {
    return this.arrived;
  }

  /** The planned waypoints (the last is the destination); empty before planning or when there is no way. */
  public List<Vector3f> path() {
    return this.path;
  }

  /** Waypoints already passed. */
  public int nextWaypoint() {
    return this.next;
  }

  /** True if the last plan found no way to the destination. */
  public boolean isPathBlocked() {
    return this.hasDestination && !this.needsPath && this.path.isEmpty();
  }

  @Override
  public void update(double dtD) {
    final float dt = (float) dtD;
    final var body = entity().findOrNull(CharacterController.class);
    if (this.footOffset < 0f) {
      final var capsule = entity().findOrNull(CapsuleCollider.class);
      this.footOffset = capsule != null ? capsule.halfHeight + capsule.radius - capsule.offset.y : 0f;
    }
    if (this.radius < 0f) {
      final var capsule = body != null ? entity().findOrNull(CapsuleCollider.class) : null;
      this.radius = capsule != null ? capsule.radius : this.grid.settings().agentRadius;
    }
    final var t = entity().transform();
    t.worldPosition(this.feet).sub(0f, this.footOffset, 0f);
    this.grid.agents.track(this, this.feet.x, this.feet.z);
    if (!this.hasDestination) {
      this.velocity.zero();
      return;
    }
    this.sinceRepath += dt;
    if (this.needsPath || this.repathInterval > 0f && this.sinceRepath >= this.repathInterval) {
      plan();
    }
    if (this.needsDetour) {
      this.needsDetour = false;
      planDetour();
    }
    if (this.path.isEmpty()) {
      halt();
      return;
    }
    // past the waypoints within reach
    while (this.next < this.path.size() - 1 && flat(this.path.get(this.next)) <= this.waypointRadius) {
      this.next++;
      this.bestDistance = Float.MAX_VALUE;
    }
    final var target = this.path.get(this.next);
    final float distance = flat(target);
    if (this.next == this.path.size() - 1
        && (distance <= this.stopDistance || this.avoidOthers && nextToArrived(target, distance))) {
      this.hasDestination = false;
      this.arrived = true;
      this.next = this.path.size();
      halt();
      return;
    }
    // round standing agents first if stuck among them
    final var aim = this.detour.isEmpty() ? target : followDetour(target);
    final float aimDistance = aim == target ? distance : flat(aim);
    if (aimDistance < this.bestDistance - 0.05f) {
      if (this.bestDistance != Float.MAX_VALUE) {
        this.waited = 0f;
      }
      this.bestDistance = aimDistance;
      this.sinceProgress = 0f;
    } else if ((this.sinceProgress += dt) > this.stuckTime) {
      this.needsPath = true; // pushed off the path or blocked: plan from here
      this.needsDetour = this.avoidOthers; // and round the agents standing in the way, if any
      this.sinceProgress = 0f;
    }
    this.move.set(aim.x - this.feet.x, 0f, aim.z - this.feet.z);
    final float len = this.move.length();
    if (len < 1e-5f) {
      halt();
      return;
    }
    this.move.mul(this.speed / len);
    final boolean walking = body != null && body.isEnabled();
    // how long the chosen velocity is applied: a step, or less to stop on the target
    final float stepLen = Math.min(len, this.speed * dt) / this.speed;
    if (this.avoidOthers && this.speed > 0f) {
      avoid(walking ? dt : stepLen);
    }
    this.velocity.set(this.move);
    if (this.move.x == 0f && this.move.z == 0f) {
      this.waited += dt;
      if (walking) {
        body.walk(this.move);
      }
      return; // nowhere safe to go this step
    }
    if (this.turn) {
      t.rotation().identity().rotateY((float) Math.atan2(-this.move.x, -this.move.z));
    }
    if (walking) {
      body.walk(this.move);
      return;
    }
    // no body: slide along the path on the floors
    t.position().add(this.move.x * stepLen, 0f, this.move.z * stepLen);
    this.feet.add(this.move.x * stepLen, 0f, this.move.z * stepLen);
    final float floor = this.grid.floorHeight(this.feet);
    t.position().y += (Float.isNaN(floor) ? target.y : floor) - this.feet.y;
  }

  private void plan() {
    this.needsPath = false;
    this.sinceRepath = 0f;
    this.path.clear();
    this.path.addAll(this.grid.findPath(this.feet, this.destination));
    this.next = this.path.size() > 1 ? 1 : 0;
    this.bestDistance = Float.MAX_VALUE;
    this.sinceProgress = 0f;
  }

  // ---- detours round standing agents ------------------------------------------------------------------------------

  /**
   * How far (in metres) a detour may lead inside the two radii of a standing agent: a little, so that the lattice the
   * detour is searched on finds gaps that are just wide enough.
   */
  private static final float SQUEEZE = 0.03f;
  /** How far along the path (in metres) a detour rejoins it. */
  private static final float DETOUR_REJOIN = 3f;
  /** Distance to a detour point at which it heads for the next one, in metres. */
  private static final float DETOUR_REACH = 0.05f;

  /**
   * Plans {@link #detour}: a way round the agents standing near it (see {@link Detour}) to a point
   * {@link #DETOUR_REJOIN} along the path. Leaves it empty if nobody stands near or there is no better way.
   */
  private void planDetour() {
    this.detour.clear();
    if (this.path.isEmpty() || this.next >= this.path.size()) {
      return;
    }
    // the rejoin point
    final var rejoin = new Vector3f(this.feet);
    float left = DETOUR_REJOIN;
    int k = this.next;
    while (true) {
      final var p = this.path.get(k);
      final float d = rejoin.distance(p);
      if (d >= left) {
        rejoin.lerp(p, left / d);
        break;
      }
      left -= d;
      rejoin.set(p);
      if (++k == this.path.size()) {
        break;
      }
    }
    if (this.detourPlanner == null) {
      this.detourPlanner = new Detour(this.grid);
    }
    final var planner = this.detourPlanner;
    planner.clearBlockers();
    this.neighbours.clear();
    final float reach = this.radius + this.grid.agents.maxRadius() + flat(rejoin) + 2f;
    this.grid.agents.near(this, this.feet.x, this.feet.z, reach, this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled() || a.velocity.x != 0f || a.velocity.z != 0f) {
        continue; // only those standing still: the others are left to avoidance
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) < floor) {
        planner.addBlocker(this.other.x, this.other.z, this.radius + a.radius - SQUEEZE);
      }
    }
    if (planner.blockerCount() == 0 || !planner.plan(this.feet, rejoin, this.detour)) {
      this.detour.clear();
      return;
    }
    this.detourNext = 0;
    this.bestDistance = Float.MAX_VALUE;
  }

  /**
   * The point of {@link #detour} to head for now, skipping ahead to the farthest one in clear sight; {@code target}
   * (and the detour is over) once that is in clear sight or the detour's end is reached.
   */
  private Vector3f followDetour(Vector3f target) {
    final var planner = this.detourPlanner;
    for (int j = this.detour.size() - 1; j > this.detourNext; j--) {
      if (planner.clear(this.feet, this.detour.get(j), 0f)) {
        this.detourNext = j;
        this.bestDistance = Float.MAX_VALUE;
        break;
      }
    }
    while (this.detourNext < this.detour.size() && flat(this.detour.get(this.detourNext)) <= DETOUR_REACH) {
      this.detourNext++;
      this.bestDistance = Float.MAX_VALUE;
    }
    if (this.detourNext == this.detour.size()) {
      this.detour.clear();
      return target;
    }
    return this.detour.get(this.detourNext);
  }

  // ---- avoidance ------------------------------------------------------------------------------------------------

  /** Directions tried, in degrees from the way to the waypoint; the same side first on every agent. */
  private static final float[] ANGLES = { 0f, -15f, 15f, -30f, 30f, -45f, 45f, -60f, 60f, -75f, 75f, -90f, 90f,
      -110f, 110f, -135f, 135f, -160f, 160f, 180f };
  private static final float[] COS = new float[ANGLES.length];
  private static final float[] SIN = new float[ANGLES.length];
  static {
    for (int i = 0; i < ANGLES.length; i++) {
      COS[i] = (float) Math.cos(Math.toRadians(ANGLES[i]));
      SIN[i] = (float) Math.sin(Math.toRadians(ANGLES[i]));
    }
  }
  /** Speeds tried, as parts of {@link #speed}. */
  private static final float[] SPEEDS = { 1f, 0.5f };
  /** Look-ahead for collisions, in seconds: later ones do not matter yet. */
  private static final float HORIZON = 2f;
  /** Weight of an early collision against turning away from the waypoint (seconds). */
  private static final float URGENCY = 0.5f;
  /** Only this many of the nearest neighbours are steered around (the crowd beyond them is hidden by them). */
  private static final int MAX_NEIGHBOURS = 10;
  /** Cost added to standing still per second it has stood or made no progress (see {@link #avoid}). */
  private static final float PATIENCE = 4f;
  /** Room kept between agents beyond their radii when looking ahead, in metres. */
  private static final float MARGIN = 0.1f;

  /**
   * Replaces {@link #move} (the velocity to the waypoint) by the best safe one among the samples, given the
   * neighbours; {@code time} is how long the velocity is applied. Leaves it alone when nobody is near.
   */
  private void avoid(float time) {
    final var s = this.grid.settings();
    this.neighbours.clear();
    final float reach = this.avoidanceRange + this.radius + Math.max(s.agentRadius * 2f, this.grid.agents.maxRadius());
    this.grid.agents.near(this, this.feet.x, this.feet.z, reach, this.neighbours);
    // keep those within range on the same floor
    int n = 0;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      a.flatPosition(this.other);
      final float ox = this.other.x - this.feet.x;
      final float oz = this.other.z - this.feet.z;
      final float gap = (float) Math.sqrt(ox * ox + oz * oz) - this.radius - a.radius;
      if (gap < this.avoidanceRange && Math.abs(this.other.y - this.feet.y) < s.agentHeight) {
        if (n == this.nearX.length) {
          this.nearX = Arrays.copyOf(this.nearX, n * 2);
          this.nearZ = Arrays.copyOf(this.nearZ, n * 2);
        }
        this.nearX[n] = this.other.x;
        this.nearZ[n] = this.other.z;
        this.neighbours.set(n++, a);
      }
    }
    if (n == 0) {
      return;
    }
    if (n > MAX_NEIGHBOURS) { // the nearest ones: move them to the front
      for (int i = 0; i < MAX_NEIGHBOURS; i++) {
        int nearest = i;
        float best = Float.MAX_VALUE;
        for (int j = i; j < n; j++) {
          final float dx = this.nearX[j] - this.feet.x;
          final float dz = this.nearZ[j] - this.feet.z;
          final float d = dx * dx + dz * dz;
          if (d < best) {
            best = d;
            nearest = j;
          }
        }
        swapNeighbours(i, nearest);
      }
      n = MAX_NEIGHBOURS;
    }
    while (this.neighbours.size() > n) {
      this.neighbours.remove(this.neighbours.size() - 1);
    }
    final float px = this.move.x;
    final float pz = this.move.z;
    final float dirX = px / this.speed;
    final float dirZ = pz / this.speed;
    final boolean onGrid = this.grid.isWalkable(this.feet);
    float bestCost = Float.MAX_VALUE;
    float bestX = 0f;
    float bestZ = 0f;
    for (final float speedPart : SPEEDS) {
      for (int k = 0; k < ANGLES.length; k++) {
        final float cos = COS[k];
        final float sin = SIN[k];
        final float vx = (dirX * cos - dirZ * sin) * this.speed * speedPart;
        final float vz = (dirX * sin + dirZ * cos) * this.speed * speedPart;
        final float ex = vx - px;
        final float ez = vz - pz;
        final float cost = (float) Math.sqrt(ex * ex + ez * ez) / this.speed + URGENCY / timeToCollision(vx, vz);
        if (cost < bestCost && safe(vx * time, vz * time, onGrid)) {
          bestCost = cost;
          bestX = vx;
          bestZ = vz;
        }
      }
    }
    // standing still: always safe, costs a full turn-away, and more the longer it has waited (waiting does not help
    // against agents that stand still themselves)
    if (bestCost > 1f + URGENCY / timeToCollision(0f, 0f) + PATIENCE * this.waited) {
      bestX = 0f;
      bestZ = 0f;
    }
    this.move.set(bestX, 0f, bestZ);
  }

  /** Seconds until this agent at velocity (vx, vz) first comes too close to a neighbour; infinite if not soon. */
  private float timeToCollision(float vx, float vz) {
    final boolean finalLeg = this.next == this.path.size() - 1;
    float first = Float.POSITIVE_INFINITY;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (finalLeg && gatheredAtMine(a)) {
        continue; // walk up to those gathered at the goal: next to one it has arrived (safe() keeps it off them)
      }
      final float dx = this.nearX[i] - this.feet.x;
      final float dz = this.nearZ[i] - this.feet.z;
      // relative velocity: an agent that avoids too takes half the effort (reciprocal velocity obstacles)
      final boolean shares = a.avoidOthers && a.hasDestination;
      final float wx = shares ? 2f * vx - this.velocity.x - a.velocity.x : vx - a.velocity.x;
      final float wz = shares ? 2f * vz - this.velocity.z - a.velocity.z : vz - a.velocity.z;
      final float d2 = dx * dx + dz * dz;
      final float touch = this.radius + a.radius - squeeze(a);
      final float margin = squeeze(a) > 0f ? 0f : MARGIN;
      float c = d2 - (touch + margin) * (touch + margin);
      if (c <= 0f) {
        c = d2 - touch * touch; // already within the margin (e.g. gathered next to it): only touching counts
      }
      final float b = dx * wx + dz * wz;
      if (b <= 0f) {
        continue; // getting no closer
      }
      if (c <= 0f) {
        return 1e-4f; // already within the margin and closing in
      }
      final float aa = wx * wx + wz * wz;
      final float disc = b * b - aa * c;
      if (disc <= 0f) {
        continue; // passes by
      }
      final float t = (b - (float) Math.sqrt(disc)) / aa;
      if (t < first) {
        first = t;
      }
    }
    return first < HORIZON ? Math.max(first, 1e-4f) : Float.POSITIVE_INFINITY;
  }

  /**
   * True if moving the feet by (dx, dz) neither brings it closer to a neighbour it would overlap nor (when it stands
   * on the grid now) leaves the walkable cells.
   */
  private boolean safe(float dx, float dz, boolean onGrid) {
    final float nx = this.feet.x + dx;
    final float nz = this.feet.z + dz;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      final float r = this.radius + a.radius - squeeze(a);
      final float ox = this.nearX[i] - nx;
      final float oz = this.nearZ[i] - nz;
      final float after = ox * ox + oz * oz;
      if (after < r * r) {
        final float bx = this.nearX[i] - this.feet.x;
        final float bz = this.nearZ[i] - this.feet.z;
        if (after <= bx * bx + bz * bz) {
          return false;
        }
      }
    }
    return !onGrid || this.grid.isWalkable(this.probe.set(nx, this.feet.y, nz));
  }

  /**
   * How far it may come inside the two radii of {@code a}: {@link #SQUEEZE} while it follows a detour and {@code a}
   * stands still (to fit through a gap the detour found), else 0.
   */
  private float squeeze(NavAgent a) {
    return !this.detour.isEmpty() && a.velocity.x == 0f && a.velocity.z == 0f ? SQUEEZE : 0f;
  }

  private void swapNeighbours(int i, int j) {
    final var a = this.neighbours.get(i);
    this.neighbours.set(i, this.neighbours.get(j));
    this.neighbours.set(j, a);
    final float x = this.nearX[i];
    this.nearX[i] = this.nearX[j];
    this.nearX[j] = x;
    final float z = this.nearZ[i];
    this.nearZ[i] = this.nearZ[j];
    this.nearZ[j] = z;
  }

  /**
   * True if an agent that has arrived at (about) the same destination stands within {@link #stopDistance} of this
   * one's edge and nearer to {@code goal} (the end of the path) than this one, which is {@code distance} from it: the
   * spot is taken, so this one has arrived too (next to it) instead of circling it or planning again.
   */
  private boolean nextToArrived(Vector3f goal, float distance) {
    this.neighbours.clear();
    final float reach = this.radius + this.stopDistance
        + Math.max(this.grid.settings().agentRadius * 2f, this.grid.agents.maxRadius());
    this.grid.agents.near(this, this.feet.x, this.feet.z, reach, this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!gatheredAtMine(a)) {
        continue;
      }
      final float together = this.radius + a.radius;
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) >= floor) {
        continue;
      }
      final float reachTo = together + this.stopDistance;
      final float ox = this.other.x - this.feet.x;
      final float oz = this.other.z - this.feet.z;
      if (ox * ox + oz * oz > reachTo * reachTo) {
        continue;
      }
      final float gx = this.other.x - goal.x;
      final float gz = this.other.z - goal.z;
      if (gx * gx + gz * gz < distance * distance) {
        return true;
      }
    }
    return false;
  }

  /**
   * True if {@code a} has arrived (and stands) at about this agent's destination: within the two radii of it, on the
   * same floor.
   */
  private boolean gatheredAtMine(NavAgent a) {
    if (!a.arrived || a.hasDestination || !a.isEnabled()) {
      return false;
    }
    final float together = this.radius + a.radius;
    final float dx = a.destination.x - this.destination.x;
    final float dz = a.destination.z - this.destination.z;
    return dx * dx + dz * dz <= together * together
        && Math.abs(a.destination.y - this.destination.y) < this.grid.settings().agentHeight;
  }

  /** Where this agent's feet are now (its origin less the foot offset). */
  private void flatPosition(Vector3f dest) {
    entity().transform().worldPosition(dest).sub(0f, Math.max(this.footOffset, 0f), 0f);
  }

  private void halt() {
    this.velocity.zero();
    final var body = entity().findOrNull(CharacterController.class);
    if (body != null) {
      body.walk(0f, 0f);
    }
  }

  private float flat(Vector3f p) {
    return (float) Math.hypot(p.x - this.feet.x, p.z - this.feet.z);
  }
}
