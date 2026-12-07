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
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** The errors a game shows its player: an unknown host, a busy port, and sends that cannot go anywhere. */
class NetErrorsTest {
  private static final String UNKNOWN = "no-such-host.invalid";
  private static final InetSocketAddress ANY_LOCAL = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

  @Test
  void udpClientForAnUnknownHostFailsAtOnceNamingTheHostAndClosesItsTransport() {
    final var config = NetConfig.of(NetTestBed.PROTOCOL);
    final var address = InetSocketAddress.createUnresolved(UNKNOWN, 27015);
    final var transport = UdpTransport.bind(ANY_LOCAL);
    final var e = assertThrows(IllegalArgumentException.class, () -> new NetClient(transport, address, config));
    assertEquals("Cannot find host " + UNKNOWN, e.getMessage());
    // closed: the port is free again
    assertDoesNotThrow(() -> UdpTransport.bind(transport.port()).close());
    final var e2 = assertThrows(IllegalArgumentException.class,
        () -> new NetClient(UdpTransport.bind(ANY_LOCAL), address, config, () -> 0L));
    assertTrue(e2.getMessage().contains(UNKNOWN), e2.getMessage());
  }

  @Test
  void anEmptyHostNameGetsAClearMessage() {
    final var address = InetSocketAddress.createUnresolved("", 27015);
    final var e = assertThrows(IllegalArgumentException.class,
        () -> new NetClient(UdpTransport.bind(ANY_LOCAL), address, NetConfig.of(NetTestBed.PROTOCOL)));
    assertEquals("Cannot find host: no host name given", e.getMessage());
  }

  @Test
  void clientForAResolvedAddressIsAccepted() {
    final var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 27015);
    assertDoesNotThrow(() -> new NetClient(UdpTransport.bind(ANY_LOCAL), address, NetConfig.of(NetTestBed.PROTOCOL))
        .close());
  }

  /** A relay (lobby, Steam, WebRTC) names its peers itself; the client passes such addresses through untouched. */
  @Test
  void aCustomTransportMayUseUnresolvedAddresses() {
    final var time = new AtomicLong(1_000_000_000L);
    final var network = new LoopbackNetwork(time::get, 1);
    final var config = NetConfig.of(NetTestBed.PROTOCOL);
    final var server = new NetServer(network.open(27015), config, time::get);
    final var lobby = InetSocketAddress.createUnresolved("lobby-4711", 0);
    final var relay = new Relay(network.open(), lobby, server.address());
    try (var client = new NetClient(relay, lobby, config, time::get)) {
      client.connect();
      for (int i = 0; i < 100 && !client.isConnected(); i++) {
        client.update();
        server.update();
        time.addAndGet(1_000_000_000L / 60);
      }
      assertTrue(client.isConnected());
    } finally {
      server.close();
    }
  }

  @Test
  void udpSendToAnUnresolvedAddressIsDroppedNotThrown() {
    try (var transport = UdpTransport.bind(ANY_LOCAL)) {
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

  @Test
  void bindingAnUnresolvedAddressThrowsTheDocumentedException() {
    final var e = assertThrows(UncheckedIOException.class,
        () -> UdpTransport.bind(InetSocketAddress.createUnresolved(UNKNOWN, 5000)).close());
    assertTrue(e.getMessage().contains(UNKNOWN), e.getMessage());
    assertInstanceOf(UnknownHostException.class, e.getCause());
  }

  /** Maps a made-up name to the real server address and back. */
  private record Relay(Transport inner, SocketAddress name, SocketAddress real) implements Transport {
    @Override
    public void send(SocketAddress to, ByteBuffer packet) {
      this.inner.send(to.equals(this.name) ? this.real : to, packet);
    }

    @Override
    public SocketAddress receive(ByteBuffer into) {
      final var from = this.inner.receive(into);
      return this.real.equals(from) ? this.name : from;
    }

    @Override
    public SocketAddress localAddress() {
      return this.inner.localAddress();
    }

    @Override
    public void close() {
      this.inner.close();
    }
  }
}
