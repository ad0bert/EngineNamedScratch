package game;

import java.io.UncheckedIOException;
import java.nio.file.Path;

import engine.core.Engine;
import engine.core.EngineConfig;
import engine.core.Game;
import game.net.CoopGame;
import game.net.NetOptions;

public final class Main {
  private Main() {
  }

  public static void main(String[] args) throws InterruptedException {
    // -Dgame.net=host or -Dgame.net=join (with -Dgame.netHost, -Dgame.netPort): the co-op example in game.net instead
    // a mistyped option, an unknown host or a busy port: one line for the player and exit code 1, no stack trace
    final NetOptions net;
    try {
      net = NetOptions.fromSystemProperties();
    } catch (IllegalArgumentException e) {
      exit(e.getMessage());
      return;
    }
    final Game game;
    if (net == null) {
      game = new DemoGame();
    } else {
      try {
        game = CoopGame.fromOptions(net);
      } catch (IllegalArgumentException | UncheckedIOException e) {
        exit(net.describe(e));
        return;
      }
    }
    final var engine = new Engine(EngineConfig.load("application.properties"), game);
    // -Ddemo.assets=dir: files there replace the demo's (and the engine's shaders, e.g. dir/shaders/tonemap.frag);
    // with -Dengine.hotReload=true they are applied while it runs
    final var assets = System.getProperty("demo.assets");
    if (assets != null) {
      engine.assets().addRoot(Path.of(assets));
    }
    engine.run();
  }

  private static void exit(String message) {
    System.err.println(message);
    System.exit(1);
  }
}
