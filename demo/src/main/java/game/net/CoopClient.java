package game.net;

import java.util.function.Consumer;

import engine.core.Engine;
import engine.ecs.Entity;
import engine.net.Connection;
import engine.net.DisconnectReason;
import engine.net.NetClient;
import engine.net.NetListener;
import engine.net.replication.ClientReplication;
import engine.net.replication.CommandSource;
import engine.net.replication.NetworkIdentity;

/**
 * A joining player's side of the co-op example. The client owns nothing but its input: the host spawns everything,
 * and the client shows it.
 *
 * <ol>
 * <li>A {@link ClientReplication} wraps the {@link NetClient} and is added as a step hook (instead of the client).</li>
 * <li>The same spawners as on the host ({@link CoopWorld#registerSpawners}): what the host spawns appears here.</li>
 * <li>A command source ({@link ClientReplication#setCommandSource}): every step the client samples the input, moves its
 * own player at once (prediction) and sends the command to the host, which moves the real player with it.</li>
 * <li>{@link ClientReplication#onRpc} handles the host's {@value CoopHost#RANG} call.</li>
 * </ol>
 */
public final class CoopClient {
  private final ClientReplication replication;
  private String status = "connecting";

  /**
   * Connects to the host.
   *
   * @param engine   this player's engine (started)
   * @param client   a client on an open transport, pointing at the host
   * @param world    the example's scenery and spawners
   * @param input    what drives this player's own character
   * @param announce shows a line of text to this player
   */
  public CoopClient(Engine engine, NetClient client, CoopWorld world, CommandSource input, Consumer<String> announce) {
    this.replication = new ClientReplication(engine, client);
    world.registerSpawners(this.replication);
    this.replication.setCommandSource(input);
    this.replication.onRpc(CoopHost.RANG, call -> {
      // call.entity() is this client's copy of the bell; the argument is who rang it
      final int owner = call.args().readInt();
      announce.accept(owner == client.id() ? "you rang the bell" : CoopWorld.playerName(owner) + " rang the bell");
    });
    this.replication.setListener(new NetListener() {
      @Override
      public void connected(Connection connection) {
        CoopClient.this.status = "connected as " + CoopWorld.playerName(client.id());
        announce.accept("joined the host at " + client.serverAddress());
      }

      @Override
      public void disconnected(Connection connection, DisconnectReason reason, String message) {
        // the replication removes every copy; the host's entities are gone with it
        final boolean silent = message == null || message.isEmpty();
        CoopClient.this.status = "disconnected: " + reason + (silent ? "" : " (" + message + ")");
        announce.accept(CoopClient.this.status);
      }
    });
    engine.addStepHook(this.replication);
    client.connect();
  }

  /**
   * This client's own player once the host has spawned it, else null. It is the entity whose
   * {@link NetworkIdentity#isMine()} is true; the client predicts it, so it is also in
   * {@link ClientReplication#predictedEntities()}.
   */
  public Entity player() {
    for (Entity e : this.replication.entities()) {
      final var id = e.get(NetworkIdentity.class);
      if (id.isMine() && CoopWorld.PLAYER.equals(id.type())) {
        return e;
      }
    }
    return null;
  }

  /** The bell (this client's copy), or null before the host's spawn arrived. */
  public Entity bell() {
    for (Entity e : this.replication.entities()) {
      if (e.has(Bell.class)) {
        return e;
      }
    }
    return null;
  }

  /** Players in the game as this client knows them. */
  public int players() {
    return (int) this.replication.entities().stream()
        .filter(e -> CoopWorld.PLAYER.equals(e.get(NetworkIdentity.class).type())).count();
  }

  /** "connecting", "connected as ...", or "disconnected: reason". */
  public String status() {
    return this.status;
  }

  /** The replication, for its settings and tests. */
  public ClientReplication replication() {
    return this.replication;
  }

  /** Leaves the host and closes the socket. */
  public void close() {
    this.replication.client().close();
  }
}
