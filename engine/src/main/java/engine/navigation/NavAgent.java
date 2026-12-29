package engine.navigation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.joml.Vector3f;

import engine.ecs.Component;
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;

/**
 * Walks its entity to a destination along a {@link NavGrid} path. With a {@link CharacterController} on the entity it
 * steers that (so it collides, climbs steps and falls like a player); without one it moves the entity's position
 * along the path itself, at the floor's height. It turns to face where it goes (about Y) when {@link #turn} is set.
 * It plans again when the destination changes, when it has made no progress for {@link #stuckTime} seconds, and
 * every {@link #repathInterval} seconds if that is above zero (for targets that move). With {@link #avoidOthers} it
 * also plans again when, entering another walkable cell of the grid, it can no longer walk straight to the waypoint it
 * heads for (the others pushed it round a corner): at most once per {@link #stuckTime} for the same waypoint, not
 * within a quarter of {@link #stuckTime} of its last plan, and such a plan is no progress for the watchdog (walking
 * back along it does not count as getting along its way).
 *
 * <p>
 * With {@link #avoidOthers} (the default) it steps around the other agents of the same grid instead of walking into
 * them: each update it tries directions and speeds around the one to its next waypoint and takes the one that keeps
 * clear of its neighbours (those within {@link #avoidanceRange}) for longest while turning least, sharing the effort
 * with neighbours that avoid too (each takes half). It never steps closer to another agent than the two
 * {@link #radius radii} together, nor (once it stands on a walkable cell) onto a cell the grid does not report as
 * walkable, also when no other agent is near; a character controller can still be pushed off by physics. Agents that
 * have arrived, or do not avoid themselves, are still avoided by the others; a disabled agent, or one whose entity
 * left the scene, is not. Neighbours are found through buckets of the grid's agents, not by looking at every agent,
 * and only the ten nearest count. Avoidance is per grid: agents of different grids ignore each other. Agents of any
 * {@link #radius} are found (the search reaches as far as the largest radius on the grid).
 *
 * <p>
 * Standing still costs it more the longer it waits, so it turns away from agents that stand still themselves instead
 * of waiting for them. If it still makes no progress among standing agents it plans a short detour round them on a
 * lattice finer than the grid's cells (it may then pass a standing agent up to 3 cm inside the two radii; with a
 * character controller it keeps its capsule's skin from theirs instead). Every straight leg of a detour stays on
 * walkable cells, and a detour that cannot reach its path again ends at the nearest point from which the path is in
 * walkable straight sight, never round the far side of a wall. The detour is searched in a window round the agent
 * and the point 3 m along its path where it rejoins it; if the way round is not in it, in wider ones up to 38.4 m
 * across, centred between those two points (less with grid cells under 0.2 m), so a row of standing agents that
 * reaches up to about 18 m sideways past the agent is walked round, also when the shorter way round leads away from
 * the destination first (round the other end of a short wall): it keeps to a way while it gets along it. Past a
 * longer row it waits until they move (at the point nearest its way that it found). While the wider windows find no
 * way round it searches them again only after 2, then 4, then every 8 times {@link #stuckTime} (the first window,
 * which finds a gap that opens next to it, every time), so agents waiting behind a row stay cheap.
 *
 * <p>
 * Agents sent to the same spot gather round it: one that comes within {@link #stopDistance} of the edge of an agent
 * that has already arrived there (and stands nearer the spot) has arrived too, so a group meeting at a point stops
 * instead of circling the first one forever. One that is stuck next to the group (it has got neither closer to the spot
 * nor along its way for {@link #stuckTime}) joins it too: on its last leg next to any agent that arrived there if it
 * can walk straight to the path's end, and before that if the group stands on the waypoint it heads for (an agent that
 * arrived there within the two radii and {@link #waypointRadius} of it), it can walk straight to that waypoint and to
 * an agent that arrived there next to it. One that walks on, or whose waypoint is free, keeps going, so a group
 * arriving in single file round a wall end gathers round the spot instead of stopping as a queue down the path. Without
 * {@link #avoidOthers} it only arrives at the spot itself. The group keeps counting as gathered when the agent on the
 * spot leaves: a newcomer then stops next to the group, not on the free spot.
 *
 * <p>
 * Agents sent to spots packed close together (nearer than one and a half times the two radii, 0.9 m with the default
 * sizes, but not the same spot) stop on their own spot: on its last leg, once another agent near the path's end is sent
 * to such a spot, an avoiding agent ends its path on its destination instead of the centre of the destination's cell
 * (where it would stand up to 0.35 m off its spot, in a neighbour's way). One whose spot is shut out by neighbours that
 * arrived first at spots packed round its own joins them where it stands once stuck for {@link #stuckTime} next to one
 * of them that it can walk straight to: if they leave it no room within {@link #stopDistance} of its spot, within its
 * diameter and twice {@link #stopDistance} of the spot (1.0 m with the default sizes); if they stand round the spot
 * with every gap between them narrower than itself, next to one that stands nearer the spot, within two diameters and
 * {@link #stopDistance} of it (1.4 m: it cannot get nearer than about 1.3 m then); and so too, after twice {@link
 * #stuckTime}, if there is a gap but others round their spots keep it from getting through. So {@link #hasArrived()}
 * can be true up to 1.4 m from the spot; further away it goes on trying.
 *
 * <p>
 * An agent leaving such a group (it arrived there and was given a new destination) can be shut in by the others. Once
 * it has got neither closer to its destination nor along its way (by a quarter of what it walks in {@link #stuckTime},
 * counted from the shortest way since its path was planned or since the first detour after that: a later detour that
 * makes the way longer starts nothing again) for {@link #stuckTime} seconds (and every half of that while this lasts)
 * it plans again, with a detour that does not squeeze, and asks the agents of that group that it touches (or is within
 * 0.15 m of) on its way out to make room. One that has arrived there, has no destination and avoids others steps aside:
 * as little as clears the leaver's way (at most the leaver's diameter + 0.1 m), at most at its {@link #speed}, never
 * closer to another agent than the two radii nor off the walkable cells. If it has no room it can ask the agents of the
 * group behind it in turn (one more level). It stays arrived ({@link #hasArrived()} stays true,
 * {@link #hasDestination()} false), plans no path and stays where it stepped to. A group never moves for newcomers or
 * agents passing by, and an agent without {@link #avoidOthers} never makes room.
 *
 * <p>
 * Two walking agents whose paths go opposite ways and that meet head-on where they cannot get past each other (a
 * passage two capsules wide: with character controllers, whose skins keep their capsules apart, a slot 1.2 m wide for
 * radius 0.3 m) do not stand face to face: once one of them has made no progress for half of {@link #stuckTime}, one
 * gives way (#119). It is the one with the shorter way to a place beside the other's way, clear of it by both radii,
 * 0.1 m and a controller's skin, with room for a capsule all round (on a tie the agent made later): it walks there,
 * backing out along the other's way from where it stands (up to 15 m back, out of the passage), and waits until that
 * agent, and those coming after it along that way, have passed (at most ten times {@link #stuckTime}), then plans its
 * way again. If it comes no nearer to that place for {@link #stuckTime} (its way out is blocked), it stops giving way
 * and the other agent gives way to it instead. An avoiding agent also gives way to one that does not avoid others and
 * to one that gives way towards it, so the agents behind it back out in turn. Two agents without a character
 * controller do not give way where the walkable floor across their way is as wide as both radii (they pass side by
 * side). Two agents with character controllers wedged side by side at the mouth of such a passage, both going in,
 * sort themselves out the same way: the one made later steps back about a metre and lets the other in first.
 * {@link #hasArrived()} stays false meanwhile. Without {@link #avoidOthers} it never gives way.
 *
 * <p>
 * Positions are those of the entity's origin; {@link #footOffset} is how far its feet are below it (for a character
 * controller's capsule, its half height plus radius: set automatically on the first update). With a character
 * controller the feet are a further {@link CharacterController#skinWidth} lower, on the floor its capsule hovers over.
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
  /**
   * Seconds since it last got closer to its destination than it had been (see {@link #closest}), or a good bit further
   * along the way it follows (see {@link #wayClosest}), which may first lead away from the destination.
   */
  private float stalled;
  /** Value of {@link #stalled} at which the watchdog next makes it plan again (see {@link #update}). */
  private float watchdog;
  /** The next detour must fit without {@link #SQUEEZE} and may ask for room whatever it finds (set by the watchdog). */
  private boolean strict;
  private float closest = Float.MAX_VALUE;
  /**
   * The shortest way left (see {@link #wayLeft}) since the path was last planned, or since the first detour after
   * that (#78). A later detour does not start it again: walking part of a new detour that only makes the way longer is
   * no progress (#72).
   */
  private float wayClosest = Float.MAX_VALUE;
  /**
   * The path was planned, or the first detour since: {@link #wayClosest} starts again from the new way's length (with
   * its detour, if any).
   */
  private boolean replanned;
  /** Detours planned since the path was last planned (see {@link #replanned}). */
  private int detoursSincePlan;
  /** The grid-sized cell it stood in at the last update (see {@link #update}), to check its sight of the waypoint. */
  private long lastCell = Long.MIN_VALUE;
  /**
   * The pending plan is a corner re-plan (see {@link #update}): it keeps the progress counts, so walking back along the
   * new path to where it lost sight of the waypoint is no progress and the watchdog still fires (#78, QA round 1).
   */
  private boolean cornerPlan;
  /**
   * Seconds before it may make another corner re-plan for the waypoint {@link #lostSight} (at most one per
   * {@link #stuckTime} for the same waypoint).
   */
  private float cornerFor;
  /** The waypoint whose sight the last corner re-plan lost. */
  private final Vector3f lostSight = new Vector3f(Float.NaN);
  /** It looked on its last leg whether to end the path on its destination (see {@link #endOnSpot}). */
  private boolean onSpot;
  /** {@link #nextToArrived} only counts agents it can walk straight to (set while {@link #joinsGroup} asks). */
  private boolean reachableOnly;
  /** Seconds before it may search the detour's wider windows again, after they found no way round. */
  private float noWideFor;
  /** Times in a row the wider windows found no way round (see {@link #missedWide}). */
  private int wideMisses;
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
  /** Angles round its destination and radii of the agents that arrived round it (see {@link #spotState}). */
  private float[] ringAngle = new float[8];
  private float[] ringRadius = new float[8];
  private float[] ringX = new float[8];
  private float[] ringZ = new float[8];
  private final Vector3f probe = new Vector3f();
  /** Floor height of the waypoint it heads for this update (see {@link #onFloors}); NaN when not following a path. */
  private float legFloor = Float.NaN;
  /** Way round standing agents, planned when stuck among them; empty when not detouring. */
  private final List<Vector3f> detour = new ArrayList<>();
  private int detourNext;
  /**
   * Index of the path's first waypoint after the point where the detour rejoins the path, if the detour gets there;
   * -1 if not (or the path was planned again since). Its end heads on for that waypoint, not back to one it went round.
   */
  private int detourJoins = -1;
  private boolean needsDetour;
  private Detour detourPlanner;
  /** Where it arrived last, while it walks away from there (it may then ask the group it left to make room). */
  private final Vector3f leftFrom = new Vector3f();
  private boolean leaving;
  /**
   * How far the current detour leads inside the two radii of standing agents: {@link #SQUEEZE}, or less than nothing
   * for a character controller (its capsule keeps a skin from the others' capsules).
   */
  private float squeeze;
  /** Where it steps aside to while it makes room for a walker (see {@link #makeRoom}). */
  private final Vector3f yieldTo = new Vector3f();
  private boolean yielding;
  private float yieldTime;
  /** Seconds during which it is not asked to make room again, after it found no room to step to. */
  private float noRoomFor;
  /** Unit direction (XZ) it wanted to walk at its last update, before avoidance; zero when it did not walk. */
  private final Vector3f want = new Vector3f();
  /** It gives way to an agent it met head-on (see {@link #givesWayTo}). */
  private boolean givingWay;
  /** The walker whose way it keeps clear while it gives way (the one it waits for to pass). */
  private NavAgent wayRoot;
  /** That walker's way (x, y, z triples) when it began to give way. */
  private float[] rootWay = new float[0];
  /** How far along {@link #rootWay} (in metres) the point is where it steps off it to give way. */
  private float spotArc;
  /** Its way to the place where it gives way (the last point); empty when not giving way. */
  private final List<Vector3f> wayOut = new ArrayList<>();
  private int wayOutNext;
  /** Seconds it has been giving way. */
  private float givenFor;
  /** Nearest it has come to the place where it gives way, and the seconds since it last came 0.1 m nearer. */
  private float outClosest;
  private float outStalled;
  /**
   * The walker it stopped giving way to because its way out was blocked, and the seconds during which it does not
   * give way to that walker again (that walker gives way to it instead).
   */
  private NavAgent refused;
  private float refusedFor;
  /** Seconds before it looks again whether it meets another agent head-on. */
  private float headOnFor;
  /** Decides who gives way when both would have the same way back (the agent made later gives way). */
  private final int order = CREATED.getAndIncrement();
  /** Number of times it began to give way to an agent it met head-on, for tests. */
  int givesWay;
  /** Number of paths planned, for tests. */
  int plans;
  /** Number of times it started making room (see {@link #makeRoom}), for tests. */
  int yields;
  /** Number of detours planned round standing agents (not counting plans that found none), for tests. */
  int detours;
  /** Number of times the watchdog made it plan again (see {@link #update}), for tests. */
  int watchdogs;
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
    if (this.arrived) {
      this.leftFrom.set(this.destination);
      this.leaving = true;
    }
    this.yielding = false;
    this.destination.set(target);
    this.hasDestination = true;
    this.needsPath = true;
    this.cornerPlan = false;
    this.cornerFor = 0f;
    this.arrived = false;
    this.waited = 0f;
    this.stalled = 0f;
    this.watchdog = 0f;
    this.strict = false;
    this.closest = Float.MAX_VALUE;
    this.wayClosest = Float.MAX_VALUE;
    this.noWideFor = 0f;
    this.wideMisses = 0;
    this.detour.clear();
    this.givingWay = false;
    this.wayRoot = null;
    this.headOnFor = 0f;
    this.refused = null;
    this.refusedFor = 0f;
  }

  /** Stops where it is and forgets the destination. */
  public void stop() {
    this.hasDestination = false;
    this.path.clear();
    this.detour.clear();
    this.yielding = false;
    this.givingWay = false;
    this.wayRoot = null;
    halt();
  }

  public boolean hasDestination() {
    return this.hasDestination;
  }

  /**
   * True once it got within {@link #stopDistance} of the destination, or (with {@link #avoidOthers}) within
   * {@link #stopDistance} of the edge of an agent that arrived at the same destination before it and stands nearer to
   * it, or (with {@link #avoidOthers}) it joined the agents that arrived at spots packed round its own and shut it out
   * of it, up to two diameters and {@link #stopDistance} (1.4 m with the default sizes) from the spot (see the class
   * description); true until a new destination is set.
   */
  public boolean hasArrived() {
    return this.arrived;
  }

  /** The planned waypoints (the last is the destination); empty before planning or when there is no way. */
  public List<Vector3f> path() {
    return this.path;
  }

  /** Its detour planner (null before the first detour), for tests. */
  Detour detourPlanner() {
    return this.detourPlanner;
  }

  /** The detour it follows round standing agents (its remaining turning points), for tests; empty when none. */
  List<Vector3f> detour() {
    return this.detour.subList(Math.min(this.detourNext, this.detour.size()), this.detour.size());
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
    // a character controller keeps its capsule a skin above the floor it stands on: the feet are on the floor, so the
    // walkable checks below see a step down of up to the grid's step height as one (#67)
    final float hover = body != null && body.isEnabled() ? Math.max(body.skinWidth, 0f) : 0f;
    t.worldPosition(this.feet).sub(0f, this.footOffset + hover, 0f);
    this.grid.agents.track(this, this.feet.x, this.feet.z);
    if (!this.hasDestination) {
      if (this.yielding) {
        stepAside(dt, body);
        return;
      }
      if (this.noRoomFor > 0f) {
        this.noRoomFor -= dt;
      }
      this.velocity.zero();
      this.want.zero();
      return;
    }
    this.sinceRepath += dt;
    if (this.noWideFor > 0f) {
      this.noWideFor -= dt;
    }
    if (this.cornerFor > 0f) {
      this.cornerFor -= dt;
    }
    if (this.headOnFor > 0f) {
      this.headOnFor -= dt;
    }
    if (this.refusedFor > 0f) {
      this.refusedFor -= dt;
    }
    if (this.givingWay) {
      giveWay(dt, body);
      return;
    }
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
    if (this.avoidOthers && !this.onSpot && this.next == this.path.size() - 1) {
      endOnSpot(this.path.get(this.next));
    }
    final var target = this.path.get(this.next);
    final float distance = flat(target);
    // pushed round a corner by the others (avoidance, or a capsule sliding along a wall): once the waypoint it heads
    // for is out of walkable straight sight, plan from here (checked when it enters another cell; #78). Not from a
    // cell off the walkable ones (a capsule pushed into a wall's margin), where no straight line is walkable: else it
    // planned at every cell along a wall. At most once per stuckTime for the same lost waypoint, and keeping the
    // progress counts: a leaver pushed beside a wall end by its group planned again and again, each new path led back
    // through the same waypoint, and walking it counted as progress, so the watchdog never asked the group for room
    // (QA round 1 on PR #83)
    if (this.avoidOthers && this.detour.isEmpty()) {
      final float cs = this.grid.settings().cellSize;
      final long cell = (long) Math.floor(this.feet.x / cs) << 32 | (long) Math.floor(this.feet.z / cs) & 0xffffffffL;
      // and not within stuckTime / 4 of the last plan (it then checks again at every update until then): pushed back
      // through the cells by a stream of others, it planned at each cell, three times in 0.15 s (#84)
      if (cell != this.lastCell && this.sinceRepath >= this.stuckTime * 0.25f) {
        this.lastCell = cell;
        if ((this.cornerFor <= 0f || !this.lostSight.equals(target.x, target.y, target.z))
            && this.grid.isWalkable(this.feet) && !this.grid.walkableLine(this.feet, target)) {
          this.needsPath = true;
          this.cornerPlan = true;
          this.cornerFor = this.stuckTime;
          this.lostSight.set(target);
        }
      }
    }
    // the path ends on the centre of the destination's cell, up to 0.35 m from the destination itself: an avoiding
    // agent also stops within stopDistance of the destination, else an agent standing next to that centre could keep
    // it from getting within stopDistance of it for ever, though it stands on its destination (QA on PR #65)
    if (this.next == this.path.size() - 1 && (distance <= this.stopDistance
        || this.avoidOthers && (atDestination(target) || nextToArrived(target, distance)))
        || this.avoidOthers && joinsGroup(target)) {
      this.hasDestination = false;
      this.arrived = true;
      this.leaving = false;
      this.next = this.path.size();
      halt();
      return;
    }
    // Getting unstuck, in steps: no progress to where it heads for stuckTime / 2 -> detour round standing agents (it
    // may squeeze 3 cm); for stuckTime -> plan the path again and a detour. Neither closer to the destination nor along
    // its way for stuckTime (the watchdog, again every stuckTime / 2) -> plan again with a detour that does not squeeze
    // and, when leaving a group, ask its members in the way to make room. Moving on the spot does not count as
    // progress.
    // closer to the destination than ever since it was set, or a good bit further along the way it follows (the
    // detour, then the path) than ever since the path was planned? Planning a new way, longer or not, is no progress;
    // walking along a path that first leads away from the destination (round a wall, out of a dead end) is, and so is
    // walking the first detour planned since the path (a long way round a row next to a wall, #78). Later detours
    // count from the best way before them: else planning detour after detour round a group and walking a bit of each
    // counted as progress for ever and the watchdog never planned a straight way to the group (#72).
    final float left = (float) Math.hypot(this.destination.x - this.feet.x, this.destination.z - this.feet.z);
    final float way = wayLeft();
    if (this.replanned) {
      this.wayClosest = way;
      this.replanned = false;
    }
    boolean progress = false;
    if (left < this.closest - 0.05f) {
      this.closest = left;
      progress = true;
    }
    if (way < this.wayClosest - Math.max(0.05f, WAY_PROGRESS * this.speed * this.stuckTime)) {
      this.wayClosest = way;
      progress = true;
    }
    if (progress) {
      this.stalled = 0f;
      this.watchdog = this.stuckTime;
    } else if ((this.stalled += dt) >= this.watchdog && this.avoidOthers && this.watchdog > 0f) {
      // no closer to the destination nor along its way for a while, whatever it has tried: plan again, without
      // squeezing (a gap it could not pass) and asking its old group for room if it is leaving one
      this.watchdog += this.stuckTime * 0.5f;
      this.watchdogs++;
      if (this.sinceRepath >= this.stuckTime * 0.25f || this.path.isEmpty()) {
        this.needsPath = true;
      } else {
        // it planned from about here a moment ago: keep that path, but count from it as from a new plan (#84)
        this.replanned = true;
        this.detoursSincePlan = 0;
      }
      this.cornerPlan = false;
      this.needsDetour = true;
      this.strict = true;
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
    } else {
      final float before = this.sinceProgress;
      if ((this.sinceProgress += dt) > this.stuckTime) {
        this.needsPath = true; // pushed off the path or blocked: plan from here
        this.cornerPlan = false;
        this.needsDetour = this.avoidOthers; // and round the agents standing in the way, if any
        this.sinceProgress = 0f;
      } else if (this.avoidOthers && before <= this.stuckTime * 0.5f && this.sinceProgress > this.stuckTime * 0.5f) {
        this.needsDetour = true; // look for a way round standing agents early
      }
    }
    if (this.avoidOthers && this.headOnFor <= 0f
        && (this.stalled >= this.stuckTime * 0.5f || this.sinceProgress >= this.stuckTime * 0.5f)
        && (givesWayTo(aim) || fallsBack())) {
      giveWay(dt, body);
      return;
    }
    steer(aim, target.y, dt, body);
  }

  /**
   * Walks one step towards {@code aim} (avoiding the others with {@link #avoidOthers}): with a character controller by
   * steering it, else by moving the entity along the floors ({@code floorY}, the floor of the waypoint it heads for,
   * where it finds none).
   */
  private void steer(Vector3f aim, float floorY, float dt, CharacterController body) {
    final var t = entity().transform();
    this.move.set(aim.x - this.feet.x, 0f, aim.z - this.feet.z);
    final float len = this.move.length();
    if (len < 1e-5f) {
      halt();
      return;
    }
    this.want.set(this.move.x / len, 0f, this.move.z / len);
    this.move.mul(this.speed / len);
    final boolean walking = body != null && body.isEnabled();
    // how long the chosen velocity is applied: a step, or less to stop on the target
    final float stepLen = Math.min(len, this.speed * dt) / this.speed;
    if (this.avoidOthers && this.speed > 0f) {
      this.legFloor = floorY;
      avoid(walking ? dt : stepLen);
      this.legFloor = Float.NaN;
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
    t.position().y += (Float.isNaN(floor) ? floorY : floor) - this.feet.y;
  }

  private void plan() {
    this.plans++;
    this.needsPath = false;
    this.sinceRepath = 0f;
    this.path.clear();
    this.path.addAll(this.grid.findPath(this.feet, this.destination));
    this.onSpot = false;
    this.next = this.path.size() > 1 ? 1 : 0;
    this.bestDistance = Float.MAX_VALUE;
    this.sinceProgress = 0f;
    if (!this.cornerPlan) {
      this.replanned = true;
      this.detoursSincePlan = 0;
    }
    this.cornerPlan = false;
    this.detourJoins = -1;
  }

  /**
   * On its last leg, with {@link #avoidOthers}, near the path's end {@code end} (within {@link #avoidanceRange} and the
   * reach of {@link #packedSpots}): once another agent near there is sent to (or arrived at) a spot packed next to its
   * own, it ends the path on its destination itself instead of the centre of the destination's cell, if the
   * destination stands on that cell's floor and it can walk straight to it (#84). The grid's path ends on the cell
   * centre, up to half a cell's diagonal (0.35 m) from the destination: an agent that stopped there stood in the way of
   * a neighbour sent to a spot 0.8 m from its own, which then could never get within {@link #stopDistance} of its spot
   * and planned again and again. A group sent to one spot, and agents sent to spots further apart, stop as before.
   */
  private void endOnSpot(Vector3f end) {
    final float reach = packedReach(Math.max(this.radius, this.grid.agents.maxRadius()));
    if (flat(end) > reach + this.avoidanceRange || !packedSpots(end, reach)) {
      return; // looks again at the next update
    }
    this.onSpot = true;
    final var spot = new Vector3f(this.destination.x, end.y, this.destination.z);
    if (!Float.isFinite(spot.x) || !Float.isFinite(spot.z) || spot.x == end.x && spot.z == end.z) {
      return;
    }
    final var cell = this.grid.nearestWalkable(spot, Float.NaN);
    if (cell != null && cell.x == end.x && cell.z == end.z && Math.abs(cell.y - end.y) <= 1e-4f
        && this.grid.walkableLine(this.feet, spot)) {
      end.set(spot); // the destination stands on the floor of the path's last cell
    }
  }

  /**
   * How far apart (in metres) the spots of this agent and of one of radius {@code other} are packed: nearer than one
   * and a half times the two radii (0.9 m with the default sizes, such as a squad's spots 0.8 m apart). An agent
   * stopped on the centre of its spot's cell may then stand in the way of the other getting within
   * {@link #stopDistance} of its spot, and one whose neighbours arrived first may be shut out of its spot. Spots
   * further apart (QA's 1.2 m layouts on PR #117) keep the rules from before #84: ending on the spot packed them
   * tighter than the cell centres did, and more agents were left outside the block.
   */
  private float packedReach(float other) {
    return 1.5f * (this.radius + other);
  }

  /**
   * True if an agent near {@code end} (the path's end, within {@code reach} and {@link #avoidanceRange}) is sent to,
   * or arrived at, a spot on its floor packed next to this one's destination (see {@link #packedReach}) but not within
   * the two radii of it (that would be the same spot, a group gathering round it).
   */
  private boolean packedSpots(Vector3f end, float reach) {
    this.neighbours.clear();
    this.grid.agents.near(this, end.x, end.z, reach + this.avoidanceRange, this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled() || !a.hasDestination && !a.arrived) {
        continue;
      }
      final float together = this.radius + a.radius;
      final float packed = packedReach(a.radius);
      final float dx = a.destination.x - this.destination.x;
      final float dz = a.destination.z - this.destination.z;
      final float d2 = dx * dx + dz * dz;
      if (d2 > together * together && d2 < packed * packed
          && Math.abs(a.destination.y - this.destination.y) < floor) {
        return true;
      }
    }
    return false;
  }

  /**
   * Length (on the XZ plane) of the way left: along the rest of the detour, if any, then from there along the path's
   * remaining waypoints. Following it, passing a waypoint or ending a detour never makes it longer.
   */
  private float wayLeft() {
    float sum = 0f;
    float x = this.feet.x;
    float z = this.feet.z;
    for (int j = this.detourNext; j < this.detour.size(); j++) {
      final var p = this.detour.get(j);
      sum += (float) Math.hypot(p.x - x, p.z - z);
      x = p.x;
      z = p.z;
    }
    final int from = this.detourNext < this.detour.size() ? Math.max(this.next, this.detourJoins) : this.next;
    for (int k = from; k < this.path.size(); k++) {
      final var p = this.path.get(k);
      sum += (float) Math.hypot(p.x - x, p.z - z);
      x = p.x;
      z = p.z;
    }
    return sum;
  }

  // ---- detours round standing agents ------------------------------------------------------------------------------

  /**
   * How far (in metres) a detour may lead inside the two radii of a standing agent: a little, so that the lattice the
   * detour is searched on finds gaps that are just wide enough.
   */
  private static final float SQUEEZE = 0.03f;
  /**
   * How much wider than its diameter (in metres) a gap between two agents that arrived round its spot must be for an
   * agent to get through it to its spot (see {@link #spotState}).
   */
  private static final float PASS = 0.1f;
  /**
   * Times {@link #stuckTime} an agent stuck next to the agents round its spot waits before it joins them though they
   * leave a way in (see {@link #shutOutOfSpot}).
   */
  private static final float SHUT_OUT_WAIT = 2f;
  /** {@link #spotState}: it can get within {@link #stopDistance} of its spot. */
  private static final int SPOT_OPEN = 0;
  /** {@link #spotState}: the agents that arrived round its spot leave it no room within {@link #stopDistance} of it. */
  private static final int SPOT_TAKEN = 1;
  /** {@link #spotState}: there is room on its spot, but no gap between the agents round it to get there through. */
  private static final int SPOT_SHUT_IN = 2;
  /**
   * Part of the way it can walk in {@link #stuckTime} that it must get further along its way (not closer to the
   * destination) for the watchdog to count it as progress: much more than shuffling on the spot.
   */
  private static final float WAY_PROGRESS = 0.25f;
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
    this.squeeze = skin() > 0f ? -skin() : this.strict ? 0f : SQUEEZE;
    final boolean strictNow = this.strict;
    this.strict = false;
    // only those standing still: the others are left to avoidance
    int n = 0;
    final float[] at = new float[this.neighbours.size() * 2];
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled() || a.velocity.x != 0f || a.velocity.z != 0f) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) < floor) {
        at[2 * n] = this.other.x;
        at[2 * n + 1] = this.other.z;
        this.neighbours.set(n++, a);
        planner.addBlocker(this.other.x, this.other.z, this.radius + a.radius - this.squeeze);
      }
    }
    if (n == 0) {
      return;
    }
    this.blockerCount = n;
    this.blockerReach = reach;
    final boolean found = planner.plan(this.feet, rejoin, this.detour, this.widening, this.noWideFor <= 0f);
    missedWide(planner);
    if (this.leaving && this.stalled >= this.stuckTime && (strictNow || !(found && planner.reached()))) {
      // shut in by the group it is leaving: plan through those of them that may make room, and ask the ones in reach
      planner.clearBlockers();
      for (int i = 0; i < n; i++) {
        final var a = this.neighbours.get(i);
        planner.addBlocker(at[2 * i], at[2 * i + 1], this.radius + a.radius - this.squeeze, mayMakeRoom(a) ? i : -1);
      }
      this.blockerReach = reach;
      final boolean through = planner.plan(this.feet, rejoin, this.detour, this.widening, this.noWideFor <= 0f);
      missedWide(planner);
      if (through) {
        final float[] way = planner.way(WAY_BEYOND, new float[0]);
        final int points = planner.wayCount;
        for (int i = 0; i < n; i++) {
          final var a = this.neighbours.get(i);
          final float gap = (float) Math.hypot(at[2 * i] - this.feet.x, at[2 * i + 1] - this.feet.z) - this.radius
              - a.radius;
          if (gap < MARGIN + ASK_REACH && planner.crosses(i)) {
            a.makeRoom(this, way, points, 0);
          }
        }
      }
    } else if (!found) {
      this.detour.clear();
    }
    this.detourNext = 0;
    this.bestDistance = Float.MAX_VALUE;
    this.detourJoins = !this.detour.isEmpty() && planner.reached() ? Math.min(k, this.path.size() - 1) : -1;
    if (!this.detour.isEmpty()) {
      this.detours++;
      // the first detour since the path was planned is the way it takes (round a row next to a wall, say): walking it
      // is progress. Later ones count from the best way so far (#72, #78)
      if (this.detoursSincePlan++ == 0) {
        this.replanned = true;
      }
    }
  }

  /**
   * After a detour search in the wider windows: if they found no way round, it does not search them again for twice
   * {@link #stuckTime}, then 4 and from then on 8 times that while they keep finding none (the agents in the way
   * stand still; a gap that opens near it is still found in the first window). Once they find a way, or it is given a
   * new destination, it starts again from twice.
   */
  private void missedWide(Detour planner) {
    if (planner.widened()) {
      if (planner.reached()) {
        this.wideMisses = 0;
      } else {
        this.noWideFor = this.stuckTime * (2 << Math.min(this.wideMisses++, WIDE_BACKOFF));
      }
    }
  }

  /** The longest wait between searches of the wider windows that find no way round is 2^(this + 1) stuckTimes. */
  private static final int WIDE_BACKOFF = 2;

  /** Standing agents added to the detour planner from {@link #neighbours} (its first ones), and how far it looked. */
  private int blockerCount;
  private float blockerReach;
  private final List<NavAgent> far = new ArrayList<>();
  /** Adds the standing agents a wider detour window needs (see {@link #addFarBlockers}). */
  private final Detour.Widening widening = this::addFarBlockers;

  /**
   * Adds to the detour planner, as blockers that do not make room, the agents standing on its floor that can reach
   * into a window whose farthest corner is {@code corner} metres away and that it has not added yet.
   */
  private void addFarBlockers(float corner) {
    // an agent beyond the window's farthest corner by less than the two radii still blocks lattice points in it
    final float radius = corner + this.radius + this.grid.agents.maxRadius();
    if (radius <= this.blockerReach) {
      return;
    }
    this.far.clear();
    this.grid.agents.near(this, this.feet.x, this.feet.z, radius, this.far);
    final float floor = this.grid.settings().agentHeight;
    final var p = new Vector3f();
    outer: for (final var a : this.far) {
      if (!a.isEnabled() || a.velocity.x != 0f || a.velocity.z != 0f) {
        continue;
      }
      for (int i = 0; i < this.blockerCount; i++) {
        if (this.neighbours.get(i) == a) {
          continue outer;
        }
      }
      a.flatPosition(p);
      final float d = (float) Math.hypot(p.x - this.feet.x, p.z - this.feet.z);
      if (Math.abs(p.y - this.feet.y) < floor && d >= this.blockerReach && d < radius) {
        this.detourPlanner.addBlocker(p.x, p.z, this.radius + a.radius - this.squeeze);
      }
    }
    this.far.clear();
    this.blockerReach = radius;
  }

  // ---- giving way to an agent met head-on -------------------------------------------------------------------------

  /**
   * Gap (beyond the two radii and a character controller's skin) within which an agent walking towards it counts as
   * meeting it head-on, in metres.
   */
  private static final float CONTACT = 0.15f;
  /** How far along the other's way (in metres) it looks for a place to give way. */
  private static final float GIVE_WAY_REACH = 15f;
  /** How far along the way it keeps clear (in metres) a walker coming along it makes it wait on. */
  private static final float GIVE_WAY_LOOK = 6f;
  /** Longest wait while giving way, in times {@link #stuckTime}. */
  private static final float GIVE_WAY_WAIT = 10f;
  /** Ways back to a place to give way that differ by less than this (in metres) are as long. */
  private static final float GIVE_WAY_TIE = 0.25f;
  /** How far beyond the room an agent needs to pass it may step off the way it gives way to, in metres. */
  private static final float GIVE_WAY_SIDE = 1f;
  private static final AtomicInteger CREATED = new AtomicInteger();

  /**
   * Called when it has made no progress for half of {@link #stuckTime}, heading for {@code aim}: true if an agent that
   * walks the other way stands against it (in front, within {@link #CONTACT}) and this one gives way to it (#119). Two
   * capsules can meet in a passage too narrow to pass in (with character controllers a slot 1.2 m wide is: their
   * skins keep them apart). Two agents without bodies do not give way where the walkable floor across their way is as
   * wide as both radii, and it does not give way to an agent it stopped giving way to because its way out was blocked
   * (see {@link #outBlocked}; that agent gives way to it instead). It gives way to an agent that gives way itself
   * (unless to this one; it then keeps clear of that agent's way out and of the way that agent keeps clear) and to one
   * that does not avoid others; between two agents that avoid, the one with the shorter way to a place off the other's
   * way gives way (on a tie the one made later). That place is the nearest point along the other's way (up to
   * {@link #GIVE_WAY_REACH} on from where it stands) beside which a point clear of that way by both radii,
   * {@link #MARGIN} and a controller's skin is walkable with room all round (see {@link #roomyAt}), in straight
   * walkable sight and clear of standing agents. It walks there and waits until the walker has passed (and the walkers
   * coming after it along that way), at most {@link #GIVE_WAY_WAIT} times {@link #stuckTime}, then plans its way again.
   */
  private boolean givesWayTo(Vector3f aim) {
    this.headOnFor = this.stuckTime * 0.25f; // looks again at most this often
    final float dx = aim.x - this.feet.x;
    final float dz = aim.z - this.feet.z;
    final float len = (float) Math.sqrt(dx * dx + dz * dz);
    if (len < 1e-5f) {
      return false;
    }
    final var w = headOn(dx / len, dz / len);
    if (w == null) {
      return false;
    }
    if (this.refused == w && this.refusedFor > 0f) {
      return false; // its way out was blocked last time: the other gives way now
    }
    if (!w.givingWay && skin() == 0f && w.skin() == 0f) {
      // without bodies they pass where the walkable floor across their way is as wide as both radii
      final var m = new Vector3f((this.feet.x + w.feet.x) * 0.5f, this.feet.y, (this.feet.z + w.feet.z) * 0.5f);
      if (floorWidth(m, dx / len, dz / len) >= this.radius + w.radius + MARGIN * 0.5f) {
        return false;
      }
    }
    final NavAgent root;
    final float[] way;
    final float[] extra;
    if (w.givingWay) {
      if (w.wayRoot == this || w.wayRoot == null) {
        return false; // it gives way to this one
      }
      root = w.wayRoot;
      way = w.rootWay;
      extra = w.wayOutOf();
    } else {
      root = w;
      way = wayOf(w);
      extra = null;
    }
    final var spot = new Vector3f();
    final List<Vector3f> out = new ArrayList<>();
    final float[] arc = new float[1];
    final float cost = giveWaySearch(way, extra, spot, out, arc);
    if (Float.isNaN(cost)) {
      return false;
    }
    if (!w.givingWay && w.avoidOthers && !(w.refused == this && w.refusedFor > 0f)) {
      final float theirs = w.giveWaySearch(wayOf(this), null, new Vector3f(), new ArrayList<>(), new float[1]);
      if (!Float.isNaN(theirs)
          && (cost > theirs + GIVE_WAY_TIE || cost >= theirs - GIVE_WAY_TIE && this.order < w.order)) {
        return false; // the other gives way
      }
    }
    this.givingWay = true;
    this.givesWay++;
    this.wayRoot = root;
    this.rootWay = way;
    this.spotArc = arc[0];
    this.wayOut.clear();
    this.wayOut.addAll(out);
    this.wayOutNext = 0;
    this.givenFor = 0f;
    this.outClosest = Float.MAX_VALUE;
    this.outStalled = 0f;
    this.detour.clear();
    return true;
  }

  /**
   * The nearest agent with a destination that stands against it (within {@link #CONTACT} and a controller's skin),
   * ahead of it in the direction (wx, wz) it heads for, on its floor, and wanted to walk towards it at its last
   * update; null if none.
   */
  private NavAgent headOn(float wx, float wz) {
    final float contact = CONTACT + skin();
    this.neighbours.clear();
    this.grid.agents.near(this, this.feet.x, this.feet.z, this.radius + this.grid.agents.maxRadius() + contact,
        this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    final var mine = new Vector3f();
    final var theirs = new Vector3f();
    heading(this, mine);
    NavAgent best = null;
    float bestDistance = Float.MAX_VALUE;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled() || !a.hasDestination) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) >= floor) {
        continue;
      }
      final float ox = this.other.x - this.feet.x;
      final float oz = this.other.z - this.feet.z;
      final float d = (float) Math.sqrt(ox * ox + oz * oz);
      if (d - this.radius - a.radius > contact || ox * wx + oz * wz <= 0f
          || a.want.x * wx + a.want.z * wz > -0.3f || d >= bestDistance) {
        continue;
      }
      // their paths go opposite ways (not one walking round the other, both heading into the same passage)
      heading(a, theirs);
      if (mine.x * theirs.x + mine.z * theirs.z > -0.3f) {
        continue;
      }
      best = a;
      bestDistance = d;
    }
    return best;
  }

  /**
   * Width (in metres) of the walkable floor across the direction (ux, uz) through {@code m}: how far it reaches to
   * either side, sampled every 5 cm up to 3 m, within a step of {@code m}'s height; 0 if {@code m} is not walkable.
   */
  private float floorWidth(Vector3f m, float ux, float uz) {
    final float floorM = this.grid.floorHeight(m);
    if (Float.isNaN(floorM)) {
      return 0f;
    }
    final float tolerance = this.grid.settings().stepHeight;
    final var q = new Vector3f();
    float width = 0f;
    for (int side = -1; side <= 1; side += 2) {
      for (float d = 0.05f; d <= 3f; d += 0.05f) {
        final float floor = this.grid.floorHeight(q.set(m.x - uz * d * side, floorM, m.z + ux * d * side));
        if (Float.isNaN(floor) || Math.abs(floor - floorM) > tolerance) {
          break;
        }
        width += 0.05f;
      }
    }
    return width;
  }

  /** How far it steps back when it falls back from an agent beside it at the mouth of a passage, beyond the room. */
  private static final float FALL_BACK = 0.3f;

  /**
   * Called when it has made no progress for half of {@link #stuckTime} and does not give way to an agent met head-on:
   * true if it stands against an agent that walks the same way and has made no progress either, at a place where the
   * walkable floor ahead of them is too narrow for both (two capsules wedged side by side at the mouth of a passage
   * as wide as two of them), and this one falls back (#119). The one made later falls back, unless its fall back was
   * blocked last time. It steps back along its own path, by both radii, {@link #MARGIN}, a controller's skin and
   * {@link #FALL_BACK}, and waits there until the other agent is past, as when it gives way.
   */
  private boolean fallsBack() {
    if (skin() == 0f) {
      return false; // without a body it does not wedge
    }
    final float contact = CONTACT + skin();
    final var mine = new Vector3f();
    heading(this, mine);
    if (mine.lengthSquared() < 0.5f) {
      return false;
    }
    this.neighbours.clear();
    this.grid.agents.near(this, this.feet.x, this.feet.z, this.radius + this.grid.agents.maxRadius() + contact,
        this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    final var theirs = new Vector3f();
    NavAgent w = null;
    for (int i = 0; i < this.neighbours.size() && w == null; i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled() || !a.hasDestination || a.givingWay || a.skin() == 0f
          || a.stalled < a.stuckTime * 0.5f && a.sinceProgress < a.stuckTime * 0.5f) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) >= floor) {
        continue;
      }
      final float ox = this.other.x - this.feet.x;
      final float oz = this.other.z - this.feet.z;
      final float d = (float) Math.sqrt(ox * ox + oz * oz);
      heading(a, theirs);
      if (d - this.radius - a.radius > contact || mine.x * theirs.x + mine.z * theirs.z < 0.5f
          || Math.abs(ox * mine.x + oz * mine.z) > 0.5f * d) {
        continue; // not beside it, walking the same way
      }
      w = a;
    }
    this.neighbours.clear();
    if (w == null || this.refused == w && this.refusedFor > 0f) {
      return false;
    }
    if (this.order < w.order && w.avoidOthers && !(w.refused == this && w.refusedFor > 0f)) {
      return false; // the other falls back
    }
    // only where the floor ahead of them is too narrow for both side by side
    final float pair = this.radius + w.radius + skin();
    final var m = new Vector3f((this.feet.x + w.feet.x) * 0.5f, this.feet.y, (this.feet.z + w.feet.z) * 0.5f);
    final var probe = new Vector3f();
    boolean narrow = false;
    for (float ahead = 0f; ahead <= 1.5f + 1e-4f && !narrow; ahead += 0.25f) {
      probe.set(m.x + mine.x * ahead, m.y, m.z + mine.z * ahead);
      final float width = floorWidth(probe, mine.x, mine.z);
      narrow = width > 0f && width < pair + this.grid.settings().cellSize;
    }
    if (!narrow) {
      return false;
    }
    // the place behind it
    final float back = this.radius + w.radius + MARGIN + skin() + FALL_BACK;
    final var c = new Vector3f(this.feet.x - mine.x * back, this.feet.y, this.feet.z - mine.z * back);
    final float floorC = this.grid.floorHeight(c);
    if (Float.isNaN(floorC)) {
      return false;
    }
    c.y = floorC;
    if (!roomyAt(c) || !this.grid.walkableLine(this.feet, c) || !clearOfAgents(c)) {
      return false; // not where others crowd behind it
    }
    this.givingWay = true;
    this.givesWay++;
    this.wayRoot = w;
    this.rootWay = wayOf(w);
    this.spotArc = arcOf(c.x, c.z, this.rootWay, new float[1]);
    this.wayOut.clear();
    this.wayOut.add(c);
    this.wayOutNext = 0;
    this.givenFor = 0f;
    this.outClosest = Float.MAX_VALUE;
    this.outStalled = 0f;
    this.detour.clear();
    return true;
  }

  /** Distance along an agent's path over which {@link #heading} measures where the path goes, in metres. */
  private static final float HEADING_REACH = 2f;

  /**
   * Sets {@code out} to the unit direction (XZ) in which {@code a}'s path goes: from its feet to the point
   * {@link #HEADING_REACH} along its path's remaining waypoints (not a detour round other agents), or the path's end;
   * for an agent giving way, the direction it walks.
   */
  private static void heading(NavAgent a, Vector3f out) {
    if (a.givingWay) {
      out.set(a.want); // it walks its way out
      return;
    }
    float px = a.feet.x;
    float pz = a.feet.z;
    float left = HEADING_REACH;
    for (int k = Math.max(a.next, 0); k < a.path.size() && left > 0f; k++) {
      final var q = a.path.get(k);
      final float l = (float) Math.hypot(q.x - px, q.z - pz);
      if (l >= left) {
        px += (q.x - px) * left / l;
        pz += (q.z - pz) * left / l;
        break;
      }
      left -= l;
      px = q.x;
      pz = q.z;
    }
    out.set(px - a.feet.x, 0f, pz - a.feet.z);
    final float len = out.length();
    if (len > 1e-5f) {
      out.div(len);
    } else {
      out.set(a.want);
    }
  }

  /**
   * Looks along {@code way} (x, y, z triples: the way of the walker it gives way to), from the point nearest to it
   * onwards, for the nearest place to give way (see {@link #givesWayTo}), also clear of {@code extra} if not null.
   * Returns how far it has to walk there (along the way, then to the side), and sets {@code spot}, {@code out} (its way
   * there) and {@code arc[0]} (how far along the way it steps off); NaN if there is none.
   */
  private float giveWaySearch(float[] way, float[] extra, Vector3f spot, List<Vector3f> out, float[] arc) {
    final int n = way.length / 3;
    if (n < 2) {
      return Float.NaN;
    }
    // the point of the way nearest to it, and the way's length
    final float s0 = arcOf(this.feet.x, this.feet.z, way, new float[1]);
    float along = 0f;
    for (int i = 1; i < n; i++) {
      along += (float) Math.hypot(way[3 * i] - way[3 * i - 3], way[3 * i + 2] - way[3 * i - 1]);
    }
    final float need = this.radius + this.grid.agents.maxRadius() + MARGIN + skin();
    final float step = this.grid.settings().cellSize * 0.5f;
    final var p = new Vector3f();
    final var c = new Vector3f();
    int seg = 1;
    float segStart = 0f;
    for (float s = s0; s <= s0 + GIVE_WAY_REACH && s <= along + 1e-4f; s += step) {
      // the point s along the way, and the way's direction there
      float l = (float) Math.hypot(way[3 * seg] - way[3 * seg - 3], way[3 * seg + 2] - way[3 * seg - 1]);
      while (segStart + l < s && seg < n - 1) {
        segStart += l;
        seg++;
        l = (float) Math.hypot(way[3 * seg] - way[3 * seg - 3], way[3 * seg + 2] - way[3 * seg - 1]);
      }
      if (l < 1e-5f) {
        continue;
      }
      final float t = Math.min(1f, (s - segStart) / l);
      final float ux = (way[3 * seg] - way[3 * seg - 3]) / l;
      final float uz = (way[3 * seg + 2] - way[3 * seg - 1]) / l;
      p.set(way[3 * seg - 3] + (way[3 * seg] - way[3 * seg - 3]) * t,
          way[3 * seg - 2] + (way[3 * seg + 1] - way[3 * seg - 2]) * t,
          way[3 * seg - 1] + (way[3 * seg + 2] - way[3 * seg - 1]) * t);
      final float floorP = this.grid.floorHeight(p);
      if (Float.isNaN(floorP)) {
        continue;
      }
      p.y = floorP;
      for (float d = need; d <= need + GIVE_WAY_SIDE + 1e-4f; d += 0.1f) {
        for (int side = -1; side <= 1; side += 2) {
          c.set(p.x - uz * d * side, p.y, p.z + ux * d * side);
          final float floorC = this.grid.floorHeight(c);
          if (Float.isNaN(floorC)) {
            continue;
          }
          c.y = floorC;
          if (wayDistance3(c.x, c.z, way) < need || extra != null && wayDistance3(c.x, c.z, extra) < need
              || !roomyAt(c) || !this.grid.walkableLine(p, c) || !clearOfStanding(c)) {
            continue;
          }
          spot.set(c);
          out.clear();
          float a = 0f;
          for (int i = 1; i < n && a < s; i++) {
            a += (float) Math.hypot(way[3 * i] - way[3 * i - 3], way[3 * i + 2] - way[3 * i - 1]);
            if (a > s0 + 1e-3f && a < s) {
              out.add(new Vector3f(way[3 * i], way[3 * i + 1], way[3 * i + 2]));
            }
          }
          out.add(new Vector3f(p));
          out.add(new Vector3f(c));
          arc[0] = s;
          return s - s0 + d;
        }
      }
    }
    return Float.NaN;
  }

  /**
   * True if the floor is walkable within half a cell of {@code c} all round, within half a step of {@code c}'s height.
   * A walkable cell only promises that an agent fits at its centre: a point near its edge may be closer to a wall than
   * the agent's radius (in a slot 1.2 m wide and two cells of 0.5 m, a point 0.46 m off the middle is on a walkable
   * cell but a capsule there reaches into the wall), or to the edge of a walkway or stairs it could be pushed off.
   */
  private boolean roomyAt(Vector3f c) {
    final float h = this.grid.settings().cellSize * 0.5f;
    final float dy = this.grid.settings().stepHeight * 0.5f;
    final var q = new Vector3f();
    for (int i = -1; i <= 1; i++) {
      for (int j = -1; j <= 1; j++) {
        if (i == 0 && j == 0) {
          continue;
        }
        final float floor = this.grid.floorHeight(q.set(c.x + i * h, c.y, c.z + j * h));
        if (Float.isNaN(floor) || Math.abs(floor - c.y) > dy) {
          return false;
        }
      }
    }
    return true;
  }

  /** True if no other agent (on its floor) is within the two radii and {@link #MARGIN} of {@code c}. */
  private boolean clearOfAgents(Vector3f c) {
    this.far.clear();
    this.grid.agents.near(this, c.x, c.z, this.radius + this.grid.agents.maxRadius() + MARGIN, this.far);
    final float floor = this.grid.settings().agentHeight;
    final var q = new Vector3f();
    for (final var a : this.far) {
      if (!a.isEnabled()) {
        continue;
      }
      a.flatPosition(q);
      final float r = this.radius + a.radius + MARGIN;
      if (Math.abs(q.y - c.y) < floor && (q.x - c.x) * (q.x - c.x) + (q.z - c.z) * (q.z - c.z) < r * r) {
        this.far.clear();
        return false;
      }
    }
    this.far.clear();
    return true;
  }

  /** True if no standing agent (on its floor) is within the two radii and {@link #MARGIN} of {@code c}. */
  private boolean clearOfStanding(Vector3f c) {
    this.far.clear();
    this.grid.agents.near(this, c.x, c.z, this.radius + this.grid.agents.maxRadius() + MARGIN, this.far);
    final float floor = this.grid.settings().agentHeight;
    final var q = new Vector3f();
    for (final var a : this.far) {
      if (!a.isEnabled() || !standing(a)) {
        continue;
      }
      a.flatPosition(q);
      final float r = this.radius + a.radius + MARGIN;
      if (Math.abs(q.y - c.y) < floor && (q.x - c.x) * (q.x - c.x) + (q.z - c.z) * (q.z - c.z) < r * r) {
        this.far.clear();
        return false;
      }
    }
    this.far.clear();
    return true;
  }

  /**
   * The way {@code a} walks (x, y, z triples): from its feet along the rest of its detour, if any, then along its
   * path's remaining waypoints, up to {@link #GIVE_WAY_REACH} and {@link #GIVE_WAY_LOOK} long.
   */
  private static float[] wayOf(NavAgent a) {
    final List<Vector3f> points = new ArrayList<>();
    points.add(a.feet);
    for (int j = a.detourNext; j < a.detour.size(); j++) {
      points.add(a.detour.get(j));
    }
    final int from = a.detourNext < a.detour.size() ? Math.max(a.next, a.detourJoins) : a.next;
    for (int k = Math.max(from, 0); k < a.path.size(); k++) {
      points.add(a.path.get(k));
    }
    return toWay(points, 0, GIVE_WAY_REACH + GIVE_WAY_LOOK);
  }

  /** Its way to the place where it gives way, from its feet (x, y, z triples). */
  private float[] wayOutOf() {
    final List<Vector3f> points = new ArrayList<>();
    points.add(this.feet);
    for (int j = this.wayOutNext; j < this.wayOut.size(); j++) {
      points.add(this.wayOut.get(j));
    }
    return toWay(points, 0, Float.MAX_VALUE);
  }

  /** The points from {@code from} on as x, y, z triples, cut off where the way is {@code most} metres long. */
  private static float[] toWay(List<Vector3f> points, int from, float most) {
    final float[] way = new float[(points.size() - from) * 3];
    int n = 0;
    float len = 0f;
    for (int i = from; i < points.size(); i++) {
      final var q = points.get(i);
      if (n > 0) {
        len += (float) Math.hypot(q.x - way[3 * n - 3], q.z - way[3 * n - 1]);
      }
      way[3 * n] = q.x;
      way[3 * n + 1] = q.y;
      way[3 * n + 2] = q.z;
      n++;
      if (len >= most) {
        break;
      }
    }
    return n * 3 == way.length ? way : Arrays.copyOf(way, n * 3);
  }

  /** Distance (XZ) from (px, pz) to the polyline of x, y, z triples {@code way}. */
  private static float wayDistance3(float px, float pz, float[] way) {
    final int n = way.length / 3;
    float best = n > 0 ? (float) Math.hypot(px - way[0], pz - way[2]) : Float.MAX_VALUE;
    for (int i = 1; i < n; i++) {
      best = Math.min(best, segmentDistance(px, pz, way[3 * i - 3], way[3 * i - 1], way[3 * i], way[3 * i + 2]));
    }
    return best;
  }

  /**
   * How far along {@code way} (x, y, z triples) the point nearest to (px, pz) is, and (in {@code off[0]}) how far
   * (px, pz) is from it.
   */
  private static float arcOf(float px, float pz, float[] way, float[] off) {
    final int n = way.length / 3;
    float best = Float.MAX_VALUE;
    float arc = 0f;
    float along = 0f;
    for (int i = 1; i < n; i++) {
      final float ax = way[3 * i - 3];
      final float az = way[3 * i - 1];
      final float sx = way[3 * i] - ax;
      final float sz = way[3 * i + 2] - az;
      final float l2 = sx * sx + sz * sz;
      final float l = (float) Math.sqrt(l2);
      final float t = l2 > 0f ? Math.max(0f, Math.min(1f, ((px - ax) * sx + (pz - az) * sz) / l2)) : 0f;
      final float d = (float) Math.hypot(px - ax - sx * t, pz - az - sz * t);
      if (d < best) {
        best = d;
        arc = along + l * t;
      }
      along += l;
    }
    off[0] = best;
    return arc;
  }

  /**
   * One update of giving way: once the walker it gives way to has passed (and no other walker comes after it along
   * that way), or after {@link #GIVE_WAY_WAIT} times {@link #stuckTime}, it plans its own way again; until then it
   * walks to the place where it gives way and waits there.
   */
  private void giveWay(float dt, CharacterController body) {
    this.givenFor += dt;
    final boolean blocked = outBlocked(dt);
    if (blocked) {
      this.refused = this.wayRoot;
      this.refusedFor = GIVE_WAY_WAIT * this.stuckTime;
    }
    if (blocked || wayPassed() || this.givenFor > GIVE_WAY_WAIT * this.stuckTime) {
      this.givingWay = false;
      this.wayRoot = null;
      this.wayOut.clear();
      this.needsPath = true;
      this.cornerPlan = false;
      this.stalled = 0f;
      this.watchdog = this.stuckTime;
      this.closest = Float.MAX_VALUE;
      this.wayClosest = Float.MAX_VALUE;
      this.sinceProgress = 0f;
      this.bestDistance = Float.MAX_VALUE;
      this.waited = 0f;
      this.headOnFor = this.stuckTime;
      this.detour.clear();
      halt();
      return;
    }
    while (this.wayOutNext < this.wayOut.size() - 1 && flat(this.wayOut.get(this.wayOutNext)) <= this.waypointRadius) {
      this.wayOutNext++;
    }
    // heads straight for the furthest point of its way out in walkable sight: it backs out from where it stands
    // rather than first stepping onto the other's line (where that one stands when they are abreast)
    for (int j = this.wayOut.size() - 1; j > this.wayOutNext; j--) {
      if (this.grid.walkableLine(this.feet, this.wayOut.get(j))) {
        this.wayOutNext = j;
        break;
      }
    }
    if (this.wayOutNext >= this.wayOut.size()) {
      halt(); // there: waits
      return;
    }
    final var aim = this.wayOut.get(this.wayOutNext);
    if (this.wayOutNext == this.wayOut.size() - 1 && flat(aim) <= Math.max(this.stopDistance, 0.05f)) {
      this.wayOutNext = this.wayOut.size();
      halt();
      return;
    }
    steer(aim, aim.y, dt, body);
  }

  /**
   * True if it walks to the place where it gives way but has come no 0.1 m nearer to it for {@link #stuckTime}: its way
   * out is blocked (by the walker it gives way to or another agent), so it stops giving way to that walker (#119).
   */
  private boolean outBlocked(float dt) {
    if (this.wayOutNext >= this.wayOut.size() || this.wayOut.isEmpty()) {
      return false; // there: waits
    }
    final float d = flat(this.wayOut.get(this.wayOut.size() - 1));
    if (d < this.outClosest - 0.1f) {
      this.outClosest = d;
      this.outStalled = 0f;
      return false;
    }
    this.outStalled += dt;
    return this.outStalled >= this.stuckTime;
  }

  /**
   * True if the walker it gives way to has passed the place where it gives way (it got more than the room to pass
   * beyond it along the way it had, or it no longer walks) and no other walker comes along that way within
   * {@link #GIVE_WAY_LOOK} before that place; one that does becomes the walker it waits for.
   */
  private boolean wayPassed() {
    final float need = this.radius + this.grid.agents.maxRadius() + MARGIN + skin();
    final float[] off = new float[1];
    final var root = this.wayRoot;
    if (root != null && root.isEnabled() && root.hasDestination && !root.givingWay && root.entity() != null) {
      root.flatPosition(this.other);
      final float arc = arcOf(this.other.x, this.other.z, this.rootWay, off);
      if (arc <= this.spotArc + need && off[0] <= need + GIVE_WAY_SIDE) {
        return false;
      }
    }
    // the next walker coming along that way
    this.far.clear();
    this.grid.agents.near(this, this.feet.x, this.feet.z, GIVE_WAY_LOOK + need + GIVE_WAY_SIDE, this.far);
    final float floor = this.grid.settings().agentHeight;
    for (final var a : this.far) {
      if (a == root || !a.isEnabled() || !a.hasDestination || a.givingWay) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) >= floor) {
        continue;
      }
      final float arc = arcOf(this.other.x, this.other.z, this.rootWay, off);
      if (off[0] > need || arc > this.spotArc + need || arc < this.spotArc - GIVE_WAY_LOOK) {
        continue;
      }
      // walking along the way, not against it
      final int n = this.rootWay.length / 3;
      float along = 0f;
      for (int i = 1; i < n; i++) {
        final float sx = this.rootWay[3 * i] - this.rootWay[3 * i - 3];
        final float sz = this.rootWay[3 * i + 2] - this.rootWay[3 * i - 1];
        final float l = (float) Math.sqrt(sx * sx + sz * sz);
        if (along + l >= arc || i == n - 1) {
          if (l > 1e-5f && (a.want.x * sx + a.want.z * sz) / l > 0.5f) {
            this.far.clear();
            this.wayRoot = a;
            return false;
          }
          break;
        }
        along += l;
      }
    }
    this.far.clear();
    return true;
  }

  // ---- making room ------------------------------------------------------------------------------------------------

  /** A stuck walker asks the agents of its old group this close (gap beyond the margin, in metres) to make room. */
  private static final float ASK_REACH = 0.05f;
  /** How far past the agents it goes through the way a walker asks to be cleared reaches, in metres. */
  private static final float WAY_BEYOND = 1f;
  /**
   * Room kept beyond the two radii (and a character controller's skin) from the walker's way when stepping aside, in
   * metres: enough for the walker's next detour, which keeps some room where it can, to pass.
   */
  private static final float ROOM = 0.1f;
  /** Directions tried when stepping aside. */
  private static final int ROOM_DIRECTIONS = 16;
  /** How many agents deep making room may pass on (one asks another to make room for its own step aside). */
  private static final int ROOM_CHAIN = 2;
  /** Distances tried when stepping aside, in metres apart. */
  private static final float ROOM_STEP = 0.05f;

  /**
   * True if {@code a} may make room for this agent, which walks away from where it arrived ({@link #leftFrom}): it has
   * arrived and stands there too, avoids others and has not just failed to find room.
   */
  private boolean mayMakeRoom(NavAgent a) {
    if (!a.arrived || a.hasDestination || !a.avoidOthers || !a.isEnabled() || a.yielding || a.noRoomFor > 0f) {
      return false;
    }
    final float together = this.radius + a.radius;
    final float dx = a.destination.x - this.leftFrom.x;
    final float dz = a.destination.z - this.leftFrom.z;
    return dx * dx + dz * dz <= together * together
        && Math.abs(a.destination.y - this.leftFrom.y) < this.grid.settings().agentHeight;
  }

  /**
   * Asked by {@code walker} (the agent leaving, or another agent making room for it), whose way (x, z pairs,
   * {@code points} of them) goes through this agent: picks the nearest spot, at most the walker's diameter + 0.1 m
   * away, that is clear of that way, of every other agent and on walkable cells, and steps there (see
   * {@link #stepAside}). If there is none, but there would be if some agents of its own group made room in turn (at
   * most {@link #ROOM_CHAIN} deep), it asks them and steps there once they have. Otherwise it does not move and is not
   * asked again for a while. Returns true if it makes room.
   */
  private boolean makeRoom(NavAgent walker, float[] way, int points, int depth) {
    final float need = walker.radius + this.radius + walker.skin() + ROOM;
    final float most = 2f * walker.radius + 0.1f;
    this.neighbours.clear();
    this.grid.agents.near(this, this.feet.x, this.feet.z, most + this.radius + this.grid.agents.maxRadius(),
        this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    final int count = this.neighbours.size();
    final NavAgent[] others = new NavAgent[count];
    final float[] ox = new float[count];
    final float[] oz = new float[count];
    final float[] or = new float[count];
    final boolean[] movable = new boolean[count];
    int n = 0;
    for (int i = 0; i < count; i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled()) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) < floor) {
        others[n] = a;
        ox[n] = this.other.x;
        oz[n] = this.other.z;
        or[n] = a.radius;
        movable[n++] = depth < ROOM_CHAIN && a != walker && inMyGroup(a);
      }
    }
    final boolean onGrid = this.grid.isWalkable(this.feet);
    // first a spot it can step to now; else one that agents of its group can clear
    for (int pass = 0; pass < 2; pass++) {
      for (float d = ROOM_STEP; d <= most + 1e-4f; d += ROOM_STEP) {
        for (int k = 0; k < ROOM_DIRECTIONS; k++) {
          final double angle = Math.PI * 2.0 * k / ROOM_DIRECTIONS;
          final float cx = this.feet.x + d * (float) Math.cos(angle);
          final float cz = this.feet.z + d * (float) Math.sin(angle);
          if (wayDistance(cx, cz, way, points) < need || !roomFor(cx, cz, ox, oz, or, pass == 0 ? null : movable, n)
              || onGrid && !walkableLine(cx, cz)) {
            continue;
          }
          if (pass == 1 && !clearedBy(cx, cz, others, ox, oz, or, movable, n, depth)) {
            continue;
          }
          this.yieldTo.set(cx, this.feet.y, cz);
          this.yielding = true;
          this.yieldTime = 0f;
          this.yields++;
          return true;
        }
      }
    }
    this.noRoomFor = 3f;
    return false;
  }

  /**
   * Asks the movable agents in the way of a step from here to (cx, cz) to make room for it; true if all of them do
   * (those that already did stay where they go; the step waits for them).
   */
  private boolean clearedBy(float cx, float cz, NavAgent[] others, float[] ox, float[] oz, float[] or,
      boolean[] movable, int n, int depth) {
    final float[] step = { this.feet.x, this.feet.z, cx, cz };
    for (int i = 0; i < n; i++) {
      if (movable[i] && segmentDistance(ox[i], oz[i], this.feet.x, this.feet.z, cx, cz) < this.radius + or[i]
          && !others[i].yielding && !others[i].makeRoom(this, step, 2, depth + 1)) {
        return false;
      }
    }
    return true;
  }

  /** True if {@code a} has arrived where this agent did and may make room (see {@link #mayMakeRoom}). */
  private boolean inMyGroup(NavAgent a) {
    if (!a.arrived || a.hasDestination || !a.avoidOthers || a.yielding || a.noRoomFor > 0f) {
      return false;
    }
    final float together = this.radius + a.radius;
    final float dx = a.destination.x - this.destination.x;
    final float dz = a.destination.z - this.destination.z;
    return dx * dx + dz * dz <= together * together
        && Math.abs(a.destination.y - this.destination.y) < this.grid.settings().agentHeight;
  }

  /**
   * True if moving straight from here to (cx, cz) keeps clear of the agents at (ox, oz) with radii {@code or}, leaving
   * out those marked in {@code skip} (if not null).
   */
  private boolean roomFor(float cx, float cz, float[] ox, float[] oz, float[] or, boolean[] skip, int n) {
    for (int i = 0; i < n; i++) {
      if (skip != null && skip[i]) {
        continue;
      }
      final float r = this.radius + or[i];
      final float now = (float) Math.hypot(ox[i] - this.feet.x, oz[i] - this.feet.z);
      if ((float) Math.hypot(ox[i] - cx, oz[i] - cz) < r
          || segmentDistance(ox[i], oz[i], this.feet.x, this.feet.z, cx, cz) < Math.min(r, now)) {
        return false;
      }
    }
    return true;
  }

  /** True if the cells from here to (cx, cz) are all walkable. */
  private boolean walkableLine(float cx, float cz) {
    final int samples = (int) Math.ceil(Math.hypot(cx - this.feet.x, cz - this.feet.z) / ROOM_STEP);
    for (int k = 1; k <= samples; k++) {
      final float t = (float) k / samples;
      if (!this.grid.isWalkable(this.probe.set(this.feet.x + (cx - this.feet.x) * t, this.feet.y,
          this.feet.z + (cz - this.feet.z) * t))) {
        return false;
      }
    }
    return true;
  }

  /**
   * One step of making room: towards {@link #yieldTo} at most at {@link #speed}, never closer to an agent it would
   * overlap nor off the walkable cells (it waits while blocked). It stays arrived and plans nothing; it stops there or
   * after 2 s.
   */
  private void stepAside(float dt, CharacterController body) {
    this.yieldTime += dt;
    final float dx = this.yieldTo.x - this.feet.x;
    final float dz = this.yieldTo.z - this.feet.z;
    final float len = (float) Math.sqrt(dx * dx + dz * dz);
    if (len < 0.01f || this.yieldTime > 2f || dt <= 0f) {
      this.yielding = false;
      halt();
      return;
    }
    final float stepLen = Math.min(len, this.speed * dt);
    final float sx = dx / len * stepLen;
    final float sz = dz / len * stepLen;
    if (!safeAside(sx, sz)) {
      halt(); // wait for those making room for it (it gives up after 2 s)
      return;
    }
    this.velocity.set(sx / dt, 0f, sz / dt);
    if (body != null && body.isEnabled()) {
      body.walk(this.velocity);
      return;
    }
    final var t = entity().transform();
    t.position().add(sx, 0f, sz);
    this.feet.add(sx, 0f, sz);
    final float floor = this.grid.floorHeight(this.feet);
    if (!Float.isNaN(floor)) {
      t.position().y += floor - this.feet.y;
    }
  }

  /** True if moving the feet by (dx, dz) brings it no closer to an agent it would overlap and keeps it walkable. */
  private boolean safeAside(float dx, float dz) {
    this.neighbours.clear();
    this.grid.agents.near(this, this.feet.x, this.feet.z, this.radius + this.grid.agents.maxRadius() + 0.5f,
        this.neighbours);
    final float nx = this.feet.x + dx;
    final float nz = this.feet.z + dz;
    final float floor = this.grid.settings().agentHeight;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.isEnabled()) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) >= floor) {
        continue;
      }
      final float r = this.radius + a.radius;
      final float after = (this.other.x - nx) * (this.other.x - nx) + (this.other.z - nz) * (this.other.z - nz);
      final float before = (this.other.x - this.feet.x) * (this.other.x - this.feet.x)
          + (this.other.z - this.feet.z) * (this.other.z - this.feet.z);
      if (after < r * r && after <= before) {
        return false;
      }
    }
    return !this.grid.isWalkable(this.feet) || this.grid.isWalkable(this.probe.set(nx, this.feet.y, nz));
  }

  /** Distance from (px, pz) to the segment from (ax, az) to (bx, bz). */
  private static float segmentDistance(float px, float pz, float ax, float az, float bx, float bz) {
    final float dx = bx - ax;
    final float dz = bz - az;
    final float len2 = dx * dx + dz * dz;
    final float t = len2 > 0f ? Math.max(0f, Math.min(1f, ((px - ax) * dx + (pz - az) * dz) / len2)) : 0f;
    return (float) Math.hypot(px - ax - dx * t, pz - az - dz * t);
  }

  /** Distance from (px, pz) to the polyline through the {@code points} x, z pairs of {@code way}. */
  private static float wayDistance(float px, float pz, float[] way, int points) {
    float best = points > 0 ? (float) Math.hypot(px - way[0], pz - way[1]) : Float.MAX_VALUE;
    for (int i = 1; i < points; i++) {
      best = Math.min(best, segmentDistance(px, pz, way[2 * i - 2], way[2 * i - 1], way[2 * i], way[2 * i + 1]));
    }
    return best;
  }

  /**
   * The point of {@link #detour} to head for now, skipping ahead to the farthest one in clear sight; {@code target}
   * (and the detour is over) once that is in clear sight or the detour's end is reached.
   */
  private Vector3f followDetour(Vector3f target) {
    final var planner = this.detourPlanner;
    for (int j = this.detour.size() - 1; j > this.detourNext; j--) {
      if (planner.clear(this.feet, this.detour.get(j), -Detour.PREFER)) {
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
      if (this.detourJoins > this.next) {
        // back on the path where the detour rejoined it: on to the waypoint after that point
        this.next = this.detourJoins;
        return this.path.get(this.next);
      }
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
    final boolean onGrid = this.grid.isWalkable(this.feet);
    if (n == 0 && (!onGrid || onFloors(this.feet.x + this.move.x * time, this.feet.z + this.move.z * time))) {
      return; // nobody near and the step stays on the walkable cells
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
      if (finalLeg && gatheredAtMine(a) || !this.detour.isEmpty() && standing(a)) {
        // walk up to those gathered at the goal (next to one it has arrived); on a detour, which already goes round
        // (or through, if they make room) those standing, look out only for those that move; safe() keeps it off all
        continue;
      }
      final float dx = this.nearX[i] - this.feet.x;
      final float dz = this.nearZ[i] - this.feet.z;
      // relative velocity: an agent that avoids too takes half the effort (reciprocal velocity obstacles)
      final boolean shares = a.avoidOthers && a.hasDestination;
      final float wx = shares ? 2f * vx - this.velocity.x - a.velocity.x : vx - a.velocity.x;
      final float wz = shares ? 2f * vz - this.velocity.z - a.velocity.z : vz - a.velocity.z;
      final float d2 = dx * dx + dz * dz;
      final float touch = this.radius + a.radius - squeeze(a);
      final float margin = squeeze(a) != 0f ? 0f : MARGIN;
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
    return !onGrid || onFloors(nx, nz);
  }

  /**
   * True if the feet at (x, z) stay on the walkable cells: on a floor within a step of the feet, or on a stair. A stair
   * step is a floor of the cell next to the feet's that is within a step of the floor of the waypoint it heads for
   * (the feet within two steps of that floor) and within a step of the floor of the feet's own cell or of a third
   * cell, next to both, whose floor is within a step of the feet. A diagonal link of the grid may pass by a cell up to
   * a step above one of its ends (so up to two steps above the other), and a capsule may hang on the edge of a higher
   * step: an agent pushed there, as a character controller walking down stairs is, may still step down onto its way
   * where the grid's links lead down too, at most two steps. A ledge with no step beside it, such as the open side of
   * a walkway, is never stepped off (#67, QA on PR #81).
   */
  private boolean onFloors(float x, float z) {
    if (this.grid.isWalkable(this.probe.set(x, this.feet.y, z))) {
      return true;
    }
    final float leg = this.legFloor;
    final float step = this.grid.settings().stepHeight;
    if (Float.isNaN(leg) || Math.abs(this.feet.y - leg) > 2f * step) {
      return false;
    }
    final float to = this.grid.floorHeight(this.probe.set(x, leg, z));
    if (Float.isNaN(to)) {
      return false;
    }
    // the cell the feet stand on (its centre) and where (x, z) lies from it, in cells
    final var centre = this.grid.nearestWalkable(this.probe.set(this.feet), Float.NaN);
    if (centre == null) {
      return false;
    }
    final float cs = this.grid.settings().cellSize;
    final int di = (int) Math.floor((x - centre.x) / cs + 0.5f);
    final int dj = (int) Math.floor((z - centre.z) / cs + 0.5f);
    if (Math.abs(di) > 1 || Math.abs(dj) > 1 || di == 0 && dj == 0) {
      return false;
    }
    // the floor of the feet's cell (a capsule may hang above it, on the edge of a higher step) or of a cell next to
    // both, within a step of the feet, that is a step from that floor: the stair the grid's links follow
    for (int ai = -1; ai <= 1; ai++) {
      for (int aj = -1; aj <= 1; aj++) {
        if (ai == di && aj == dj || Math.abs(ai - di) > 1 || Math.abs(aj - dj) > 1) {
          continue;
        }
        final float via = this.grid.floorHeight(this.probe.set(centre.x + ai * cs, this.feet.y, centre.z + aj * cs));
        if (!Float.isNaN(via) && Math.abs(via - to) <= step) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * How far it may come inside the two radii of {@code a}: {@link #squeeze} while it follows a detour and {@code a}
   * stands still (to fit through a gap the detour found; less than nothing for a character controller, which keeps
   * its capsule off the other's), else 0.
   */
  private float squeeze(NavAgent a) {
    return !this.detour.isEmpty() && standing(a) ? this.squeeze : 0f;
  }

  /** Room a character controller on the entity keeps between its capsule and others (its skins and a bit); else 0. */
  private float skin() {
    final var body = entity().findOrNull(CharacterController.class);
    return body != null && body.isEnabled() ? 2f * body.skinWidth + 0.01f : 0f;
  }

  /** True if {@code a} stands still (it has no velocity). */
  private static boolean standing(NavAgent a) {
    return a.velocity.x == 0f && a.velocity.z == 0f;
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
        if (this.reachableOnly) {
          this.probe.set(this.other.x, this.feet.y, this.other.z);
          if (!this.grid.walkableLine(this.feet, this.probe)) {
            continue;
          }
        }
        return true;
      }
    }
    return false;
  }

  /**
   * True if it is stuck next to its group and joins it where it stands (#72, #78). Only once it has got neither closer
   * to its destination nor along its way for {@link #stuckTime} (the watchdog's time, see {@link #update}), and only
   * on the floor it stands on:
   * <ul>
   * <li>before its last leg: an agent that has arrived at its destination stands within the two radii and
   * {@link #waypointRadius} of the waypoint it heads for (the group stands on it), it can walk straight to that
   * waypoint (from which its path leads on to the end), and it stands within {@link #stopDistance} of the edge of an
   * agent that has arrived at its destination, stands nearer the path's end and that it can walk straight to;</li>
   * <li>on its last leg: it can walk straight to the path's end and stands within {@link #stopDistance} of the edge of
   * an agent that has arrived at its destination, also one further from the end than itself (the group stands round
   * it), or its spot is shut in by agents that arrived at spots packed round it (see {@link #shutOutOfSpot}).</li>
   * </ul>
   * An agent that still gets along its way, or whose waypoint is free, walks on: a group arriving in single file round
   * a wall end does not stop as a queue down the path. Never next to an agent across a wall or on another floor.
   */
  private boolean joinsGroup(Vector3f target) {
    if (this.stalled < this.stuckTime) {
      return false;
    }
    final var end = this.path.get(this.path.size() - 1);
    if (this.next == this.path.size() - 1) {
      return (nextToArrived(target, Float.MAX_VALUE) || shutOutOfSpot(target))
          && this.grid.walkableLine(this.feet, target);
    }
    if (!waypointTaken(target) || !this.grid.walkableLine(this.feet, target)) {
      return false;
    }
    this.reachableOnly = true;
    final boolean joins = nextToArrived(end, flat(end));
    this.reachableOnly = false;
    return joins;
  }

  /**
   * True if it is shut out of its spot by agents that arrived at spots packed round it (#84). It stands within
   * {@link #stopDistance} of the edge of an agent that has arrived at a spot packed next to its own (see
   * {@link #packedReach}), on its floor, that it can walk straight to, and (see {@link #spotState}):
   * <ul>
   * <li>the agents that arrived round its destination leave it no room there, and it stands within
   * {@link #takenReach} of it; or</li>
   * <li>they leave no gap it fits through, that agent stands nearer {@code goal} (the path's end) than itself, and it
   * stands within {@link #shutInReach} of its destination; or</li>
   * <li>as the last, but there is a way in and it has been stuck for {@link #SHUT_OUT_WAIT} times {@link #stuckTime}:
   * agents round their spots that block each other's way in.</li>
   * </ul>
   * Spots 0.8 m apart leave gaps of 0.2 m between capsules of 0.3 m radius: one whose neighbours all arrived first
   * could never get in and planned again for ever.
   */
  private boolean shutOutOfSpot(Vector3f goal) {
    final float distance = flat(goal);
    final float left = (float) Math.hypot(this.destination.x - this.feet.x, this.destination.z - this.feet.z);
    if (left > shutInReach()) {
      return false;
    }
    this.neighbours.clear();
    final float reach = this.radius + this.stopDistance
        + Math.max(this.grid.settings().agentRadius * 2f, this.grid.agents.maxRadius());
    this.grid.agents.near(this, this.feet.x, this.feet.z, reach, this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    boolean nextTo = false;
    boolean nearer = false;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.arrived || a.hasDestination || !a.isEnabled()) {
        continue;
      }
      final float together = this.radius + a.radius;
      final float packed = packedReach(a.radius);
      final float sx = a.destination.x - this.destination.x;
      final float sz = a.destination.z - this.destination.z;
      if (sx * sx + sz * sz >= packed * packed || Math.abs(a.destination.y - this.destination.y) >= floor) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - this.feet.y) >= floor) {
        continue;
      }
      final float reachTo = together + this.stopDistance;
      final float ox = this.other.x - this.feet.x;
      final float oz = this.other.z - this.feet.z;
      final float gx = this.other.x - goal.x;
      final float gz = this.other.z - goal.z;
      if (ox * ox + oz * oz <= reachTo * reachTo
          && this.grid.walkableLine(this.feet, this.probe.set(this.other.x, this.feet.y, this.other.z))) {
        nextTo = true;
        nearer |= gx * gx + gz * gz < distance * distance;
      }
    }
    if (!nextTo) {
      return false;
    }
    final int state = spotState(goal.y);
    // a way in, but still stuck there after a while: agents round their spots that block each other (one stands on
    // another's way in, that one on the first's), none of which could arrive (QA round 1 on PR #117: corridor)
    return state == SPOT_TAKEN && left <= takenReach() || state == SPOT_SHUT_IN && nearer
        || nearer && this.stalled >= SHUT_OUT_WAIT * this.stuckTime;
  }

  /**
   * How far from its spot (in metres) an agent may join the agents that took it (see {@link #shutOutOfSpot} and
   * {@link #SPOT_TAKEN}): its diameter and twice {@link #stopDistance} (1.0 m with the default sizes).
   */
  private float takenReach() {
    return this.radius * 2f + 2f * Math.max(this.stopDistance, 0f);
  }

  /**
   * How far from its spot (in metres) an agent may join the agents that shut it in (see {@link #shutOutOfSpot} and
   * {@link #SPOT_SHUT_IN}): two diameters (its and the largest agent's) and {@link #stopDistance} (1.4 m with the
   * default sizes). Outside a ring of agents standing on the spots packed 0.8 m round its own it gets no nearer than
   * about 1.3 m (between a neighbour and the one next to it) to 1.4 m (behind a neighbour).
   */
  private float shutInReach() {
    return 2f * (this.radius + Math.max(this.radius, this.grid.agents.maxRadius())) + Math.max(this.stopDistance, 0f);
  }

  /**
   * Whether agents that arrived stand round its destination (on the floor at height {@code floorY}) so that it cannot
   * get within {@link #stopDistance} of it (#84): {@link #SPOT_TAKEN} if no point within {@link #stopDistance} of it is
   * clear of them (their radii, its own, a character controller's skin and half of {@link #MARGIN}),
   * {@link #SPOT_SHUT_IN} if they stand so close together round it that it cannot get there between any two of them,
   * else {@link #SPOT_OPEN}. Only agents standing within two diameters (its and theirs) and {@link #stopDistance} of the
   * destination count: further out it has room to go round them. Between two such agents next to each other round the
   * destination there is a way in if they are more than half a turn apart (seen from the destination), or if the gap
   * between their edges is wider than its diameter and {@link #PASS}; and the grid must be walkable from the
   * destination out through that gap (else a wall closes it).
   */
  private int spotState(float floorY) {
    final float sx = this.destination.x;
    final float sz = this.destination.z;
    if (!Float.isFinite(sx) || !Float.isFinite(sz)) {
      return SPOT_OPEN;
    }
    final float maxRadius = Math.max(this.grid.agents.maxRadius(), this.radius);
    final float stop = Math.max(this.stopDistance, 0f);
    final float ring = 2f * (this.radius + maxRadius) + stop;
    this.neighbours.clear();
    this.grid.agents.near(this, sx, sz, ring, this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    int n = 0;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!a.arrived || a.hasDestination || !a.isEnabled()) {
        continue;
      }
      a.flatPosition(this.other);
      final float dx = this.other.x - sx;
      final float dz = this.other.z - sz;
      final float within = 2f * (this.radius + a.radius) + stop;
      if (Math.abs(this.other.y - floorY) >= floor || dx * dx + dz * dz >= within * within) {
        continue;
      }
      if (n == this.ringAngle.length) {
        this.ringAngle = Arrays.copyOf(this.ringAngle, n * 2);
        this.ringRadius = Arrays.copyOf(this.ringRadius, n * 2);
        this.ringX = Arrays.copyOf(this.ringX, n * 2);
        this.ringZ = Arrays.copyOf(this.ringZ, n * 2);
      }
      // sorted by the angle round the destination as it goes (insertion sort: a handful of agents)
      final float angle = (float) Math.atan2(dz, dx);
      int k = n++;
      while (k > 0 && this.ringAngle[k - 1] > angle) {
        this.ringAngle[k] = this.ringAngle[k - 1];
        this.ringRadius[k] = this.ringRadius[k - 1];
        this.ringX[k] = this.ringX[k - 1];
        this.ringZ[k] = this.ringZ[k - 1];
        k--;
      }
      this.ringAngle[k] = angle;
      this.ringRadius[k] = a.radius;
      this.ringX[k] = this.other.x;
      this.ringZ[k] = this.other.z;
    }
    if (n == 0) {
      return SPOT_OPEN;
    }
    // taken: no point within stopDistance of the destination (its centre or round it) is clear of them all
    final float skin = skin();
    boolean room = false;
    for (int q = -1; q < ROOM_DIRECTIONS && !room; q++) {
      final double towards = Math.PI * 2.0 * q / ROOM_DIRECTIONS;
      final float px = q < 0 ? sx : sx + (float) Math.cos(towards) * stop;
      final float pz = q < 0 ? sz : sz + (float) Math.sin(towards) * stop;
      room = true;
      for (int i = 0; i < n && room; i++) {
        final float clear = this.radius + this.ringRadius[i] + skin + MARGIN * 0.5f;
        final float dx = this.ringX[i] - px;
        final float dz = this.ringZ[i] - pz;
        room = dx * dx + dz * dz >= clear * clear;
      }
    }
    if (!room) {
      return SPOT_TAKEN;
    }
    if (n < 2) {
      return SPOT_OPEN;
    }
    final float pass = this.radius * 2f + PASS;
    for (int i = 0; i < n; i++) {
      final int j = (i + 1) % n;
      float gap = this.ringAngle[j] - this.ringAngle[i];
      if (j == 0) {
        gap += (float) (Math.PI * 2.0);
      }
      final float apart = (float) Math.hypot(this.ringX[j] - this.ringX[i], this.ringZ[j] - this.ringZ[i]);
      if (gap < Math.PI && apart - this.ringRadius[i] - this.ringRadius[j] < pass) {
        continue; // too narrow to pass between them
      }
      for (int q = 1; q <= 3; q++) {
        final double towards = this.ringAngle[i] + gap * q * 0.25;
        this.probe.set(sx + (float) Math.cos(towards) * ring, floorY, sz + (float) Math.sin(towards) * ring);
        this.other.set(sx, floorY, sz);
        if (this.grid.walkableLine(this.other, this.probe)) {
          return SPOT_OPEN; // a way in from there
        }
      }
    }
    return SPOT_SHUT_IN;
  }

  /**
   * True if an agent that has arrived at (about) this one's destination stands within the two radii and
   * {@link #waypointRadius} of {@code waypoint}, on its floor: it cannot get to it, or only by pushing past that agent.
   */
  private boolean waypointTaken(Vector3f waypoint) {
    this.neighbours.clear();
    final float wr = Math.max(this.waypointRadius, 0f);
    this.grid.agents.near(this, waypoint.x, waypoint.z, this.radius + this.grid.agents.maxRadius() + wr,
        this.neighbours);
    final float floor = this.grid.settings().agentHeight;
    for (int i = 0; i < this.neighbours.size(); i++) {
      final var a = this.neighbours.get(i);
      if (!gatheredAtMine(a)) {
        continue;
      }
      a.flatPosition(this.other);
      if (Math.abs(this.other.y - waypoint.y) >= floor) {
        continue;
      }
      final float reach = this.radius + a.radius + wr;
      final float dx = this.other.x - waypoint.x;
      final float dz = this.other.z - waypoint.z;
      if (dx * dx + dz * dz <= reach * reach) {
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
    this.want.zero();
    final var body = entity().findOrNull(CharacterController.class);
    if (body != null) {
      body.walk(0f, 0f);
    }
  }

  /** True if it stands within {@link #stopDistance} of the destination, on the floor of {@code end} (the path's end). */
  private boolean atDestination(Vector3f end) {
    return flat(this.destination) <= this.stopDistance
        && Math.abs(this.feet.y - end.y) < this.grid.settings().agentHeight;
  }

  private float flat(Vector3f p) {
    return (float) Math.hypot(p.x - this.feet.x, p.z - this.feet.z);
  }
}
