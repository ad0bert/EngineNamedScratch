package game.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import engine.core.Engine;
import engine.core.EngineConfig;
import engine.ecs.Entity;
import engine.net.LoopbackNetwork;
import engine.net.NetClient;
import engine.net.NetConfig;
import engine.net.NetServer;
import engine.net.UdpTransport;
import engine.net.replication.CommandSource;
import engine.net.replication.NetworkIdentity;
import engine.net.replication.StandardCommand;
import engine.physics.CharacterController;

/** The co-op example's host and one client, each a headless engine, on a loopback network in one process. */
class NetExampleTest {
  private static final double STEP = 1 / 60.0;
  private static final EngineConfig CONFIG = new EngineConfig("Coop example test", "1", 8, 8, STEP);

  /** A player's input as a test drives it: forward and the ring button, looking along -Z (yaw 0). */
  private static final class Pad implements CommandSource {
    volatile boolean forward;
    volatile boolean ring;

    @Override
    public StandardCommand sample(long tick, double dt) {
      return new StandardCommand(tick, 0f, this.forward ? 1f : 0f, 0f, 0f, this.ring ? CoopGame.RING : 0, -1);
    }
  }

  private final AtomicLong time = new AtomicLong(1_000_000_000_000L);
  private final LoopbackNetwork network = new LoopbackNetwork(this.time::get, 7);
  private final Pad hostPad = new Pad();
  private final Pad guestPad = new Pad();
  private final CoopGame hostGame = CoopGame
      .host(e -> new NetServer(this.network.open(NetOptions.DEFAULT_PORT), NetConfig.forGame(e), this.time::get))
      .withInput(e -> this.hostPad);
  private final CoopGame guestGame = CoopGame
      .join(e -> new NetClient(this.network.open(), hostAddress(), NetConfig.forGame(e), this.time::get))
      .withInput(e -> this.guestPad);
  private Engine host;
  private Engine guest;

  private java.net.SocketAddress hostAddress() {
    return this.hostGame.host().replication().server().address();
  }

  /** Starts the host, then the client, and runs until the client has its own player and a copy of the host's. */
  private void start() {
    this.host = new Engine(CONFIG, this.hostGame);
    this.host.startHeadless();
    this.guest = new Engine(CONFIG, this.guestGame);
    this.guest.startHeadless();
    for (int i = 0; i < 600 && (this.guestGame.ownPlayer() == null || hostPlayerCopy() == null); i++) {
      step(1);
    }
    assertTrue(this.guestGame.client().replication().client().isConnected(), "connected");
    assertNotNull(this.guestGame.ownPlayer(), "the host spawned the client's player");
    step(30); // standing on the floor
  }

  /** {@code n} steps of both engines, the host first, with the loopback clock moving along. */
  private void step(int n) {
    for (int i = 0; i < n; i++) {
      this.time.addAndGet((long) (STEP * 1e9));
      this.host.runTicks(1);
      this.guest.runTicks(1);
    }
  }

  private Entity hostPlayerCopy() {
    final int netId = this.hostGame.host().player().get(NetworkIdentity.class).netId();
    return this.guestGame.client().replication().entity(netId);
  }

  /** The host's entity for the client's player. */
  private Entity guestPlayerOnHost() {
    final int netId = this.guestGame.ownPlayer().get(NetworkIdentity.class).netId();
    return this.hostGame.host().replication().entity(netId);
  }

  @AfterEach
  void stop() {
    if (this.guest != null) {
      this.guest.stop();
    }
    if (this.host != null) {
      this.host.stop();
    }
  }

  @Test
  void eachPlayerSeesTheOtherMove() {
    start();
    final var copyOfHost = hostPlayerCopy();
    assertNotNull(copyOfHost, "the client has a replicated copy of the host's player");
    assertTrue(copyOfHost.get(NetworkIdentity.class).isCopy());
    assertFalse(copyOfHost.get(CharacterController.class).isEnabled(), "the host moves the copy");
    assertEquals(2, this.hostGame.host().players());
    assertEquals(2, this.guestGame.client().players());

    final var mine = this.guestGame.ownPlayer();
    assertTrue(mine.get(CharacterController.class).isEnabled(), "the client predicts its own player");
    final var onHost = guestPlayerOnHost();
    assertNotNull(onHost);
    final var start = new Vector3f(mine.transform().position());
    final var startOnHost = new Vector3f(onHost.transform().position());
    final var hostStart = new Vector3f(this.hostGame.host().player().transform().position());

    this.guestPad.forward = true;
    step(2);
    assertTrue(mine.transform().position().z < start.z - 0.05f, "moves at once, without waiting for the host");
    this.hostPad.forward = true;
    step(150);
    this.guestPad.forward = false;
    this.hostPad.forward = false;
    step(150); // 300 steps of play in all

    final var end = mine.transform().position();
    assertTrue(end.z < start.z - 5f, "the client's player walked forward: " + start + " -> " + end);
    final var endOnHost = onHost.transform().position();
    assertTrue(endOnHost.z < startOnHost.z - 5f, "the host saw it walk: " + startOnHost + " -> " + endOnHost);
    assertTrue(end.distance(endOnHost) < 0.01f, "client " + end + " and host " + endOnHost + " agree");

    final var hostEnd = this.hostGame.host().player().transform().position();
    assertTrue(hostEnd.z < hostStart.z - 5f, "the host's player walked too: " + hostEnd);
    assertTrue(hostPlayerCopy().transform().position().distance(hostEnd) < 0.01f,
        "the client's copy of the host's player followed it to " + hostEnd);
  }

  @Test
  void ringingTheBellIsCountedByTheHostAndShownEverywhere() {
    start();
    assertEquals(0, this.guestGame.bellRings());
    this.guestPad.ring = true; // the client's player starts next to the bell
    step(3);
    this.guestPad.ring = false;
    step(30);
    assertEquals(1, this.hostGame.bellRings(), "the host read the button from the client's command");
    assertEquals(1, this.guestGame.bellRings(), "the count (NetState) reached the client");
    assertTrue(this.guestGame.messages().contains("you rang the bell"), "the RPC arrived: "
        + this.guestGame.messages());
    assertTrue(this.hostGame.messages().contains("player 1 rang the bell"), this.hostGame.messages().toString());

    this.hostPad.ring = true;
    step(3);
    this.hostPad.ring = false;
    step(30);
    assertEquals(2, this.guestGame.bellRings());
    assertTrue(this.guestGame.messages().contains("the host rang the bell"), this.guestGame.messages().toString());
  }

  @Test
  void leavingDespawnsThePlayerEverywhere() {
    start();
    final var onHost = guestPlayerOnHost();
    this.guestGame.client().close();
    step(30);
    assertFalse(this.host.scene().contains(onHost), "the host despawned the client's player");
    assertEquals(1, this.hostGame.host().players());
  }

  @Test
  void optionsAreReadFromProperties() {
    final var p = new Properties();
    assertNull(NetOptions.parse(p), "no game.net: the usual demo");
    p.setProperty("game.net", "host");
    assertEquals(new NetOptions(NetOptions.Role.HOST, "127.0.0.1", 27015), NetOptions.parse(p));
    p.setProperty("game.net", "JOIN");
    p.setProperty("game.netHost", "192.168.1.20");
    p.setProperty("game.netPort", "4000");
    assertEquals(new NetOptions(NetOptions.Role.JOIN, "192.168.1.20", 4000), NetOptions.parse(p));
    p.setProperty("game.net", "spectate");
    assertThrows(IllegalArgumentException.class, () -> NetOptions.parse(p));
    p.setProperty("game.net", "join");
    p.setProperty("game.netPort", "70000");
    assertThrows(IllegalArgumentException.class, () -> NetOptions.parse(p));
    p.setProperty("game.netPort", "x");
    assertThrows(IllegalArgumentException.class, () -> NetOptions.parse(p));
  }

  @Test
  void joiningAnUnknownHostFailsBeforeTheEngineStarts() {
    final var options = new NetOptions(NetOptions.Role.JOIN, "no-such-host.invalid", 27015);
    final var e = assertThrows(IllegalArgumentException.class, () -> CoopGame.fromOptions(options));
    assertEquals("Cannot find host no-such-host.invalid", options.describe(e));
  }

  @Test
  void hostingOnABusyPortFailsBeforeTheEngineStarts() {
    try (var taken = UdpTransport.bind(0)) {
      final var options = new NetOptions(NetOptions.Role.HOST, NetOptions.DEFAULT_HOST, taken.port());
      final var e = assertThrows(UncheckedIOException.class, () -> CoopGame.fromOptions(options));
      assertEquals("Port " + taken.port() + " is in use", options.describe(e));
    }
  }
}
