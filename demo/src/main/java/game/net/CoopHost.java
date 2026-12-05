package game.net;

import java.util.function.Consumer;

import org.joml.Vector3f;

import engine.core.Engine;
import engine.ecs.Entity;
import engine.net.BitWriter;
import engine.net.Connection;
import engine.net.DisconnectReason;
import engine.net.NetListener;
import engine.net.NetServer;
import engine.net.replication.CharacterMotor;
import engine.net.replication.CommandSource;
import engine.net.replication.NetworkIdentity;
import engine.net.replication.ServerReplication;

/**
 * The host's side of the co-op example. The host owns the game: it spawns every player and the bell, runs every
 * player's movement from the commands the clients send, decides when the bell rings, and tells the clients.
 *
 * <ol>
 * <li>A {@link ServerReplication} wraps the {@link NetServer} and is added as a step hook (instead of the server).</li>
 * <li>Both spawn types are registered ({@link CoopWorld#registerSpawners}), the same as on every client.</li>
 * <li>The host's own player is spawned with owner {@link NetworkIdentity#HOST} and driven by the local input
 * ({@link ServerReplication#setLocalPlayer}).</li>
 * <li>Each client that connects gets a player owned by it ({@code spawn(type, position, rotation, owner, data)}):
 * that client predicts it; when the client leaves, the replication despawns it.</li>
 * <li>The bell's score is a {@link Bell} ({@link engine.net.replication.NetState}); a ring is announced with the
 * {@value #RANG} RPC.</li>
 * </ol>
 */
public final class CoopHost {
  /** The RPC the host sends to every client when the bell rings; its argument is the ringer's owner id. */
  public static final String RANG = "rang";

  private final ServerReplication replication;
  private final Entity player;
  private final Entity bell;
  private final Consumer<String> announce;
  private int nextSlot = 1; // slot 0 is the host's own player

  /**
   * Starts hosting on {@code server}.
   *
   * @param engine   the host's engine (started)
   * @param server   a server on a bound transport (UDP in the game, a {@code LoopbackNetwork} in tests)
   * @param world    the example's scenery and spawners
   * @param input    what drives the host's own player
   * @param announce shows a line of text to the host's player
   */
  public CoopHost(Engine engine, NetServer server, CoopWorld world, CommandSource input, Consumer<String> announce) {
    this.announce = announce;
    this.replication = new ServerReplication(engine, server);
    world.registerSpawners(this.replication);
    this.replication.setListener(new NetListener() {
      @Override
      public void connected(Connection connection) {
        // the client's player: owned by it, so that client predicts it and its commands drive it here
        CoopHost.this.replication.spawn(CoopWorld.PLAYER, CoopWorld.spawnPoint(CoopHost.this.nextSlot++),
            connection.id());
        announce.accept(CoopWorld.playerName(connection.id()) + " joined");
      }

      @Override
      public void disconnected(Connection connection, DisconnectReason reason, String message) {
        // nothing to clean up: the replication despawns the entities the client owned (setDespawnOwnedOnDisconnect)
        announce.accept(CoopWorld.playerName(connection.id()) + " left (" + reason + ")");
      }
    });
    engine.addStepHook(this.replication);

    this.bell = this.replication.spawn(CoopWorld.BELL, new Vector3f(0f, 0.6f, 0f));
    this.player = this.replication.spawn(CoopWorld.PLAYER, CoopWorld.spawnPoint(0)); // owner: the host
    this.replication.setLocalPlayer(this.player, input);
  }

  /**
   * Game logic, every step after the systems: whoever pressed the ring button near the bell rings it. The host reads
   * every player's buttons from its {@link CharacterMotor}, its own and the clients' alike, because the clients'
   * commands arrive here and drive their players on the host.
   */
  public void update() {
    final var bellAt = this.bell.transform().position();
    for (Entity e : this.replication.entities()) {
      final var motor = e.findOrNull(CharacterMotor.class);
      if (motor != null && motor.pressed(CoopGame.RING)
          && e.transform().position().distance(bellAt) <= Bell.RANGE) {
        this.bell.get(Bell.class).ring(); // NetState: the new count reaches every client with the next snapshot
        final int owner = e.get(NetworkIdentity.class).owner();
        // an RPC about the bell entity, to every client, reliable and in order with spawns
        this.replication.rpc(this.bell, RANG, new BitWriter().writeInt(owner));
        this.announce.accept(CoopWorld.playerName(owner) + " rang the bell");
      }
    }
  }

  /** The replication, for its settings (bandwidth, relevance) and tests. */
  public ServerReplication replication() {
    return this.replication;
  }

  /** The host's own player. */
  public Entity player() {
    return this.player;
  }

  /** The bell (the host's entity). */
  public Entity bell() {
    return this.bell;
  }

  /** Players in the game, the host's included. */
  public int players() {
    return (int) this.replication.entities().stream()
        .filter(e -> CoopWorld.PLAYER.equals(e.get(NetworkIdentity.class).type())).count();
  }

  /** The port or address the host listens on. */
  public String address() {
    return String.valueOf(this.replication.server().address());
  }

  /** Disconnects every client and closes the socket. */
  public void close() {
    this.replication.server().close();
  }
}
