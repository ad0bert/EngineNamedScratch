package engine.net;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

/** The errors a game shows its player: an unknown host, a busy port, and sends that cannot go anywhere. */
class NetErrorsTest {
  private static final String UNKNOWN = "no-such-host.invalid";

  @Test
  void clientForAnUnknownHostFailsAtOnceNamingTheHost() {
    final var config = NetConfig.of(NetTestBed.PROTOCOL);
    final var network = new LoopbackNetwork(() -> 0L, 1);
    final var address = InetSocketAddress.createUnresolved(UNKNOWN, 27015);
    final var e = assertThrows(IllegalArgumentException.class,
        () -> new NetClient(network.open(), address, config));
    assertEquals("Cannot find host " + UNKNOWN, e.getMessage());
    final var e2 = assertThrows(IllegalArgumentException.class,
        () -> new NetClient(network.open(), address, config, () -> 0L));
    assertTrue(e2.getMessage().contains(UNKNOWN), e2.getMessage());
  }

  @Test
  void clientForAResolvedAddressIsAccepted() {
    final var network = new LoopbackNetwork(() -> 0L, 1);
    final var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 27015);
    assertDoesNotThrow(() -> new NetClient(network.open(), address, NetConfig.of(NetTestBed.PROTOCOL)).close());
  }

  @Test
  void udpSendToAnUnresolvedAddressIsDroppedNotThrown() {
    try (var transport = UdpTransport.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      final var to = InetSocketAddress.createUnresolved(UNKNOWN, 27015);
      assertDoesNotThrow(() -> transport.send(to, ByteBuffer.wrap(new byte[] {1, 2, 3})));
      assertDoesNotThrow(() -> transport.send(to, ByteBuffer.wrap(new byte[] {4})));
    }
  }

  @Test
  void bindingABusyPortThrowsNamingThePort() {
    try (var first = UdpTransport.bind(0)) {
      final int port = first.port();
      final var e = assertThrows(UncheckedIOException.class, () -> UdpTransport.bind(port).close());
      assertTrue(e.getMessage().contains(Integer.toString(port)), e.getMessage());
      assertInstanceOf(BindException.class, e.getCause());
    }
  }
}
