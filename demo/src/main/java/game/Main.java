package game;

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
    final var net = NetOptions.fromSystemProperties();
    final Game game = net == null ? new DemoGame() : CoopGame.fromOptions(net);
    final var engine = new Engine(EngineConfig.load("application.properties"), game);
    // -Ddemo.assets=dir: files there replace the demo's (and the engine's shaders, e.g. dir/shaders/tonemap.frag);
    // with -Dengine.hotReload=true they are applied while it runs
    final var assets = System.getProperty("demo.assets");
    if (assets != null) {
      engine.assets().addRoot(Path.of(assets));
    }
    engine.run();
  }
}
