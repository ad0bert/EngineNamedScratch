package engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import engine.ecs.Entity;
import engine.ecs.ISystem;
import engine.ecs.Scene;
import engine.render.Camera;
import engine.render.GpuMesh;
import engine.render.GpuTexture;
import engine.render.ImageData;
import engine.render.MeshData;
import engine.render.NullRenderBackend;
import engine.render.Overlay;
import engine.render.RenderBackend;
import engine.render.RenderSettings;
import engine.render.RenderStats;
import engine.render.UiCanvas;

/** {@link Engine#interpolationAlpha()}: the frame's render alpha while drawing, 1 before frames and headless. */
class InterpolationAlphaTest {
  private static final double STEP = 1 / 60.0;
  private static final long STEP_NANOS = Math.round(STEP * 1e9);
  private static final int WIDTH = 2560;
  private static final int HEIGHT = 1440;
  /** Frame times as fractions of a step after the first frame: alphas of about 0, 0.25, 0.5, 0.75, 0.1. */
  private static final double[] FRAMES = {0, 0.25, 1.5, 2.75, 4.1};

  private static EngineConfig config() {
    return new EngineConfig("Alpha", "1", 8, 8, STEP);
  }

  /** Draws nothing, like {@link NullRenderBackend}, but records each frame's alpha and draws the overlays. */
  private static final class RecordingBackend implements RenderBackend {
    private final NullRenderBackend nothing = new NullRenderBackend();
    final List<Float> alphas = new ArrayList<>();
    /** Called with the scene and the alpha this backend received, before the overlays are drawn. */
    BiConsumer<Scene, Float> onRender = (scene, alpha) -> {
    };

    @Override
    public void init() {
    }

    @Override
    public void resize(int width, int height) {
    }

    @Override
    public GpuMesh createMesh(MeshData data) {
      return this.nothing.createMesh(data);
    }

    @Override
    public GpuTexture createTexture(ImageData image, boolean srgb) {
      return this.nothing.createTexture(image, srgb);
    }

    @Override
    public GpuTexture whiteTexture() {
      return this.nothing.whiteTexture();
    }

    @Override
    public void render(Scene scene, float alpha, int width, int height, List<Overlay> overlays) {
      this.alphas.add(alpha);
      this.onRender.accept(scene, alpha);
      for (Overlay o : overlays) {
        o.draw(null, width, height);
      }
    }

    @Override
    public ImageData readPixels(int width, int height) {
      return this.nothing.readPixels(width, height);
    }

    @Override
    public RenderSettings settings() {
      return this.nothing.settings();
    }

    @Override
    public RenderStats stats() {
      return this.nothing.stats();
    }

    @Override
    public void dispose() {
    }
  }

  /** A game without plugins: the recording backend draws overlays with no canvas, which the F3 overlay needs. */
  private static Game bare(Consumer<Engine> init) {
    return new Game() {
      @Override
      public List<EnginePlugin> plugins() {
        return List.of();
      }

      @Override
      public void init(Engine engine) {
        init.accept(engine);
      }
    };
  }

  private static void runFrames(Engine engine) {
    final long t0 = 1_000_000_000L;
    for (double f : FRAMES) {
      engine.frame(t0 + Math.round(f * STEP_NANOS), WIDTH, HEIGHT);
    }
  }

  @Test
  void drawSeesExactlyTheAlphaTheSceneIsRenderedWith() {
    final var backend = new RecordingBackend();
    final List<Float> inState = new ArrayList<>();
    final List<Float> inOverlay = new ArrayList<>();
    final List<Float> atRender = new ArrayList<>();
    final var engine = new Engine(config(), bare(e -> {
      e.addOverlay((UiCanvas ui, int w, int h) -> inOverlay.add(e.interpolationAlpha()));
      e.states().push(new GameState() {
        @Override
        public void draw(Engine en, UiCanvas ui, int w, int h) {
          inState.add(en.interpolationAlpha());
          inState.add(en.interpolationAlpha()); // read twice: it does not change within the frame
        }
      });
    }));
    backend.onRender = (scene, alpha) -> atRender.add(engine.interpolationAlpha());
    engine.startHeadless(backend);
    runFrames(engine);

    assertEquals(FRAMES.length, backend.alphas.size());
    assertEquals(backend.alphas, atRender, "set before the scene is rendered");
    assertEquals(backend.alphas, inOverlay);
    final List<Float> doubled = new ArrayList<>();
    for (Float a : backend.alphas) {
      doubled.add(a);
      doubled.add(a);
    }
    assertEquals(doubled, inState);
    assertEquals(0f, backend.alphas.get(0), 1e-4f);
    assertEquals(0.25f, backend.alphas.get(1), 1e-4f);
    assertEquals(0.5f, backend.alphas.get(2), 1e-4f);
    assertEquals(0.75f, backend.alphas.get(3), 1e-4f);
    assertEquals(0.1f, backend.alphas.get(4), 1e-4f);
    assertEquals(4, engine.tick(), "the frames ran the steps the time allowed");
    // between frames it still holds the last frame's value
    assertEquals(backend.alphas.get(4), engine.interpolationAlpha());
    engine.stop();
  }

  @Test
  void isOneBeforeTheFirstFrameAndThroughoutHeadlessSteps() {
    final List<Float> seen = new ArrayList<>();
    final var engine = new Engine(config(), e -> {
      seen.add(e.interpolationAlpha());
      e.addSystem(new ISystem() {
        @Override
        public void update(Scene scene, double dt) {
          seen.add(e.interpolationAlpha());
        }
      });
    });
    assertEquals(1f, engine.interpolationAlpha(), "before start");
    engine.startHeadless();
    assertEquals(1f, engine.interpolationAlpha());
    engine.runTicks(10);
    assertEquals(1f, engine.interpolationAlpha());
    engine.stop();
    assertEquals(11, seen.size());
    seen.forEach(a -> assertEquals(1f, a));
  }

  /** A game that reads the alpha in init and every update, and stops itself after a few steps. */
  private static Game stoppingAfter(int ticks, List<Float> seen) {
    return new Game() {
      @Override
      public void init(Engine engine) {
        seen.add(engine.interpolationAlpha());
      }

      @Override
      public void update(Engine engine, double dt) {
        seen.add(engine.interpolationAlpha());
        if (engine.tick() >= ticks) {
          engine.stop();
        }
      }
    };
  }

  @Test
  void isOneInRunHeadless() {
    final List<Float> seen = new ArrayList<>();
    final var engine = new Engine(config(), stoppingAfter(5, seen));
    engine.runHeadless();
    assertEquals(6, seen.size());
    seen.forEach(a -> assertEquals(1f, a));
    assertEquals(1f, engine.interpolationAlpha());
  }

  @Test
  void isOneWithTheHeadlessProperty() throws InterruptedException {
    final List<Float> seen = new ArrayList<>();
    final var engine = new Engine(config(), stoppingAfter(5, seen));
    final String before = System.getProperty("engine.headless");
    System.setProperty("engine.headless", "true");
    try {
      engine.run();
    } finally {
      if (before == null) {
        System.clearProperty("engine.headless");
      } else {
        System.setProperty("engine.headless", before);
      }
    }
    assertTrue(engine.isHeadless());
    assertEquals(6, seen.size());
    seen.forEach(a -> assertEquals(1f, a));
  }

  /** Pixel position of a world point, y down, as a HUD would place a marker. */
  private static Vector2f project(Camera camera, float alpha, Vector3f world) {
    final var view = camera.viewMatrix(alpha, new Matrix4f());
    final var proj = camera.projectionMatrix((float) WIDTH / HEIGHT, new Matrix4f());
    final var clip = proj.mul(view).transform(new Vector4f(world, 1f));
    final float ndcX = clip.x / clip.w;
    final float ndcY = clip.y / clip.w;
    return new Vector2f((ndcX * 0.5f + 0.5f) * WIDTH, (0.5f - ndcY * 0.5f) * HEIGHT);
  }

  @Test
  void markerProjectedWithTheAlphaMatchesTheRenderedScene() {
    final var backend = new RecordingBackend();
    final var point = new Vector3f(2f, 1f, -10f);
    final var camera = new Camera();
    final List<Vector2f> rendered = new ArrayList<>();
    final List<Vector2f> marked = new ArrayList<>();
    final List<Vector2f> lastStep = new ArrayList<>();
    final var engine = new Engine(config(), bare(e -> {
      final var cam = new Entity("camera");
      cam.add(camera);
      e.scene().add(cam);
      final var turn = new Quaternionf().rotateY((float) Math.toRadians(3)); // a steady 180 degrees per second
      e.addSystem(new ISystem() {
        @Override
        public void update(Scene scene, double dt) {
          cam.transform().rotation().mul(turn);
        }
      });
      e.states().push(new GameState() {
        @Override
        public void draw(Engine en, UiCanvas ui, int w, int h) {
          marked.add(project(camera, en.interpolationAlpha(), point));
          lastStep.add(project(camera, 1f, point));
        }
      });
    }));
    backend.onRender = (scene, alpha) -> rendered.add(project(camera, alpha, point));
    engine.startHeadless(backend);
    runFrames(engine);
    engine.stop();

    assertEquals(FRAMES.length, rendered.size());
    assertEquals(rendered.size(), marked.size());
    boolean lastStepWasOff = false;
    for (int i = 0; i < rendered.size(); i++) {
      assertEquals(rendered.get(i).x, marked.get(i).x, 1e-4f, "frame " + i);
      assertEquals(rendered.get(i).y, marked.get(i).y, 1e-4f, "frame " + i);
      lastStepWasOff |= rendered.get(i).distance(lastStep.get(i)) > 10f;
    }
    assertTrue(lastStepWasOff, "the last step's transforms put the marker beside the rendered point");
    assertFalse(rendered.get(1).equals(rendered.get(3)), "the camera turned between frames");
  }
}
