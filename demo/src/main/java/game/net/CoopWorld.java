package game.net;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector3f;

import engine.core.Engine;
import engine.ecs.Entity;
import engine.net.replication.CharacterMotor;
import engine.net.replication.NetworkIdentity;
import engine.net.replication.Replication;
import engine.net.replication.Spawner;
import engine.physics.BoxCollider;
import engine.physics.CapsuleCollider;
import engine.physics.CharacterController;
import engine.render.Light;
import engine.render.Material;
import engine.render.MeshFactory;
import engine.render.MeshRenderer;

/**
 * What the host and every client of the co-op example build the same way: the static arena (scenery, not replicated)
 * and the spawners for the two replicated entity types, {@value #PLAYER} and {@value #BELL}.
 *
 * <p>
 * The rule for spawners: register the same types on the host and on every client, and build the same entity on both
 * sides. The replication adds the returned root to the scene, places it and gives it a {@link NetworkIdentity}; it
 * sends only the root's position, rotation and {@link engine.net.replication.NetState} components. Children (here the
 * meshes) belong to the game: the spawner adds them to the scene itself, and {@link #removeOrphans()} takes them away
 * again once the replication has removed their root (a player left, or the host despawned it).
 */
public final class CoopWorld {
  /** Spawn type of a player: one per connected client, plus the host's own. */
  public static final String PLAYER = "player";
  /** Spawn type of the bell, the shared score. */
  public static final String BELL = "bell";
  /** Height of a player's centre when its feet are on the floor (the capsule reaches 0.9 m below its centre). */
  static final float STANDING = 0.95f;

  private record Parts(Entity root, List<Entity> children) {
  }

  private final Engine engine;
  private final List<Parts> parts = new ArrayList<>();

  public CoopWorld(Engine engine) {
    this.engine = engine;
  }

  /** The floor, four walls and a sun: the same on every machine, so nothing about them is sent. */
  public void buildScenery() {
    final var res = this.engine.resources();
    final var scene = this.engine.scene();
    final var sun = new Entity("sun");
    sun.transform().setEulerDegrees(-55f, -30f, 0f);
    sun.add(new Light()).shadowDistance = 40f;
    scene.add(sun);

    final var floor = new Entity("floor"); // top at y = 0
    floor.transform().position().set(0f, -0.5f, 0f);
    floor.add(new BoxCollider(12f, 0.5f, 12f));
    scene.add(floor);
    final var floorLook = new Entity("floor-look");
    floorLook.transform().setEulerDegrees(-90f, 0f, 0f);
    floorLook.add(new MeshRenderer(res.mesh(MeshFactory.quad(24f, 24f, 12f, 12f)),
        new Material().color(0.42f, 0.5f, 0.45f, 1f))).setStaticGeometry(true);
    scene.add(floorLook);

    final var wallMesh = res.mesh(MeshFactory.cube(1f));
    final var wallMaterial = new Material().color(0.6f, 0.58f, 0.55f, 1f);
    for (int i = 0; i < 4; i++) { // keeps the players on the floor
      final boolean alongX = i < 2;
      final float side = i % 2 == 0 ? -12.25f : 12.25f;
      final var wall = new Entity("wall " + i);
      wall.transform().position().set(alongX ? 0f : side, 0.5f, alongX ? side : 0f);
      wall.transform().scale().set(alongX ? 25f : 0.5f, 1f, alongX ? 0.5f : 25f);
      wall.add(alongX ? new BoxCollider(12.5f, 0.5f, 0.25f) : new BoxCollider(0.25f, 0.5f, 12.5f));
      wall.add(new MeshRenderer(wallMesh, wallMaterial)).setStaticGeometry(true);
      scene.add(wall);
    }
  }

  /** Registers the example's spawners; call it on the host's and on every client's replication. */
  public void registerSpawners(Replication replication) {
    replication.registerSpawner(PLAYER, this::spawnPlayer);
    replication.registerSpawner(BELL, this::spawnBell);
  }

  /**
   * A walking player. A {@link CapsuleCollider}, a {@link CharacterController} and a {@link CharacterMotor} are all
   * client-side prediction needs: the owner's client moves it at once from its own input, the host moves it from the
   * commands it receives, and everybody else sees a copy that follows the host.
   */
  private Entity spawnPlayer(Spawner.Context ctx) {
    final var root = new Entity("player " + ctx.owner());
    root.add(new CapsuleCollider(0.3f, 0.6f));
    root.add(new CharacterController());
    final var motor = root.add(new CharacterMotor());

    final var res = this.engine.resources();
    // everything drawn hangs from an unscaled "visual" child: after a correction from the host, the motor slides it
    // back into place over a few steps instead of letting the player jump
    final var visual = part(root, root, "visual");
    motor.visual = visual;
    final var body = part(root, visual, "body");
    body.transform().scale().set(0.6f, 1.8f, 0.6f);
    body.add(new MeshRenderer(res.mesh("coop:sphere", MeshFactory.sphere(0.5f, 20, 12)), colour(ctx.owner())));
    // the head turns up and down with the command's pitch (also on other players' copies: pitch is sent as state)
    final var head = part(root, visual, "head");
    head.transform().position().set(0f, 0.7f, 0f); // eyes 1.6 m above the feet
    motor.head = head;
    final var visor = part(root, head, "visor"); // shows where the player looks
    visor.transform().position().set(0f, 0f, -0.3f);
    visor.transform().scale().set(0.35f, 0.1f, 0.12f);
    visor.add(new MeshRenderer(res.mesh("coop:cube", MeshFactory.cube(1f)), new Material().color(0.1f, 0.1f, 0.1f,
        1f)));
    return root;
  }

  /** The bell: a solid pillar with the {@link Bell} score on it. */
  private Entity spawnBell(Spawner.Context ctx) {
    final var root = new Entity("bell");
    root.add(new BoxCollider(0.3f, 0.6f, 0.3f));
    root.add(new Bell());
    final var res = this.engine.resources();
    final var pillar = part(root, root, "bell-pillar");
    pillar.transform().scale().set(0.6f, 1.2f, 0.6f);
    pillar.add(new MeshRenderer(res.mesh("coop:cube", MeshFactory.cube(1f)), new Material().color(0.3f, 0.3f, 0.35f,
        1f)));
    final var top = part(root, root, "bell-top");
    top.transform().position().set(0f, 0.85f, 0f);
    top.transform().scale().set(0.5f, 0.5f, 0.5f);
    top.add(new MeshRenderer(res.mesh("coop:sphere", MeshFactory.sphere(0.5f, 20, 12)), new Material()
        .color(0.95f, 0.75f, 0.2f, 1f).pbr(1f, 0.3f)));
    return root;
  }

  /** A child entity of {@code parent}, in the scene, removed with {@code root}. */
  private Entity part(Entity root, Entity parent, String name) {
    final var child = new Entity(root.name() + " " + name);
    child.transform().setParent(parent.transform());
    this.engine.scene().add(child);
    for (Parts p : this.parts) {
      if (p.root() == root) {
        p.children().add(child);
        return child;
      }
    }
    final List<Entity> children = new ArrayList<>();
    children.add(child);
    this.parts.add(new Parts(root, children));
    return child;
  }

  /** Removes the children of roots the replication took out of the scene. Call it every step. */
  public void removeOrphans() {
    final var scene = this.engine.scene();
    this.parts.removeIf(p -> {
      if (scene.contains(p.root())) {
        return false;
      }
      for (Entity child : p.children()) {
        child.transform().setParent(null);
        scene.remove(child);
      }
      return true;
    });
  }

  /** Where player number {@code slot} (0 is the host's) appears: in a row in front of the bell. */
  static Vector3f spawnPoint(int slot) {
    final int column = slot % 8;
    final float x = (column % 2 == 0 ? -1.5f : 1.5f) * (1 + column / 2);
    return new Vector3f(x, STANDING, 2.5f + 2f * (slot / 8 % 4));
  }

  /** A colour per owner, so the players can tell each other apart (the host is orange). */
  static Material colour(int owner) {
    if (owner == NetworkIdentity.HOST) {
      return new Material().color(0.95f, 0.55f, 0.15f, 1f);
    }
    final float hue = (owner * 0.618034f + 0.3f) % 1f;
    final float[] rgb = new float[3];
    for (int i = 0; i < 3; i++) { // a simple hue wheel, slightly pale
      final float k = (hue * 6f + (i == 0 ? 5f : i == 1 ? 3f : 1f)) % 6f;
      rgb[i] = 0.9f - 0.75f * Math.clamp(Math.min(k, 4f - k), 0f, 1f);
    }
    return new Material().color(rgb[0], rgb[1], rgb[2], 1f);
  }

  /** A readable name for an owner. */
  public static String playerName(int owner) {
    return owner == NetworkIdentity.HOST ? "the host" : "player " + (owner + 1);
  }
}
