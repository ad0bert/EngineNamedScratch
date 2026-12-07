package game.net;

import java.io.UncheckedIOException;
import java.net.BindException;
import java.util.Locale;
import java.util.Properties;

/**
 * How the co-op example is started, from system properties:
 * <ul>
 * <li>{@code -Dgame.net=host}: run the host (it is also a player) on UDP port {@code game.netPort};</li>
 * <li>{@code -Dgame.net=join}: join the host at {@code game.netHost}:{@code game.netPort};</li>
 * <li>{@code -Dgame.netHost=address} (default {@value #DEFAULT_HOST}) and {@code -Dgame.netPort=n} (default
 * {@value #DEFAULT_PORT}).</li>
 * </ul>
 * Without {@code game.net} the demo runs its usual single-player scene.
 *
 * @param role whether this machine hosts or joins
 * @param host the host's address (used when joining)
 * @param port the UDP port the host listens on
 */
public record NetOptions(Role role, String host, int port) {
  public static final String DEFAULT_HOST = "127.0.0.1";
  public static final int DEFAULT_PORT = 27015;

  /** Host or join. */
  public enum Role {
    HOST, JOIN
  }

  public NetOptions {
    if (role == null) {
      throw new IllegalArgumentException("role is required");
    }
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("game.netHost is empty");
    }
    if (port < 1 || port > 65535) {
      throw new IllegalArgumentException("game.netPort must be 1..65535, not " + port);
    }
  }

  /**
   * One line for the player about why hosting or joining with these options could not start (see
   * {@link CoopGame#fromOptions}): {@code "Port 27015 is in use"} for a busy port, otherwise the exception's message,
   * e.g. {@code "Cannot find host no-such-host.invalid"}.
   */
  public String describe(RuntimeException e) {
    if (e instanceof UncheckedIOException && e.getCause() instanceof BindException) {
      return "Port " + this.port + " is in use";
    }
    if (e instanceof UncheckedIOException && e.getCause() != null) {
      return e.getMessage() + ": " + e.getCause().getMessage();
    }
    return String.valueOf(e.getMessage());
  }

  /** The options from the JVM's system properties, or null when {@code game.net} is not set. */
  public static NetOptions fromSystemProperties() {
    return parse(System.getProperties());
  }

  /**
   * The options from {@code properties}, or null when {@code game.net} is not set.
   *
   * @throws IllegalArgumentException for a {@code game.net} other than host or join, or a bad port
   */
  public static NetOptions parse(Properties properties) {
    final String net = properties.getProperty("game.net");
    if (net == null || net.isBlank()) {
      return null;
    }
    final Role role = switch (net.trim().toLowerCase(Locale.ROOT)) {
      case "host" -> Role.HOST;
      case "join" -> Role.JOIN;
      default -> throw new IllegalArgumentException("game.net must be host or join, not " + net);
    };
    final String host = properties.getProperty("game.netHost", DEFAULT_HOST).trim();
    final String port = properties.getProperty("game.netPort", Integer.toString(DEFAULT_PORT)).trim();
    try {
      return new NetOptions(role, host, Integer.parseInt(port));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("game.netPort is not a number: " + port, e);
    }
  }
}
