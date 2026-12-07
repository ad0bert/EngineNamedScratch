package game.net;

import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.jogamp.newt.event.KeyEvent;

import engine.core.Engine;
import engine.core.Game;
import engine.ecs.Entity;
import engine.input.Gamepad;
import engine.net.NetClient;
import engine.net.NetConfig;
import engine.net.NetServer;
import engine.net.UdpTransport;
import engine.net.replication.ActionCommandSource;
import engine.net.replication.CharacterMotor;
import engine.net.replication.CommandSource;
import engine.net.replication.StandardCommand;
import engine.render.Camera;
import engine.render.UiCanvas;
import lombok.extern.slf4j.Slf4j;

/**
 * The co-op example: every player walks around a small arena (WASD or the left stick, Space jumps, the mouse looks)
 * and rings the bell in the middle with E (or pad X) when standing next to it. The host counts the rings.
 *
 * <p>
 * One class for both sides: {@link #host} makes this machine the host (a {@link CoopHost}), {@link #join} a client (a
 * {@link CoopClient}). {@link #fromOptions} does that from {@code -Dgame.net=host|join} with UDP; tests pass a
 * {@code LoopbackNetwork} instead. Everything else here is plain single-player code: the arena, a camera that follows
 * this machine's own player, and a HUD.
 */
@Slf4j
public final class CoopGame implements Game {
  /** The command button that rings the bell (button 0 is "jump", which {@link CharacterMotor} uses). */
  public static final int RING = StandardCommand.button(1);
  /** The input action bound to {@link #RING}. */
  public static final String RING_ACTION = "ring";
  private static final int MAX_MESSAGES = 6;

  private final Function<Engine, NetServer> serverFactory;
  private final Function<Engine, NetClient> clientFactory;
  private Function<Engine, CommandSource> input = engine -> new ActionCommandSource(engine.input())
      .setButton(1, RING_ACTION);
  private CoopWorld world;
  private CoopHost host;
  private CoopClient client;
  /** The camera: high above the arena until this machine's player exists, then behind its head. */
  private Entity eye;
  private Entity followed;
  private final ArrayDeque<String> messages = new ArrayDeque<>();

  private CoopGame(Function<Engine, NetServer> serverFactory, Function<Engine, NetClient> clientFactory) {
    this.serverFactory = serverFactory;
    this.clientFactory = clientFactory;
  }

  /** This machine hosts, on the server {@code server} makes (called in {@link #init}, with the started engine). */
  public static CoopGame host(Function<Engine, NetServer> server) {
    return new CoopGame(server, null);
  }

  /** This machine joins, with the client {@code client} makes (called in {@link #init}, with the started engine). */
  public static CoopGame join(Function<Engine, NetClient> client) {
    return new CoopGame(null, client);
  }

  /**
   * Hosts or joins over UDP, as the options say. {@code NetConfig.forGame(engine)} lets only the same game, version and
   * networked plugins connect; the connection is encrypted by default.
   *
   * <p>
   * The host's port is bound and the host name looked up here, before the engine starts, so that a mistake is reported
   * at once rather than from inside the game loop.
   *
   * @throws UncheckedIOException     when hosting and the port cannot be opened (a {@link java.net.BindException}
   *                                  cause: the port is in use)
   * @throws IllegalArgumentException when joining and the host name cannot be resolved
   *                                  ({@code "Cannot find host ..."})
   */
  public static CoopGame fromOptions(NetOptions options) {
    return switch (options.role()) {
      case HOST -> {
        final var transport = UdpTransport.bind(options.port());
        yield host(engine -> new NetServer(transport, NetConfig.forGame(engine)));
      }
      case JOIN -> {
        final var address = new InetSocketAddress(options.host(), options.port()); // looks the name up
        if (address.isUnresolved()) {
          throw new IllegalArgumentException("Cannot find host " + options.host());
        }
        yield join(engine -> new NetClient(UdpTransport.open(), address, NetConfig.forGame(engine)));
      }
    };
  }

  /**
   * Drives this machine's player with {@code source} instead of the keyboard, mouse and gamepad (tests and bots).
   * Call it before the engine starts.
   */
  public CoopGame withInput(Function<Engine, CommandSource> source) {
    this.input = source;
    return this;
  }

  @Override
  public void init(Engine engine) {
    // "forward", "back", "left", "right" and "jump" come from the default FirstPersonInputPlugin
    engine.input().bind(RING_ACTION, KeyEvent.VK_E);
    engine.input().bindGamepad(RING_ACTION, Gamepad.BUTTON_X);
    this.world = new CoopWorld(engine);
    this.world.buildScenery();
    this.eye = new Entity("eye");
    this.eye.add(new Camera());
    overview();
    engine.scene().add(this.eye);

    final var source = this.input.apply(engine);
    if (this.serverFactory != null) {
      this.host = new CoopHost(engine, this.serverFactory.apply(engine), this.world, source, this::announce);
      announce("hosting on " + this.host.address());
    } else {
      this.client = new CoopClient(engine, this.clientFactory.apply(engine), this.world, source, this::announce);
    }
    engine.addOverlay((ui, width, height) -> drawHud(ui, height));
  }

  @Override
  public void update(Engine engine, double dt) {
    this.world.removeOrphans();
    if (this.host != null) {
      this.host.update();
    }
    followOwnPlayer(engine);
  }

  @Override
  public void shutdown(Engine engine) {
    if (this.host != null) {
      this.host.close();
    }
    if (this.client != null) {
      this.client.close();
    }
  }

  /** Puts the camera behind this machine's player once it exists, and back above the arena when it is gone. */
  private void followOwnPlayer(Engine engine) {
    if (this.followed != null && !engine.scene().contains(this.followed)) {
      this.followed = null;
      overview();
    }
    final var mine = ownPlayer();
    if (mine != null && this.followed == null) {
      // the motor turns the head to the player's pitch; a camera on a boom behind the head orbits with it
      this.eye.transform().setParent(mine.get(CharacterMotor.class).head.transform());
      this.eye.transform().position().set(0f, 0.5f, 4f);
      this.eye.transform().setEulerDegrees(-8f, 0f, 0f);
      this.followed = mine;
    }
  }

  private void overview() {
    this.eye.transform().setParent(null);
    this.eye.transform().position().set(0f, 12f, 16f);
    this.eye.transform().setEulerDegrees(-38f, 0f, 0f);
  }

  private void announce(String text) {
    log.info("{}", text);
    synchronized (this.messages) {
      this.messages.addLast(text);
      if (this.messages.size() > MAX_MESSAGES) {
        this.messages.removeFirst();
      }
    }
  }

  private void drawHud(UiCanvas ui, int height) {
    final List<String> lines = new ArrayList<>();
    if (this.host != null) {
      lines.add("Hosting on " + this.host.address() + ", " + this.host.players() + " player(s)");
    } else {
      lines.add("Client, " + this.client.status() + ", " + this.client.players() + " player(s)");
    }
    lines.add("Bell rung " + bellRings() + " times");
    lines.add("");
    synchronized (this.messages) {
      lines.addAll(this.messages);
    }
    float y = 10f;
    for (String line : lines) {
      ui.drawText(line, 11f, y + 1f, 1f, 0f, 0f, 0f, 0.8f);
      ui.drawText(line, 10f, y, 1f, 1f, 1f, 1f, 1f);
      y += ui.lineHeight(1f);
    }
    final String help = "WASD move, mouse look, Space jump, E ring the bell when next to it, Esc frees the mouse";
    ui.drawText(help, 11f, height - ui.lineHeight(1f) - 9f, 1f, 0f, 0f, 0f, 0.8f);
    ui.drawText(help, 10f, height - ui.lineHeight(1f) - 10f, 1f, 1f, 1f, 1f, 1f);
  }

  /** This machine's own player: the host's on the host, the client's on a client (null until it is spawned). */
  public Entity ownPlayer() {
    return this.host != null ? this.host.player() : this.client.player();
  }

  /** The bell's count as this machine sees it (0 before the bell arrived). */
  public int bellRings() {
    final var bell = this.host != null ? this.host.bell() : this.client.bell();
    return bell == null ? 0 : bell.get(Bell.class).rings();
  }

  /** The host's side, or null on a client. */
  public CoopHost host() {
    return this.host;
  }

  /** The client's side, or null on the host. */
  public CoopClient client() {
    return this.client;
  }

  /** The latest lines shown in the HUD, oldest first. */
  public List<String> messages() {
    synchronized (this.messages) {
      return List.copyOf(this.messages);
    }
  }
}
