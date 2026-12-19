package engine.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ScreenshotRequestsTest {
  private static final Path A = Path.of("a.png");
  private static final Path B = Path.of("b.png");
  private static final Path F = Path.of("f.png");

  /** Runs frames 1..frames, calling the requests for a frame before it renders; returns path -> saving frame. */
  private static Map<Path, Long> run(Engine.ScreenshotRequests requests, int frames, Map<Long, List<Path>> calls) {
    final Map<Path, Long> saved = new HashMap<>();
    for (long frame = 1; frame <= frames; frame++) {
      calls.getOrDefault(frame, List.of()).forEach(requests::request);
      for (final Path file : requests.due(frame)) {
        assertFalse(saved.containsKey(file), file + " saved twice");
        saved.put(file, frame);
      }
    }
    return saved;
  }

  @Test
  void gameRequestsAreSavedOnTheNextFrameEvenWithExitAfterFrames() {
    final var requests = new Engine.ScreenshotRequests(null, 0, 700);
    final var saved = run(requests, 700, Map.of(26L, List.of(A), 80L, List.of(B)));
    assertEquals(Map.of(A, 26L, B, 80L), saved);
  }

  @Test
  void severalRequestsBeforeOneFrameAreAllSavedInOrder() {
    final var requests = new Engine.ScreenshotRequests(null, 0, 700);
    requests.request(A);
    requests.request(B);
    assertEquals(List.of(A, B), requests.due(5));
    assertTrue(requests.due(6).isEmpty());
  }

  @Test
  void propertyWaitsForTheLastFrameWithExitAfterFrames() {
    final var requests = new Engine.ScreenshotRequests(F, 0, 300);
    final var saved = run(requests, 300, Map.of(10L, List.of(A)));
    assertEquals(Map.of(A, 10L, F, 300L), saved);
  }

  @Test
  void propertyUsesScreenshotFrameWhenSet() {
    final var requests = new Engine.ScreenshotRequests(F, 42, 300);
    assertEquals(Map.of(F, 42L), run(requests, 300, Map.of()));
  }

  @Test
  void propertyWithoutExitOrFrameIsSavedOnTheFirstFrame() {
    final var requests = new Engine.ScreenshotRequests(F, 0, 0);
    assertEquals(Map.of(F, 1L), run(requests, 10, Map.of()));
  }

  @Test
  void gameRequestAndPropertyOnTheSameFrameAreBothSaved() {
    final var requests = new Engine.ScreenshotRequests(F, 3, 0);
    requests.request(A);
    assertTrue(requests.due(1).contains(A));
    assertTrue(requests.due(2).isEmpty());
    requests.request(B);
    assertEquals(List.of(B, F), requests.due(3));
  }

  @Test
  void requestsFromOtherThreadsAreNotLost() throws InterruptedException {
    final var requests = new Engine.ScreenshotRequests(null, 0, 0);
    final List<Thread> threads = new ArrayList<>();
    for (int t = 0; t < 4; t++) {
      final int id = t;
      threads.add(Thread.ofPlatform().start(() -> {
        for (int i = 0; i < 250; i++) {
          requests.request(Path.of("s" + id + "-" + i + ".png"));
        }
      }));
    }
    for (final Thread thread : threads) {
      thread.join();
    }
    assertEquals(1000, requests.due(1).size());
  }

  @Test
  void saveScreenshotWithoutAWindowDoesNothing() {
    final var engine = new Engine(new EngineConfig("Headless", "1", 8, 8, 1 / 60.0), e -> {
    });
    engine.startHeadless();
    assertDoesNotThrow(() -> engine.saveScreenshot(A));
    engine.runTicks(3);
    engine.stop();
    assertFalse(A.toFile().exists());
  }
}
