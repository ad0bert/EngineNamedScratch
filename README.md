# EngineNamedScratch

A small, general-purpose Java game engine on OpenGL 3.3 core (JOGL), OpenAL (JOAL) for sound, JOML for math,
SLF4J/Logback for logging. It makes no assumptions about the kind of game: entities, components, systems, a scene,
rendering, physics, sound, animation, input and UI are building blocks you combine.

## Project layout

| Module | What it is |
|---|---|
| `engine/` | The engine library, published as `io.github.ad0bert:engine-named-scratch` (jar, sources, javadoc). It holds only `engine.*` and its shaders. |
| `kits/` | Optional pieces for particular kinds of games, published as `io.github.ad0bert:engine-named-scratch-kits`: flight (`engine.kits.flight`), worlds that wrap around (`engine.kits.wraparound`) and cel shading with outlines (`engine.kits.toon`). Built only on the engine's public API; the place for contributed genre code. |
| `demo/` | The demo game (`game.*` and its assets) and a co-op multiplayer example (`game.net`, started with `-Dgame.net=host` or `join`). It shows how to use the engine and is the CI smoke test. It is not published. |

## Run

Requires JDK 25 and Maven.

```bash
mvn test                      # unit tests (no GPU needed)
mvn -q package                # build the engine jar and demo/target/dist/demo.jar (+ dist/lib)
java -jar demo/target/dist/demo.jar
java -Dgame.net=host -jar demo/target/dist/demo.jar                              # the co-op example: host...
java -Dgame.net=join -Dgame.netHost=127.0.0.1 -jar demo/target/dist/demo.jar     # ...and a player joining it
mvn -q package -Pjpackage     # also: demo/target/jpackage, the demo with its own Java runtime
```

Demo controls: mouse look, `WASD`/arrows walk, `Space` jumps, `V` switches between walking and flying (`Space`/`Shift`
fly up/down), `G` sends the companions wandering or back to following you, `F` throws a crate, `E` pushes the body
under the crosshair (with sparks), `F3` toggles the on-screen debug text, `F5` saves the scene to
`demo-scene.json`, `Esc` frees the mouse and shows a settings panel with volume sliders and a controls panel to change the keys (click outside it to look around again, `Tab` moves between
its widgets), `P` pauses, `F11` switches to fullscreen. With a gamepad: left stick moves, right stick looks,
`Y` jumps, triggers fly up and down, `RB`/`X` throws, `A` pushes, `Start` pauses. Volumes, fullscreen and vsync are saved in the
user's config directory (`~/.config/enginenamedscratch-demo` on Linux).

System properties:

| Property | Effect |
|---|---|
| `engine.debugGL=true` | throw on GL errors |
| `engine.exitAfterFrames=N` | close after N frames (smoke tests) |
| `engine.screenshot=file.png` | save the last frame as PNG (with `exitAfterFrames`), or frame `engine.screenshotFrame=N`; from code, `engine.saveScreenshot(path)` saves the next rendered frame (every call its own file, whatever `exitAfterFrames` is) |
| `engine.captureMouse=false` | start with a free pointer |
| `engine.shadowMapSize=2048`, `engine.pointShadowMapSize=512`, `engine.maxPointShadows=4` | shadow quality |
| `engine.occlusionCulling=false` | draw hidden static geometry too |
| `engine.debugCascades=true` | tint the shadow cascades |
| `engine.exposure=1`, `engine.bloomStrength=0.08`, `engine.bloomThreshold=1` | HDR tone mapping and bloom |
| `engine.antiAliasing=false`, `engine.orderIndependentTransparency=false` | turn off FXAA / weighted blended OIT |
| `engine.ambientOcclusion=false`, `engine.aoRadius=0.8`, `engine.aoStrength=2` | screen-space ambient occlusion; `engine.debugAmbientOcclusion=true` shows it in grey |
| `engine.skyIntensity=1` | brightness of the sky and its lighting |
| `engine.headless=true` | `Engine.run()` runs without a window, sound or gamepads (`Engine.runHeadless`); with `engine.exitAfterFrames=N` it stops after N steps |
| `engine.audio=false` | no sound (also automatic without a sound device) |
| `engine.gamepads=false` | do not look for gamepads |
| `engine.fullscreen=true`, `engine.vsync=false` | override the config's `app.fullscreen` / `app.vsync` |
| `engine.debugOverlay=false` | start with the debug text (`F3`) hidden; games can also call `engine.plugin(DebugOverlayPlugin.class).ifPresent(d -> d.setVisible(false))` |
| `engine.hotReload=true` | watch the asset directories and apply changed shaders, textures and meshes while running (`Engine.setHotReload`) |
| `engine.userDir=dir` | keep settings and saves under `dir/<app id>` instead of the platform's user directories |
| `demo.camera=x,y,z,yaw,pitch` | demo only: start flying with the eyes somewhere else |
| `demo.sky=file.hdr` or `demo.sky=none` | demo only: an HDR environment image instead of the procedural sky, or no sky |
| `demo.saveScene=file.json` | demo only: save the scene at start (what `F5` does) |
| `demo.paused=true` | demo only: start in the pause menu |
| `demo.probe=false` | demo only: the room by the field without its reflection probe |
| `demo.assets=dir` | demo only: an asset directory whose files replace the demo's and the engine's shaders (`dir/shaders/tonemap.frag`) |
| `demo.companions=N` | demo only: N companions (1 to 64, default 1) that follow you (also onto the hills; where they cannot reach you, as near as they can get) and step round each other, to try navigation crowds |
| `demo.wander=true` | demo only: the companions start wandering to random places instead of following you (`G` switches) |
| `demo.outline=true` | demo only: ink outlines over everything (the kits module's `ToonPlugin`) |
| `game.net=host` or `game.net=join` | demo only: the co-op multiplayer example (`demo/src/main/java/game/net/`, see [Multiplayer quick start](#multiplayer-quick-start)) instead of the demo scene; host, or join a host |
| `game.netHost=127.0.0.1`, `game.netPort=27015` | demo only: the host to join (default `127.0.0.1`) and the UDP port the host listens on and clients connect to (default `27015`) |

The render settings can also be changed at run time through `engine.backend().settings()`.

Headless Linux works with a virtual X server and Mesa's software OpenGL; CI runs the demo like this on every push and
keeps the last frame as an artifact:

```bash
xvfb-run -a -s "-screen 0 1280x800x24" java -Dengine.debugGL=true -Dengine.exitAfterFrames=120 \
  -Dengine.captureMouse=false -Dengine.screenshot=smoke.png -jar demo/target/dist/demo.jar
```

## Using the engine in a game

Keep the game in its own project and depend on the engine. A release is published when a tag like `v0.8.0` is
pushed (`.github/workflows/release.yml`): the jars go to GitHub Packages and are attached to a GitHub release, along
with the demo (a runnable jar, and packaged for each platform). The release's title and description come from
`builds/release-notes/<tag>.md`; write it before pushing the tag.

```xml
<repositories>
  <repository>
    <id>github</id>
    <url>https://maven.pkg.github.com/ad0bert/EngineNamedScratch</url>
  </repository>
</repositories>

<dependencies>
  <dependency>
    <groupId>io.github.ad0bert</groupId>
    <artifactId>engine-named-scratch</artifactId>
    <version>0.15.1</version>
  </dependency>
  <!-- the engine logs through SLF4J only; pick a backend -->
  <dependency>
    <groupId>ch.qos.logback</groupId>
    <artifactId>logback-classic</artifactId>
    <version>1.5.18</version>
    <scope>runtime</scope>
  </dependency>
</dependencies>
```

GitHub Packages needs credentials even for public packages: add a `github` server with your user name and a token
with `read:packages` to `~/.m2/settings.xml`. While changing the engine and a game together, run `mvn install` here and
depend on the `-SNAPSHOT` version instead. That needs no repository or credentials.

The game supplies its own `application.properties` (or whatever it passes to `EngineConfig.load`), its assets on the
classpath, and a `main` that calls `new Engine(config, game).run()`. The JOGL, JOAL and JInput natives come with the
Maven dependencies. `demo/pom.xml` shows the packaging:

- `target/dist/`: a runnable `demo.jar` with its dependencies in `lib/` (needs Java 25 installed);
- `-Pjpackage`: the same with its own trimmed Java runtime, as a folder (`jpackage.type=app-image`) or an installer
  (`deb`, `rpm`, `dmg`, `pkg`, `msi`, `exe`). jpackage builds for the system it runs on; the release workflow builds
  the demo on Linux, macOS and Windows. The macOS build is not signed, so Gatekeeper asks before the first start.

The packages `engine.render.gl`, `engine.audio.al` and `engine.input.jinput` are the backends' internals; everything
else is the API. The jar's module name is `io.github.ad0bert.engine`.

### Plugins

The engine's core is the scene, systems, rendering, physics, sound, input, resources and game states. Everything a
game may or may not want comes as an `EnginePlugin`: a bundle of systems, step hooks, overlays, input bindings,
message receivers and component serializers that is installed as a whole. The game picks its plugins with
`Game.plugins()`; they are installed in that order after the engine's own systems and before `Game.init`, and
uninstalled in reverse after `Game.shutdown`.

By default (`EnginePlugins.defaults()`) a game gets what the engine used to always do:

| Plugin | What it adds |
|---|---|
| `MouseReleasePlugin` | Esc (`release_mouse`) frees a captured pointer |
| `FirstPersonInputPlugin` | the bindings `FirstPersonController` and `ActionCommandSource` read (WASD/arrows, Space, Shift, pad Y) and the controller's serializer |
| `ImpactSoundPlugin` | collision sounds for entities with an `ImpactSound` |
| `DebugOverlayPlugin` | the `F3` debug text and frame graph |

```java
class MyGame implements Game {
  @Override
  public List<EnginePlugin> plugins() {
    return EnginePlugins.defaultsWithout(FirstPersonInputPlugin.class);  // or List.of(), or defaultsAnd(new Weather())
  }
  ...
}

final class Weather implements EnginePlugin {                          // a plugin of your own, or one you share
  public String id() { return "com.example.weather"; }
  public List<String> requires() { return List.of(); }                // ids that must be installed before it
  public void install(Engine engine) { engine.addSystem(rain); engine.addOverlay(clouds); }
  public void uninstall(Engine engine) { engine.removeSystem(rain); engine.removeOverlay(clouds); }
  public void registerComponents(ComponentRegistry r) { r.register(new FieldSerializer<>("RainZone", ...)); }
}
```

`engine.plugin(Weather.class)` finds an installed plugin. `engine.components()` is the component registry of the core
and the installed plugins (for `new SceneSerializer(engine.components())`). A plugin that changes the simulation or
the network says `networked() = true`; `NetConfig.forGame(engine)` then puts its id and version into the protocol id,
so hosts and clients with different plugins cannot connect to each other.

### Custom shaders

A material can have shaders of its own, and a game can add full-screen passes. Shader files are resource paths,
looked up in the asset directories first, then on the classpath (so a library jar can ship them), and hot reloading
follows them and every file they include.

The engine's shaders are built from a small library that custom shaders `#include` (from any directory:
`#include "lib/surface.glsl"` finds the engine's; other paths are looked up next to the including file first):

| File | For | What it gives |
|---|---|---|
| `lib/lighting.glsl` | fragment shaders of materials | `struct Surface` (albedo, alpha, normal, emissive, PBR or Blinn-Phong parameters, ambient, unlit, glass), `shade(surface)` (lights, shadows, sky, probes, transparency, written to the right targets), `lighting(surface)` (just the light), `geometricNormal()`, `viewDirection()`, `uTime`, `uCameraPos`, `vWorldPos`/`vNormal`/`vUv` |
| `lib/surface.glsl` | the same, with the standard material | everything above, and `standardSurface()`: the material's colour, maps, UV transform and model as a `Surface` (`gUv` is its UV) |
| `lib/vertex.glsl` | vertex shaders of materials | the attributes (instancing and skinning included), `uTime`, and `emit(position, normal)`, which does the rest |
| `lib/post.glsl` | post passes | `uImage`, `uDepth`, `uTexel`, `uTime`, `uProj`/`uInvProj`, `viewPosition(uv)`, `fragColor` |

The engine's own `basic.frag` is `shade(standardSurface())`, so a material shader usually changes just its part:

```glsl
#version 330 core
#include "lib/surface.glsl"
uniform vec3 uGlowColor;                                    // from material.params
void main() {
  Surface s = standardSurface();                            // this material's colour, maps, lighting model
  s.emissive += uGlowColor * (0.5 + 0.5 * sin(uTime * 3.0));
  shade(s);                                                 // lights, shadows, sky, transparency
}
```

```java
material.shader("shaders/glow.frag");                        // or shader(vertex, fragment); null keeps the engine's
material.params.set("uGlowColor", new Vector3f(1f, 0.3f, 0.1f)).set("uNoise", noiseTexture);
var settings = engine.backend().settings();
settings.addPostPass("shaders/vignette.frag", PostPass.Stage.DISPLAY).params.set("uStrength", 0.4f);
settings.shaderGlobals.set("uWind", windDirection);          // set on every custom shader and pass
```

Post passes run in list order within their stage: `HDR` (linear light, after transparency and particles, before bloom
and tone mapping) or `DISPLAY` (the tone-mapped sRGB image, before FXAA). `ShaderParams` take floats, ints,
vectors, matrices and textures (bound to free texture units); material shaders and parameters are saved with scenes.
A shader that does not compile is logged once and the material falls back to the engine's shader (a pass is
skipped) until hot reloading brings a version that compiles. Shadow maps are drawn with the engine's shaders, so a
vertex shader that moves vertices does not move their shadows. The demo has examples in
`demo/src/main/resources/shaders/demo`, and the kits module's `ToonShading`/`ToonPlugin` (cel shading and outlines)
show shaders shipped in a jar.

### Terrain splatting

`SplatMap.build(field, rules...)` computes how much of up to four layers (sand, grass, rock, snow...) covers each
`Heightfield` sample by height and slope (`SplatRule`: ranges in metres and degrees, each with a blend width for soft
edges; a blend wider than its range never reaches full coverage). Later rules are drawn over earlier ones, and what no
rule covers (also a NaN height) goes to the first layer. The result is an `ImageData` with one texel per sample whose
R, G, B, A are the four weights (summing to 255); texel (c, r) is `field.sample(c, r)` at local
(c * spacing, r * spacing).

The simple way: give `Terrain.Settings.splat` the layers' textures and rules, and `Terrain.build` draws every chunk
with the built-in splat shader (`Terrain.SPLAT_SHADER`). Each layer repeats every `Settings.textureSize` metres; the
splat map is uploaded clamped to the edge and without mipmaps (`TextureOptions.DATA_CLAMPED`), so it neither bleeds
over the terrain's edges nor blurs in the distance. The material's colour tints the layers and its lighting model
applies (pbr, roughness, specular...); its texture and maps are not used. A splat terrain draws with its own copy of
the material (with the splat shader, its splat map and its size in `params`); the material you pass is not changed,
so one material can serve several terrains, each with its own splat map. To change the terrain's material after the
build, change `MeshRenderer.material` of one of its chunks (the children of the returned root; they share the copy).

```java
var settings = new Terrain.Settings();
settings.splat = new Terrain.Splat()
    .layer(resources.texture("textures/sand.png"), SplatRule.everywhere())                   // base: sand
    .layer(resources.texture("textures/grass.png"), SplatRule.height(1f, Float.POSITIVE_INFINITY, 0.5f))
    .layer(resources.texture("textures/rock.png"), SplatRule.slope(40f, 90f, 5f))            // steep slopes
    .layer(resources.texture("textures/snow.png"), SplatRule.height(25f, Float.POSITIVE_INFINITY, 3f));
Terrain.build(scene, resources, field, new Material(), settings, "terrain");
```

Your own shader instead (normal maps per layer, triplanar mapping...): pass the map and the layers through
`Material.params`, the map as a clamped data texture:

```java
var splat = SplatMap.build(field,
    SplatRule.height(Float.NEGATIVE_INFINITY, 1f, 0.5f),        // R: sand below 1 m (and wherever nothing else is)
    SplatRule.height(1f, Float.POSITIVE_INFINITY, 0.5f),        // G: grass above it
    SplatRule.slope(40f, 90f, 5f));                             // B: rock on slopes over 40 degrees
material.shader("shaders/splat.frag");
material.params.set("uSplat", resources.texture("terrain-splat", splat, TextureOptions.DATA_CLAMPED))
    .set("uColumns", field.columns()).set("uRows", field.rows())
    .set("uSpacing", field.spacing()).set("uTextureSize", settings.textureSize);
Terrain.build(scene, resources, field, material, settings, "terrain");
```

```glsl
#include "lib/lighting.glsl"   // lighting only: surface.glsl's six textures would leave room for one of your own
uniform sampler2D uSplat;
uniform int uColumns;
uniform int uRows;
uniform float uSpacing;
uniform float uTextureSize;

void main() {
  vec2 splatUv = (vUv * uTextureSize / uSpacing + 0.5) / vec2(uColumns, uRows);  // chunk uv -> texel centre
  vec4 w = texture(uSplat, splatUv);                                            // layer weights, sum 1
  // ... blend your layers by w, light and write the colour
}
```

`shaders/terrain_splat.frag` in the engine jar is a complete example. A main-pass shader that includes only
`lib/lighting.glsl` has 9 engine textures, so it can sample 7 of its own within the 16 per shader stage GL 3.3
promises; with `lib/surface.glsl` it has 15 and room for one.

### Heightfield colliders

A `HeightfieldCollider` is terrain physics that keeps only the heights: `columns` samples along local X and `rows`
along local Z, `spacing` metres apart, the first at the entity's origin, row by row as in `Heightfield`. It gives the
same surface as a `MeshCollider` over `Terrain.chunkMesh` (two triangles per cell, split from (c, r) to
(c + 1, r + 1)), so rigidbodies rest on it and raycasts, overlaps, sphere and capsule casts and `CharacterController`s
work on it the same way, but a 513 x 513 field takes about 1 MB instead of about 65 MB with the mesh's vertices,
indices and bounding tree. Queries find their cells from the grid: a ray walks the cells under it. It is one-sided
(solid from above, +Y in the entity's space), for static entities; the entity may be moved, turned and scaled.
`NavGrid` bakes on it like on a mesh. A ray lying in the surface (within about 1e-5 m, such as a line of sight along
tilted flat ground) may or may not hit; queries use scratch values kept in the collider, so do not query one collider
from several threads at once (the same holds for `MeshCollider`).

`Heightfield.collider()` makes one with the field's columns, rows, spacing and heights (copied);
`Heightfield.collider(column, row, cellsX, cellsZ)` makes one for a block of cells, placed at
(column * spacing, 0, row * spacing) of the field. From your own heights:
`new HeightfieldCollider(columns, rows, spacing, heights)` (row by row, the row index along Z).

```java
var field = Heightfield.generate(257, 257, 2f, (x, z) -> 30f * Heightfield.fbm(x, z, 0.004f, 5, 7L));
var ground = new Entity("ground");
ground.add(field.collider());
scene.add(ground);
```

`Terrain.build` gives each chunk a `HeightfieldCollider` of its cells (`Heightfield.collider(c0, r0, w, d)`; chunks
share their edge samples). For a `MeshCollider` instead, as `Terrain.build` gave its chunks before 0.15, set
`Settings.colliders = false` and add one to each chunk yourself from the full-detail mesh without skirts:
`chunk.add(new MeshCollider(Terrain.chunkMesh(field, c0, r0, w, d, 1, settings.textureSize, 0f)))`, where the chunk
starts at sample (c0, r0) and has w x d cells (its local position is (c0 * spacing, 0, r0 * spacing)).

### Structuring a game

```java
public final class Main {
  public static void main(String[] args) throws InterruptedException {
    final var config = EngineConfig.load("application.properties");   // app.id, title, size, fullscreen, vsync
    final var engine = new Engine(config, e -> e.states().push(new TitleScreen()));
    engine.assets().addRoot(Path.of("mods"));                          // files here override assets in the jar
    engine.run();
  }
}

class Level1 extends LevelState {                                     // a level owns the scene while it runs
  @Override
  protected void build(Engine engine) {
    engine.scene().add(new Entity("floor").add(...));                 // resources loaded here are the level's
  }

  @Override
  public void update(Engine engine, double dt) {
    if (won) engine.states().replace(new Level2());                   // clears the scene, frees Level1's resources
    if (engine.input().wasActionPressed("pause")) engine.states().push(new PauseMenu());
  }
}

class PauseMenu implements GameState {
  @Override public boolean simulates() { return false; }              // physics, animation and components stop
  @Override public void draw(Engine engine, UiCanvas ui, int w, int h) { ... }
}
```

- **States** (`engine.states()`): `push`, `pop`, `replace` and `clear` take effect at the start of the next fixed
  step. The top state gets `update`; all states `draw`, bottom first.
- **Levels** (`LevelState`): `enter` opens a resource scope and calls `build`; `exit` clears the scene and closes the
  scope, which disposes the meshes, textures and sounds first loaded during the level. Without states, the same is
  `engine.scene().clear()` and `engine.resources().openScope()` / `scope.close()`.
- **Pause:** `engine.setPaused(true)`, or a top state whose `simulates()` is false. Physics, animation and component
  updates stop; sound keeps playing (`engine.audio().mixer().setMuted(true)` silences it). Systems that should keep
  going return true from `ISystem.runsWhilePaused`.
- **Window:** `engine.setFullscreen`, `setVsync`, `setWindowSize`, `monitorResolutions()` for a settings menu.
- **Without a window:** `engine.runHeadless()` runs the same game in real time with nothing drawn, no sound and no
  gamepads (resources still load, meshes keep their data for colliders): for servers and tools. For tests and
  simulations faster than real time, `engine.startHeadless()`, then `engine.runTicks(n)` and `engine.stop()`, all on
  one thread. `engine.isHeadless()` tells the game.
- **Steps:** `engine.tick()` is the number of the current fixed step (1, 2, …, also counted while paused).
  `engine.addStepHook(hook)` runs code before the systems (`beforeSystems`) and after the game's update (`afterStep`)
  of every step, paused or not; networking is built on this. `engine.setTimeScale(1.01)` runs steps slightly more
  often in wall time without changing their length (clock corrections).
- **Markers over the 3D scene** (name tags, health bars): the scene is drawn between the last two steps, at
  `engine.interpolationAlpha()` (0 = the step before the last, 1 = the last step; it stays the same for the whole
  frame, and is 1 without a window). Project with the same alpha in `GameState.draw` or an `Overlay`, and the marker
  stays on its target while the camera moves:

  ```java
  float a = engine.interpolationAlpha();                     // in draw(Engine engine, UiCanvas ui, int w, int h)
  var pos = target.transform().interpolatedWorldMatrix(a, new Matrix4f()).getTranslation(new Vector3f());
  var view = camera.viewMatrix(a, new Matrix4f());
  var clip = camera.projectionMatrix((float) w / h, new Matrix4f()).mul(view).transform(new Vector4f(pos, 1f));
  if (clip.w > 0) {                                          // in front of the camera
    ui.drawText(name, (clip.x / clip.w * 0.5f + 0.5f) * w, (0.5f - clip.y / clip.w * 0.5f) * h, 1f, 1, 1, 1, 1);
  }
  ```
- **Networking** (`engine.net`, UDP, no extra libraries): the host runs a `NetServer`, players a `NetClient`; both
  are step hooks. Messages are byte arrays (build them with `BitWriter`, read with `BitReader`), sent `UNRELIABLE`
  (positions, inputs) or `RELIABLE` (in order, exactly once, split and joined when large). See
  `docs/design/networking.md` for the design, and [Multiplayer quick start](#multiplayer-quick-start) for a complete
  example that puts the pieces below together (shared entities, prediction, RPCs).

  ```java
  var server = new NetServer(UdpTransport.bind(27015), NetConfig.forGame(engine.config()));
  server.setListener(new NetListener() {
    public void connected(Connection c) { c.send(welcome, Delivery.RELIABLE); }
    public void received(Connection c, byte[] data, Delivery d) { server.broadcastExcept(c, data, d); }
  });
  engine.addStepHook(server);

  var client = new NetClient(UdpTransport.open(), new InetSocketAddress(host, 27015), NetConfig.forGame(engine.config()));
  client.setListener(...);                     // connected, disconnected(reason, message), received
  client.connect(name.getBytes(UTF_8));        // the server's ConnectionFilter can refuse it
  engine.addStepHook(client);
  ```

  **Shared entities** (`engine.net.replication`): wrap the server in a `ServerReplication` and the client in a
  `ClientReplication`, and add those as step hooks instead. Both register the same spawners; what the host spawns
  appears on every client (also on clients that join later), follows the host's movement smoothly about 0.1 s behind,
  and goes away when the host despawns it or removes it from the scene. Components implementing `NetState` send
  their own fields along. RPCs are named calls in either direction, about an entity or about nothing.

  ```java
  Spawner crate = ctx -> new Entity("crate").add(...);         // same code on host and clients (ctx.onHost())
  host.registerSpawner("crate", crate);
  guest.registerSpawner("crate", crate);
  Entity e = host.spawn("crate", position);                       // or spawn(type, pos, rot, ownerClientId, data)
  host.onRpc("use", call -> { if (call.isFromOwner()) open(call.entity()); });
  guest.rpc(door, "use", new BitWriter().writeInt(1, 0, 3));
  ```

  Copies on clients have kinematic rigid bodies and switched-off character controllers: the host moves them. That
  is a `CopyHook` (`CopyHook.PHYSICS`); `guest.addCopyHook(copy -> ...)` stills the game's own components the same
  way. When a client leaves, the entities it owned are despawned.

  **Bandwidth:** each client gets its own snapshots, as changes from the state it last confirmed (positions to the
  millimetre, as whole numbers), so entities it already has exactly cost nothing and slow ones a few bytes.
  `setRelevanceFilter(RelevanceFilter.byDistance(60))` gives a client only what is near its own entities (entities
  leaving its range are despawned there and come back as they are then; `setAlwaysRelevant` for exceptions).
  `setBandwidthLimit(bytesPerSecond)` caps each client's snapshots: the most urgent changes go first
  (`setPriority`, a client's own entities count four times), the rest wait.

  **Players without lag** (client-side prediction): give the player entity a `CapsuleCollider`, a
  `CharacterController` and a `CharacterMotor`, spawn it owned by the client, and give the client's replication a
  command source. The client then moves its own player at once, sends its input (`StandardCommand`s: move, look,
  eight buttons) to the host, and quietly corrects itself when the host's result differs (put back, inputs replayed; the
  motor's `visual` child slides back instead of jumping). It keeps its input arriving a couple of steps early by
  running its clock slightly faster or slower. The host's own player is driven the same way.

  ```java
  guestReplication.setCommandSource(new ActionCommandSource(engine.input()).setButton(1, "fire")); // 0 is "jump"
  hostReplication.setLocalPlayer(hostPlayer, new ActionCommandSource(engine.input()));
  // on the host, game code reads what the players do:
  if (player.get(CharacterMotor.class).pressed(StandardCommand.button(1))) shoot(player);
  ```

  **Other input and other movement:** what a command holds is up to the game. `StandardCommand` (the default) fits
  walking and most first- and third-person games; a game with other input writes a record implementing
  `InputCommand` and a `CommandCodec` for it, and sets it on both sides with `setCommandCodec`. Movement is a
  `PredictedMotor<C>`: `move(command, dt)`, `writePredicted`/`readPredicted` for the state the movement depends on,
  and `replayStep` for what the engine's systems do to it in a step (nothing, if `move` moves it itself).

  ```java
  record Steer(long tick, double viewTick, float wheel, float throttle) implements InputCommand {
    public Steer at(long t, double v) { return new Steer(t, v, wheel, throttle); }
  }
  host.setCommandCodec(STEER_CODEC);                           // the same on every guest
  class CarMotor extends PredictedMotor<Steer> { CarMotor() { super(Steer.class); } ... }
  ```

  **The shape of the world and teleports:** `setWorldSpace(space)` on both sides tells the replication how distances
  work (`WorldSpace.EUCLIDEAN` by default): copies blend along it, and corrections, lag compensation and
  `RelevanceFilter.byDistance(radius, space)` measure along it. `hostReplication.teleported(entity)`, in the step the
  game moved it (a respawn, a portal), makes copies go straight to the new place instead of sliding there; a client's
  own player is put there as well. `transform.shiftPrevious(offset)` keeps the drawing smooth when game code wraps an
  entity itself.

  The kits module has ready-made pieces built on these: `Wraparound` (a `WorldSpace` whose box wraps around at every
  face, arcade style), and `FlightCommand` with `FlightMotor` for ships that loop, roll and drift.

  ```java
  var space = Wraparound.cube(20);                             // engine.kits.wraparound
  replication.setWorldSpace(space);
  replication.setCommandCodec(FlightCommand.CODEC);            // engine.kits.flight
  Spawner ship = ctx -> {
    var e = new Entity("ship");
    var motor = e.add(new FlightMotor());
    motor.space = space;
    motor.brakeButton = FlightCommand.button(1);
    return e;
  };
  guestReplication.setCommandSource((tick, dt) -> new FlightCommand(tick, 0, 0, thrust, aim, buttons));
  ```

  **Hit tests as the shooter saw them** (lag compensation): `hostReplication.raycastAsSeenBy(clientId, origin,
  direction, distance)` moves the replicated entities back to where that client saw them when it gave its current
  command (at most 0.5 s, `setMaxRewind`), tests the ray, and puts them back.

  **Security:** connections are encrypted and authenticated by default (X25519 key agreement, AES-256-GCM, from the
  JDK): nobody on the way can read, change, replay or end them. `NetConfig.withPassword("...")` makes the host
  require a password (clients get `WRONG_PASSWORD`); it is never sent, it goes into the keys.
  `withEncryption(false)` turns it off (both sides must agree). The handshake's cookie and padded requests keep
  forged addresses from using the host to flood others.

  `NetConfig.forGame` only lets the same game and version connect (`forGame(engine)`: and the same networked
  plugins). A connection reports `rtt()`, `packetLoss()` and
  bytes per second. For tests, `LoopbackNetwork` connects servers and clients in memory with a clock you drive and
  chosen latency, jitter, loss and duplication.
- **Assets and user files:** `engine.assets()` looks in added directories, then on the classpath;
  `engine.userDirs().config()` / `.data()` are the platform's per-user directories; `Settings.load(file)` reads and
  safely writes a properties file of player settings.
- **Versions:** `Engine.VERSION` is the engine's version. The demo gets its own `app.version` from Maven by filtering
  `src/main/resources-filtered/application.properties`.

### Multiplayer quick start

The demo module has a small co-op game in `demo/src/main/java/game/net/`: players walk around an arena and ring a
bell, and the host counts the rings. It uses every piece a typical co-op game needs and nothing else, so it is a
good starting point to copy from. The classes, in the order to read them:

| Class | What it shows |
|---|---|
| `NetOptions` | reading `-Dgame.net=host\|join`, `-Dgame.netHost`, `-Dgame.netPort` |
| `CoopGame` | the `Game`: hosts or joins, the arena, a camera behind the own player, a HUD |
| `CoopWorld` | what host and clients build alike: the scenery and the spawners |
| `CoopHost` | the host: `ServerReplication`, spawning players, the host's own player, game rules, an RPC |
| `CoopClient` | a client: `ClientReplication`, its command source, handling the RPC |
| `Bell` | a `NetState` component: the shared score |
| `NetExampleTest` (`demo/src/test/java/game/net/`) | host and client in one test over `LoopbackNetwork` |

**1. Host and join.** One machine hosts, the others join. Both sides make their network object in `Game.init`, wrap
it in a replication and add that as a step hook (not the server or client itself):

```java
// host: listens on a UDP port; NetConfig.forGame(engine) only lets the same game, version and plugins connect
var host = new ServerReplication(engine, new NetServer(UdpTransport.bind(27015), NetConfig.forGame(engine)));
engine.addStepHook(host);

// client: connects to the host's address
var guest = new ClientReplication(engine,
    new NetClient(UdpTransport.open(), new InetSocketAddress(hostName, 27015), NetConfig.forGame(engine)));
engine.addStepHook(guest);
guest.client().connect();
```

`NetConfig.forGame` lets at most 8 clients connect (plus the host's own player); a ninth is refused with
`DisconnectReason.SERVER_FULL`. Change it with `NetConfig.forGame(engine).withMaxClients(16)` (1 to 4096) on the host.

Two mistakes a player makes are reported at once, before anything is sent, so the game can show them instead of a
stack trace: a host name that cannot be found makes `new NetClient(...)` on a `UdpTransport` throw an
`IllegalArgumentException` ("Cannot find host ...", and the transport is closed; other transports get the address as
it is), and a port that is already in use makes `UdpTransport.bind` throw an `UncheckedIOException`
with a `java.net.BindException` cause. The demo looks the name up and binds the port before the engine starts
(`CoopGame.fromOptions`), prints one line such as `Cannot find host no-such-host.invalid` or
`Port 27015 is in use` and exits with code 1:

```java
try {
  transport = UdpTransport.bind(port);
} catch (UncheckedIOException e) {
  show(e.getCause() instanceof BindException ? "Port " + port + " is in use" : e.getMessage());
}
try {
  client = new NetClient(UdpTransport.open(), new InetSocketAddress(hostName, port), NetConfig.forGame(engine));
} catch (IllegalArgumentException e) {
  show(e.getMessage());                                        // "Cannot find host <hostName>"
}
```

Try it with two terminals (or two machines: use the host's address for `game.netHost` and open UDP port 27015):

```bash
java -Dgame.net=host -jar demo/target/dist/demo.jar
java -Dgame.net=join -Dgame.netHost=127.0.0.1 -jar demo/target/dist/demo.jar
```

**2. Spawning.** The host decides what exists; clients only show it. Register the same spawners on both sides
(`CoopWorld.registerSpawners`); a spawner builds the entity, and the replication adds it to the scene, places it and
gives it a `NetworkIdentity` (`netId()`, `owner()`, `isMine()`, `isCopy()`). The host spawns, the clients get it:

```java
host.setListener(new NetListener() {
  public void connected(Connection c) {                          // a player joined: give it a character it owns
    host.spawn("player", spawnPoint, c.id());
  }
});
Entity bell = host.spawn("bell", new Vector3f(0, 0.6f, 0));       // owned by the host
```

Only the root entity travels. Children (meshes, a head) are the spawner's: it adds them to the scene itself and
removes them when the replication has removed the root (`CoopWorld.removeOrphans`). When a client leaves, the
entities it owned are despawned everywhere.

**3. Replicated state.** Positions and rotations of spawned entities are sent for you; clients show them about
0.1 s behind the host, smoothly. Anything else a client must see goes into a component implementing `NetState`;
only the host changes it:

```java
public final class Bell extends Component implements NetState {
  private int rings;
  public void writeState(BitWriter out) { out.writeVarInt(this.rings); }
  public void readState(BitReader in) { this.rings = in.readVarInt(); }
}
```

**4. Prediction.** A player is a `CapsuleCollider`, a `CharacterController` and a `CharacterMotor` on the root, with
the meshes on a child set as `motor.visual` and a head as `motor.head`. The client that owns it gets a command source;
it moves its player at once and sends its commands to the host, which moves the real one and corrects the client if
they disagree. The host's own player is driven the same way:

```java
guest.setCommandSource(new ActionCommandSource(engine.input()).setButton(1, "ring")); // button 0 is "jump"
Entity mine = host.spawn("player", spawnPoint(0));
host.setLocalPlayer(mine, new ActionCommandSource(engine.input()).setButton(1, "ring"));
```

Game rules run on the host and read every player's buttons from its motor, its own and the clients' alike:

```java
for (Entity e : host.entities()) {
  var motor = e.findOrNull(CharacterMotor.class);
  if (motor != null && motor.pressed(StandardCommand.button(1)) && near(e, bell)) {
    bell.get(Bell.class).ring();
  }
}
```

**5. RPCs.** One-off events are named calls, reliable and in order with spawns. The example's host tells every client
who rang the bell; a client calls the host the same way (`guest.rpc(entity, name, args)`), and the host checks
`call.isFromOwner()` before it acts on an entity:

```java
host.rpc(bell, "rang", new BitWriter().writeInt(owner));            // host -> every client
guest.onRpc("rang", call -> show(call.args().readInt() + " rang the bell"));
```

**6. Test it without a network.** `LoopbackNetwork` connects servers and clients in memory with a clock you drive,
so a test runs a host and clients as headless engines in one process (`NetExampleTest`):

```java
var time = new AtomicLong();
var network = new LoopbackNetwork(time::get, 7);
var hostGame = CoopGame.host(e -> new NetServer(network.open(27015), NetConfig.forGame(e), time::get));
var host = new Engine(config, hostGame);
host.startHeadless();
// ... the same for a client with network.open(), then each step: time += step; host.runTicks(1); guest.runTicks(1);
```

Then read the **Networking** part of [Structuring a game](#structuring-a-game) for bandwidth, relevance, other input
and movement, lag compensation and security, and `docs/design/networking.md` for how it works inside.

## Features

- **Rendering:** GL3 core forward renderer into an HDR target, then screen-space ambient occlusion (it darkens only
  the ambient and sky light, which the opaque pass writes to a second target), bloom, ACES tone mapping and FXAA; linear
  lighting (colour textures and colours are sRGB, data maps are linear). GPU-instanced draw calls batched by (mesh,
  material), frustum culling (sphere, then box for long or flat objects), occlusion culling of static geometry, up to 8
  lights (directional, point and spot), up to 4 cascaded shadow maps with soft edges and cascade blending for the first
  shadow-casting directional light, shadows for up to 4 point or spot lights (a point light uses a cube, a spot light
  one map; maps whose light and casters did not change are reused), weighted blended order-independent transparency
  (or back-to-front sorting), alpha cut-outs (with matching holes in the shadows), points. A sky behind the scene
  (`RenderSettings.sky`: a procedural gradient with a sun disc, or an equirectangular HDR image) that also lights it:
  image-based lighting baked once on the GPU (diffuse irradiance, GGX-prefiltered reflections per roughness, split-sum
  BRDF table), with intensity and rotation settings. Local `ReflectionProbe`s capture the scene into cube maps
  (blurred per roughness like the sky); inside their boxes surfaces take box-projected reflections and ambient light
  from them instead of the sky, so rooms reflect their own walls and are not lit by the open sky.
- **Particles:** `ParticleEmitter` components spawn camera-facing quads by rate or in bursts, inside a sphere and a
  cone, with acceleration, drag, size, colour and spin over their life, texture atlases (animated or one random frame
  each), additive or alpha blending (sorted back to front) and soft edges where they meet geometry; simulated at the
  fixed step in flat arrays, spread along the emitter's path when it moves, in world or local space, and drawn with
  one instanced call per emitter. Smoke and dust can be lit (`lit`: the lights and the ambient or sky light at the
  emitter), and particles can collide with the physics world (`collider = physics.particleCollider(scene, mask)`):
  they bounce with `bounce` and `collisionFriction`, or die where they hit.
- **Materials:** Blinn-Phong or physically based (GGX, metallic/roughness, glTF-style metal-rough maps); colour or
  texture, tangent-space normal maps (meshes carry tangents with handedness, so mirrored uvs work), specular maps,
  emissive colour and maps, height maps with parallax occlusion mapping, uv scale/offset and clamping; with a sky,
  physically based materials reflect it (blurrier when rougher) and every material takes its ambient light from it.
- **Models:** OBJ with MTL: `Ka Kd Ks Ke Ns Ni d Tr illum`, the PBR extension (`Pr Pm map_Pr map_Pm`), `map_Kd map_Ks
  map_Ke map_d`, `map_Bump`/`bump`/`norm` (normal maps, or grey bump maps that are converted), `disp`/`map_disp`
  (height), texture options `-s -o -clamp -bm`; one part per `usemtl`. glTF 2.0 (`.gltf` with embedded or external
  data, `.glb`): node hierarchy, meshes, metallic-roughness materials with base colour, metal-rough, normal and
  emissive textures, alpha modes, skins and animations (`ResourceManager.gltf(path).instantiate(scene)`). Generated
  meshes: cube, quad, sphere, points, and shape specs such as `cube:0.5` that scene files can refer to. Levels of
  detail: `MeshRenderer.addLod(distance, mesh)` switches to coarser meshes with the camera distance (times
  `RenderSettings.lodBias`, `-Dengine.lodBias`), `cullDistance` stops drawing far away, and `MeshSimplifier` makes
  coarser meshes by vertex clustering (keeping hard edges apart).
  Radiance `.hdr` images (`HdrLoader`) for skies.
- **Animation:** keyframe tracks (step, linear with 16 easing curves, slerped rotations, cubic splines) for transform
  properties of an entity or its named descendants and for any float values (material colours, volumes...), as
  clips played by an `Animator` with layers: play, cross-fade, blend at a weight, tween; loop, once, ping-pong.
  Skeletal animation from glTF with GPU skinning (four weights per vertex, joint matrices in a texture buffer, in the
  scene and shadow passes).
- **Sound:** OpenAL through JOAL, or silence when there is no device. `AudioSource` components (2D or positioned,
  volume, pitch, loop, three distance curves, min/max distance, priority, play/pause/stop, play on start) and an
  `AudioListener` (or the camera), Doppler from rigidbody velocities, one-shots (`engine.audio().play(clip, pos)`),
  mixer buses (master, music, effects, UI), a voice limit with priority- and loudness-based stealing (sounds without
  a voice keep time and come back), impact sounds scaled by the collision impulse (`ImpactSound`). Effects through
  OpenAL's EFX: `ReverbZone`s (boxes with a reverb preset, a wet mix and an optional low-pass that muffles everything
  heard inside, e.g. under water) give positioned sounds the acoustics of where the listener is, and sounds behind
  solid colliders are muffled and quieter (occlusion by physics rays from the listener, smoothed; `AudioSource.
  occlusion` turns it off per source). WAV/AIFF/AU and
  Ogg Vorbis (JOrbis), long music streamed from the compressed file.
- **Scenes and prefabs:** entities, their hierarchy and components saved to and loaded from JSON
  (`SceneSerializer`); materials, animation clips and skins are shared by index and resources referred to by key;
  animators keep their clips and the layers playing (clock, speed, weight, fade) and sound sources whether they play
  and where, so a saved glTF instance moves on where it was; any component with public
  fields can opt in with one line (`FieldSerializer`), others with a `ComponentSerializer`. A `Prefab` is such a file
  used as a template, instantiated as often as needed (the instances share materials, so they still batch).
- **UI:** immediate-mode drawing with any number of fonts (any installed or logical Java font, proportional or fixed,
  glyphs rasterized on demand at the size they are drawn, so any character the font has works and scaled text stays
  sharp), clipping, and immediate-mode widgets (`engine.ui.Gui`): panels, labels, buttons, checkboxes, sliders,
  single- and multi-line text fields (cursor, selection, Home/End, arrows, Ctrl+A, copy/cut/paste with Ctrl+C/X/V
  through the system clipboard or an in-memory one when headless), text areas that wrap long lines at word
  boundaries (visually only: Up/Down, clicks and selection follow the wrapped lines, the area scrolls vertically;
  `textArea(label, value, lines, false)` keeps one unwrapped, sideways-scrolling line per line break), word-wrapped
  paragraphs, scroll regions, rows;
  Tab/Shift+Tab focus navigation with Space/Enter to press. `gui.panelHeight(title)` is a panel's height as laid
  out in the last frame (`-1f` before it was drawn once) and `gui.panelTitleHeight()` its title bar, to place panels
  by their size.
- **Physics:** box, sphere, capsule and cylinder colliders, convex hulls of point clouds (quickhull with a vertex
  cap, the solid's own mass and inertia; contacts with any other shape through GJK/EPA and clipped face manifolds),
  triangle-mesh colliders for static or kinematic level geometry (BVH, one- or two-sided), heightfield colliders for
  terrain (only the heights are kept, the same surface as the terrain's mesh), compound bodies (several
  colliders on one rigidbody, with the combined centre of mass and inertia), rigidbodies (gravity, restitution,
  friction, rotation, kinematic bodies), ball (with swing cone and twist limits, for ragdolls), hinge (with motor and
  angle limits that can bounce or give) and distance (rod, rope, range) joints that can break, continuous collision for fast bodies (`Rigidbody.continuous`),
  multi-point contact manifolds solved as a block with friction at their centre, warm-started impulses and
  speculative contacts (40-crate stacks stand), moving platforms (kinematic or static colliders moved by code carry
  what rests on them), triggers, enter/exit `CollisionEvent`s, grid broadphase, sleeping, parented bodies,
  grid-accelerated `raycast`, `sphereCast`, `capsuleCast`, `overlapSphere` and `overlapCapsule` queries (the casts
  are exact for every shape: conservative advancement on the GJK distance; `syncQueries` makes them see colliders
  moved since the last step), collision layers (`Collider.layer`, `setLayersCollide`, query filters by layer mask
  with `PhysicsSystem.solid(mask)`), `Camera.viewRay` for picking.
- **Characters:** `CharacterController` walks a capsule by sweeping it (collide and slide, creases, step up ledges,
  slope limit, ground snapping down slopes and steps, jumps with coyote time, ceilings, slides down slopes too steep
  to stand on in the air at the same speed at any frame rate), rides moving and turning
  ground, pushes dynamic bodies by its mass, is pushed out of things that move into it, and is a collider other bodies
  rest on. `FirstPersonController` walks with it when the entity has one (pitch on a `head` child) and flies
  otherwise.
- **Terrain:** a `Heightfield` (from a function, an image or the built-in fractal noise `Heightfield.fbm`) becomes
  chunked `Terrain` entities: smooth-normal meshes in metres-based uvs for tiling textures, coarser levels of detail
  every second and fourth sample with skirts against cracks, and full-detail `HeightfieldCollider`s, so physics,
  character controllers and navigation walk on it. `SplatMap` turns height and slope rules (`SplatRule`) into an RGBA
  weight map for up to four texture layers, which `Terrain.Settings.splat` blends with a built-in splat shader.
- **Navigation:** `NavGrid` bakes where an agent of a given radius, height, step and slope can walk from the static
  colliders (up to four floors per cell, so bridges and storeys work), finds paths with A* (no corner cutting) and
  straightens them; regions can be baked again and cells blocked at run time. Walkable floors are labelled into
  connected regions (again once after a rebake or `setBlocked`), so a goal that cannot be reached (a roof without
  stairs, an island) is answered at once instead of by a search over the whole grid, and `isReachable(from, to)`
  asks that without planning a path, e.g. to skip such targets before `setDestination`. Steps between floors work
  both ways (an agent that can step down can step back up), so `isReachable` is true exactly when `findPath` finds
  a path, in either direction. A position with an
  infinite or NaN coordinate, or far outside the grid, gets the "nothing there" answer at once (empty path, false,
  null, NaN), so a physics body that flew off cannot freeze the game as a target. A `NavAgent` walks its
  entity along the path, through its `CharacterController` if it has one, and plans again when the goal moves or it
  gets stuck.
  Agents of the same grid step around each other (`avoidOthers`, on by default): each picks the sampled velocity that
  stays clear of its nearest neighbours longest while turning least, never comes closer to another agent than their
  `radius`es together and, once it stands on a walkable cell, never steps off the walkable cells (every update
  checks where its step ends, also with no neighbour near; a `CharacterController` can still be pushed by physics,
  e.g. by another capsule); neighbours come from buckets, not an all-pairs loop. Its feet are on the floor (for a
  `CharacterController`, its capsule's lower end less the `skinWidth` it hovers). On stairs a step may also go down
  more than a step height, at most two, onto a floor within a step height of the waypoint it heads for, where a stair
  step next to both cells bridges the drop (as the grid's links do), so a capsule walking down stairs can step off the
  side of a step onto its path instead of standing on the step; a ledge with no step beside it, such as the open side
  of a walkway, is never stepped off.
  Avoidance is per `NavGrid`: agents on different grids ignore each other. Agents sent to the same spot gather round it:
  one that comes within `stopDistance` of an agent that already arrived there has arrived too, instead of circling it;
  one stuck next to the group for `stuckTime` joins it too when the group stands on the waypoint it heads for (or round
  it on its last leg), so a group arriving in single file round a wall end gathers round the spot instead of stopping as
  a queue. Agents sent to spots packed close together (such as a squad's spots 0.8 m apart: nearer than one and a half
  times the two radii, 0.9 m with the default sizes) stop on their own spot, not on the centre of its grid cell where
  they would stand in a neighbour's way. One whose spot is shut out by neighbours that arrived first joins them once
  stuck for `stuckTime`: within its diameter and twice `stopDistance` of its spot (1.0 m with the default sizes) if they
  leave it no room on the spot, within two diameters and `stopDistance` (1.4 m) if they stand all round it with every
  gap narrower than itself (it cannot get nearer than about 1.3 m then), or after twice `stuckTime` if others round
  their spots keep it from the gap. So `hasArrived()` can be true up to 1.4 m from the spot; check the distance too if a
  game needs the agent on its spot. An agent pushed round a corner by the others plans again once it cannot walk
  straight to its next waypoint from a walkable cell (at most once per `stuckTime` for the same waypoint, and not within
  a quarter of `stuckTime` of its last plan; walking back along that plan is no progress, so the watchdog still asks a
  group for room). An agent stuck among agents that stand still plans a short detour round them on a
  fine lattice (every straight leg is checked against each cell it crosses, so it does not cut the corner of a
  wall's margin, and it never ends behind a wall it cannot see its path through), and one leaving a group it
  gathered with that is shut in asks the agents of that group in its way to step aside (a little, staying arrived);
  newcomers never make a group move. Set `avoidOthers = false` for the old behaviour of walking the path as if alone.
- **Loop:** fixed-timestep updates with render interpolation between the last two steps.
- **Input:** keys, mouse, text and up to four gamepads (JInput; radial stick and trigger dead zones, connect and
  disconnect, rumble where JInput finds motors), with actions bound to keys, gamepad buttons and gamepad axes at
  once; bindings can be listed, changed, written as text (`W, UP, pad:Y`) and saved in `Settings`
  (`saveBindings`/`loadBindings`), and a `Rebinder` binds the next key or button pressed (for a controls menu); a
  first-person controller that takes both.
- **Hot reloading and profiling:** with `Engine.setHotReload(true)` the asset directories are watched; changed
  shaders are compiled again (one that does not compile keeps its old version), textures and OBJ meshes loaded again
  in place, and `Engine.onAssetChanged` listeners hear of every changed path (to reload a level or a prefab). Shader
  files in an asset directory replace the built-in ones of the same path; a changed library file (`.glsl`) recompiles
  every shader that includes it. `Engine.profiler()` times every system, the
  game's update and rendering per frame over the last 240 frames; games add sections with `begin`/`end`. F3 shows a
  frame-time graph and the slowest sections.
- **ECS, message queues, resource caching, screenshots** (see below).

## Performance notes

Measured on a desktop PC with unit-test style benchmarks (single thread, no GPU):

| Case | Before | After |
|---|---|---|
| Physics step, 800 crates spread over a field | 70 ms (all pairs) | 2.4 ms (grid), 1.3 ms when all are asleep |
| Raycast among 800 crates | 58 µs (every collider) | 2.4 µs (walks the grid cells along the ray) |
| Culling 50,000 objects | 4.3 ms | 0.09 ms when they are marked static |
| Culling 10,000 objects | 0.46 ms | 0.07 ms when they are marked static |

Animation, audio and gamepad polling do not allocate per step; skinning costs one texture-buffer upload and one
draw call per skinned renderer (they are not instanced), all other meshes stay instanced.

Warm starting and speculative contacts cost about 7 % more per awake physics step; in exchange a 12-crate stack stands
without sleeping (it fell over before) and a 20-crate stack comes to rest. Solving each contact manifold as one block
(instead of point by point) and its friction at the centre removed the sideways creep of tall stacks and made the
awake step about a third faster (800 awake crates: 5.2 ms → 3.5 ms in the CI container). Sixty bodies on a
3,200-triangle mesh collider step in 0.9 ms; its BVH is only rebuilt when the mesh moves. Convex shapes cost more
than boxes: 400 awake bodies resting on a box step in 2.7 ms as boxes, 5.8 ms as cube-shaped convex hulls and 7.7 ms
as cylinders (CI container).

The post-processing passes (bloom, tone mapping, FXAA, OIT composite) each touch every pixel once; they are cheap on
a GPU but dominate on a software renderer. The sky's lighting is baked once (about 0.25 s on Mesa's llvmpipe, again
only when the sky's image or colours change); after that a sky costs one pass over the background pixels and three
texture reads per lit pixel, about 15 % of a frame on the software renderer. Local shadow maps are re-rendered only when their light or a caster in
range changed, so a scene with still lights and sleeping bodies renders its point and spot shadows once.

How it works:

- `PhysicsSystem` pairs colliders through a uniform grid over their bounding spheres; colliders much larger than a cell
  (ground planes) are tested against everything. The cell size adapts to the size of the moving bodies. Bodies that
  rest on something for half a second fall asleep and are woken by moving bodies, by losing their support, by code that
  moves them or sets their velocity, or by `Rigidbody.wakeUp()`. Queries reuse the grid of the last step.
- Contacts are cached per collider pair; the next step starts from the impulses they ended with (matched by position),
  and pairs up to 2 cm apart are solved as speculative contacts, so resting contacts survive small bounces.
- `RenderQueue` (backend independent) computes each renderer's matrices once per frame, reuses them for objects that did
  not move since the last fixed step, and culls renderers marked `setStaticGeometry(true)` through a persistent grid,
  visiting only the cells inside the camera's (or light's) bounding box. Moved static renderers are found through
  `Transform.trackChanges()`, so only frames after a change look at them again. The GL backend draws the box of every
  visible static cell with an occlusion query after the opaque pass and skips cells that were hidden in the last
  frame; results are read a frame later, so the CPU never waits for the GPU.
- Models carry a per-instance normal matrix, so the shader does no matrix inversion, and the renderer reuses its lists,
  buffers and matrices every frame. Shadow casters with cut-outs use their own program, so every other caster keeps
  early depth testing.
- Contacts with a triangle mesh are found per triangle (through the mesh's BVH) and cached per triangle, so warm
  starting works on meshes too. Joints are solved together with the contacts; their drift is corrected by moving the
  bodies in extra position rounds rather than by a velocity bias, so chains come to rest and sleep. Angle limits are
  one-sided speculative rows of the same solver (a body may swing up to a limit within the step, but not past it),
  corrected in the same position rounds, and warm-started like the rest. Continuous
  collision sweeps a sphere inside each fast body through the grid and stops it at the first hit.
- `Transform` matrix queries are allocation-free (per-thread scratch), and `Scene.components(Class)` is cached until
  entities or components change.

## Architecture

| Package | Purpose |
|---|---|
| `engine.core` | `Engine` (window, GL loop or headless loop, lifecycle, pause, step numbers, window options, screenshots, hot reloading), `Game` (your entry point), `EnginePlugin`/`EnginePlugins` (optional functionality), `GameState`/`GameStates`/`LevelState` (screens and levels), `StepHook`, `FixedTimestep`, `EngineConfig`, `UserDirs`, `Settings` |
| `engine.ecs` | `Entity`, `Component`, `Transform` (hierarchy + interpolation + change tracking), `Scene` (deferred add/remove, cached queries), `ISystem` |
| `engine.render` | Backend-agnostic: `RenderBackend` (and `NullRenderBackend`, which draws nothing), `RenderSettings`, `RenderQueue`, `GpuMesh`/`GpuTexture` handles, `TextureOptions` (sRGB, clamp, mipmaps), `Material` (with custom shaders and `ShaderParams`), `PostPass`, `MeshRenderer` (+ levels of detail, `MeshSimplifier`), `ReflectionProbe`, `ParticleEmitter`/`ParticleCollider`, `Skin`, `Camera`, `Light`, `Sky`/`HdrImage`, `Overlay`/`UiCanvas`/`UiFont`, `FontAtlas`, `ShadowMath` |
| `engine.render.gl` | The OpenGL implementation of `RenderBackend` (shaders, instancing, skinning, shadow maps, occlusion queries, particles, sky and image-based lighting, post-processing, UI batching) |
| `engine.animation` | `Track`, `Easing`, `Channel`, `AnimationClip`, `Animator` (layers, blending), `AnimationSystem` |
| `engine.audio` | Backend-agnostic: `AudioBackend`, `AudioClip`/`AudioVoice` handles, `AudioSource`, `AudioListener`, `ImpactSound` (+ `ImpactSoundPlugin`), `AudioMixer`/`AudioBus`, `Rolloff`, `VoiceAllocator`, `AudioSystem`, `NullAudioBackend` |
| `engine.audio.al` | The OpenAL (JOAL) implementation of `AudioBackend` (buffers, sources, streaming) |
| `engine.serialization` | `Json`, `SceneSerializer`, `Prefab`, `ComponentRegistry`, `ComponentSerializer`/`FieldSerializer`, `SerializationContext` |
| `engine.ui` | `Gui`: immediate-mode widgets on any `UiCanvas`; `TextEdit` (text editing model), `Clipboard` (system or in-memory), `TextWrap` |
| `engine.resources` | `Assets` (asset directories, then the classpath), `AssetWatcher` (changed files), `ResourceManager` (cached meshes/textures/models/sounds, generated resources, keys for scene files, scopes that release a level's resources), `ObjLoader`, `MtlLoader`, `GltfLoader`/`GltfModel`, `ImageLoader` (ImageIO), `HdrLoader` (Radiance `.hdr`), `AudioLoader`/`VorbisDecoder`, `NormalMaps` (height field to normal map), `Model` |
| `engine.spatial` | `SpatialGrid` (used by physics, physics queries and static-geometry culling) |
| `engine.input` | `InputListener` (window thread), `InputState` (polling, key and gamepad bindings, mouse, typed text), `GamepadState`/`Gamepad` (layout, dead zones), `GamepadBackend`, `FirstPersonController`, `FirstPersonInputPlugin`, `MouseReleasePlugin` |
| `engine.input.jinput` | The JInput implementation of `GamepadBackend` |
| `engine.net` | `NetServer`, `NetClient`, `Connection` (reliable and unreliable messages over UDP), `NetConfig` (encryption, password), `NetListener`, `ConnectionFilter`, `DisconnectReason`, `BitWriter`/`BitReader`, `Quantize`, `Transport` with `UdpTransport` and `LoopbackNetwork` (with an `Interceptor` for tests) |
| `engine.net.replication` | `ServerReplication` (host) and `ClientReplication` (clients): spawning by type with `Spawner`, `NetworkIdentity`, snapshots of transforms and `NetState`s, interpolation, RPCs (`RpcHandler`); prediction with `InputCommand` (`StandardCommand`, or the game's own with a `CommandCodec`), `CommandSource`/`ActionCommandSource` and a `PredictedMotor` (`CharacterMotor`, or the game's own); `CopyHook`s for copies; `WorldSpace` and `teleported`; `RelevanceFilter`; lag compensation (`raycastAsSeenBy`) |
| `engine.messaging` | Thread-safe message queues (`send` is immediate, `post` is delivered on the next update) |
| `engine.physics` | `Rigidbody`, `BoxCollider`, `SphereCollider`, `CapsuleCollider`, `CylinderCollider`, `ConvexHullCollider`, `MeshCollider`, `HeightfieldCollider`, `BallJoint`/`HingeJoint`/`DistanceJoint`, `Narrowphase`, `ShapeTests`, `ConvexTests` (GJK/EPA), `CharacterController`, `ShapeCast`, `PhysicsSystem` (+ ray, shape casts, overlaps, layers) |
| `engine.terrain` | `Heightfield` (heights, interpolation, normals, noise, images), `Terrain` (chunk meshes, levels, colliders, splat layers), `SplatMap`/`SplatRule` (layer weights by height and slope) |
| `engine.navigation` | `NavGrid` (baked walkable grid, A*, path straightening, blocking, connected regions and `isReachable`), `NavAgent` (path following, local avoidance between agents) |
| `engine.debug` | `DebugOverlay` (F3 text and frame graph) with `DebugOverlayPlugin`, `Profiler` |
| `engine.kits.*` (kits module) | `flight`: `FlightCommand`, `FlightMotor`; `wraparound`: `Wraparound`; `toon`: `ToonShading`, `ToonPlugin` (and `shaders/kits/`) |
| `game` (demo module) | Demo scene (`DemoGame`, `Main`) |

Everything — fixed-step update, message dispatch, rendering — runs on the GL thread, so scene state needs no locks.
Only window events cross threads, via `InputState` and `IMessageService.post`.

The game, ECS, physics and resource code only see `RenderBackend`, `AudioBackend` and opaque handles; they never
touch GL or AL types. `Engine` itself is the JOGL platform layer (window, event loop) and picks the backends: OpenAL
if a sound device opens (else the silent `NullAudioBackend`), JInput for gamepads if it loads. Replacing OpenGL means
writing another `RenderBackend` and a platform class instead of `Engine`'s window code that feeds `InputState` (its
writers are public, gamepads included).

Writing a game: implement `Game.init`, build entities (`new Entity().add(new MeshRenderer(...))`), add them to
`engine.scene()` (effects: `entity.add(new ParticleEmitter())`, then set its fields), register extra `ISystem`s with
`engine.addSystem` and HUD code with `engine.addOverlay`. Entities with
a collider and no `Rigidbody` are static; add a `Rigidbody` to make them move, several colliders to give it a compound
shape, a joint (`link.add(new BallJoint()).setWorldAnchor(point)`, with `connected` set to the other entity or left
null for the world) to tie it to something; `setWorldAxis` plus `coneAngle`/`limitTwist` (ball) or `limit` (hinge)
bound how far it turns. For a sky, set `engine.backend().settings().sky = Sky.procedural()` (or
`Sky.image(HdrLoader.load(stream))`). Mark scenery that rarely or never moves with `MeshRenderer.setStaticGeometry(true)`; if it does move, the engine
notices at the next fixed step (call `invalidate()` to apply it in the same frame). For menus and tools, create a
`Gui` and call its widgets from an overlay; `engine.setClickCapturesMouse(() -> !gui.wantsMouse())` keeps clicks on
widgets from grabbing the mouse. To keep a panel on screen (or centre or anchor it), place it by the height it was
laid out with in the last frame:

```java
float h = gui.panelHeight("Options"); // -1f until the panel was drawn once
if (h < 0) {
  h = gui.panelTitleHeight();         // first frame: just the title bar
}
gui.beginPanel("Options", x, Math.max(0, Math.min(y, screenHeight - h)), 240);
```

Sound: `entity.add(new AudioSource(res.sound("audio/hum.ogg"))).playOnStart = true`,
or `engine.audio().play(clip, position)` for one-shots. Animation: `entity.add(new Animator()).play(clip)`, or
`res.gltf("models/hero.glb").instantiate(scene)` and play its clips by name. Saving:
`new SceneSerializer().save(scene, engine.serialization(), path)`; prefabs: `Prefab.load("prefabs/x.json", serializer)
.instantiate(scene, engine.serialization(), position, null)`.

## Known limitations

- Developed on Windows with an NVIDIA GPU; Linux is tested (CI runs the demo on Mesa's software OpenGL with GL error
  checking). macOS is untested.
- Mesh colliders are for static or kinematic geometry: two meshes never collide with each other, and a rigidbody with
  a mesh collider gets no mass from it (use a convex hull for dynamic bodies of that shape; concave bodies need a
  compound of hulls, there is no automatic decomposition). Cylinder edges are rounded by up to a centimetre in
  contacts, and a hull stops at its vertex cap (an inner approximation). Hinge limits are angles in -180..180 degrees
  (no multi-turn limits) and a ball joint's cone is circular. Continuous collision sweeps the largest sphere inside a
  body, so a fast box can still clip a corner, and it stops the body at the first hit instead of solving the rest of
  the step. A `CharacterController` stays upright (it turns only about Y), takes the ground's motion at the point it
  stands on but not its turn, and is seen by bodies as a static collider moved by code, so it pushes them only
  through `mass`, while bodies that run into it meet an immovable wall. Its `restore(State)` in the air does not hold
  the steep-slope slide speed, so a replay (prediction) from a state saved in the air can be off until it lands. Saved
  away from the slope after a slide (for example after sliding off its end), it loses the slide speed, with or without
  walk input: the replay drifts by roughly the lost horizontal slide speed times the time since the save, so the error
  grows with how long and fast it slid (0.2 s after the save, worst of 30, 60 and 144 Hz: with no input, after sliding
  off a plain 60 degree slope 3 / 6 / 10 / 16 m long, about 0.68 / 0.93 / 1.27 / 1.61 m; up to 1.09 m in a
  slope-roof wedge). Holding the slide speed in
  `State` is planned in #124. Within about 0.1 m of a steep surface whose edge or end turned the walk (the side end of
  a steep slope, the end of a slightly leaning wall) it can take the turned walk for slide speed the first run did not
  have (within 0.2 s up to about 0.13 m beside an 85 to 88.9 degree face, up to about 0.38 m at 30 Hz at a 76 to 84
  degree face, up to about 0.7 m at 30 Hz and 0.5 m at 60 and 144 Hz at the side end of a 50 to 75 degree slope).
  Game code that sets `velocity.y` upward during a slide can add up to about 0.027 m. A state saved on the ground
  replays exactly.
- Heightfield colliders: a `HeightfieldCollider` has no holes, no per-cell materials and no changing of heights after
  it is made, is not saved in scene files, belongs on static entities (not on moving rigidbodies) and never collides
  with a mesh or another heightfield.
- Terrain splatting blends at most four layers with one colour texture each: no normal or roughness maps per layer,
  no triplanar mapping (steep slopes stretch the layers), and every chunk of a terrain shares one material. More
  needs a shader of your own (see Terrain splatting). Terrain chunks are generated meshes without resource keys, so
  scene files leave them out: build the terrain again when loading. Each `Terrain.build` uploads new chunk
  meshes and, with a splat, a new splat map (columns x rows x 4 bytes, 1 MB for 512 x 512 samples); rebuilding a
  terrain does not free the old ones, they stay in GPU memory until `ResourceManager.dispose()`. Build a terrain once,
  or build it inside a `ResourceManager.openScope()` and close that scope (after removing the terrain's entities)
  before building it again; there is no release of a single mesh or texture.
- Navigation grids are 2.5D: walkable heights are sampled at cell centres (a cell is walkable if its centre is and
  the agent fits there), so narrow gaps smaller than a cell may close, and jumps or drops are not links in the graph.
  Baking is synchronous and costs about a millisecond per 40 cells (about 1.5 s for the demo's 240 x 260 cells over
  the field and the hills, the first bake of the run in the cloud container). Agent avoidance is local steering among
  agents only (not dynamic bodies or the player): agents can still block narrow passages,
  a spot taken by an agent that is not gathered there (one sent elsewhere, or with no
  destination) is still out of reach, agents meeting at a point gather in arrival order rather than in a formation,
  and a dense crowd may wait or re-plan rather than flow. A gathered group keeps counting as gathered when the agent
  on the goal leaves (a newcomer stops next to the group, not on the free goal). Agents only make room for one of
  their own group leaving it, not for others passing or coming in, and only two deep (one asks one more); one shut in
  by agents that do not avoid, by agents of another group or by more than that waits until they move. Getting out of
  a gathered group can take several seconds (up to about 10 s for the agent on the goal of a group of 12). A detour
  round standing agents is searched in windows at most 38.4 m across (less with grid cells under 0.2 m), centred
  between the agent and the point 3 m along its path where it rejoins it: a row of standing agents across its way
  (for example from a wall) that reaches up to about 18 m sideways past the agent is walked round (measured: 18.3 m
  arrives, 18.9 m does not), also round the other end of a short wall when that way is shorter; an agent keeps to
  a way that first leads away from its destination while it gets along it. Past a longer row the agent waits until
  they move (at the point nearest its way that it found), and searches the wide windows again only after 2, 4, then
  every 8 times `stuckTime`.
- At most 8 lights per frame in a forward renderer; only the first directional light has cascaded shadows and at most
  4 point or spot lights cast shadows. Reflection probes need a sky (they replace its light), are captured once
  (or every `refreshFrames`), at most one per frame, see only opaque surfaces, and at most four apply per frame
  (the nearest to the camera); their diffuse light is the roughest reflection level, not a separate irradiance map.
  Ambient occlusion is screen-space only: it sees what is on screen and fades out from 30 to 60 m.
- Occlusion culling only skips static geometry, in whole grid cells, and is one frame late: an object coming out from
  behind a wall can appear a frame after it should. A moved static renderer is re-registered at the next fixed step,
  so it can be drawn at its old place for a frame unless `invalidate()` is called. Order-independent transparency is
  an approximation: overlapping layers of very different opacity blend a little differently from exact sorting.
- Lit particles take one light value per emitter (at its centre, without shadows) and cast no shadows; colliding
  particles cost a ray per particle and step. Particles are drawn after all other transparent
  surfaces, so a particle behind a glass pane is not dimmed by it. Alpha particles are sorted per emitter and the
  emitters by their centres, so two smoke clouds that overlap can sort wrongly.
- The UI has no input method support. In a wrapping text area Home and End go to the start and end of the line
  between line breaks, not of the wrapped (visual) line.
- Sound: positioned sounds should be mono (OpenAL does not pan stereo clips). A streaming clip that loses its voice
  starts from the beginning when it gets one again (whole clips resume where their clock is). One reverb at a time
  (the zone the listener is deepest in; zones do not blend their presets), occlusion is all or nothing per ray (no
  partial or diffracted paths), and backends without EFX (the silent one, OpenAL without the extension) play
  everything dry. Impact sounds estimate the impulse from the body's change of velocity in the step the contact
  began. Without a sound device the ALSA library may print a few lines while OpenAL looks for one.
- Gamepads: JInput finds pads at start-up and on a rescan (window focus or `Engine.rescanGamepads()`), not the
  moment they are plugged in; buttons are mapped by name for Xbox-style pads and guessed for others. Rumble goes
  through JInput's rumblers, which many pads and platforms do not offer (`GamepadState.canRumble()`); gamepad axis
  bindings are not part of the saved text. On
  Linux the user needs read access to `/dev/input/event*`.
- Scene files keep resources by key: meshes and textures generated without a key (`res.mesh(data)`) are left out,
  and generated ones with a key must be generated again before loading. Animation channels with a custom target
  (code) are not saved, nor are one-shot sounds (`engine.audio().play`).
- glTF: no morph targets, sparse accessors, cameras, lights, texture transforms or occlusion maps; only the first uv
  set; the file's tangents are recomputed. Skinned meshes are culled with a generous sphere around their bind pose
  and are drawn one by one.
- Hot reloading covers shaders, textures and meshes loaded by path; textures derived from several files (bump maps
  converted to normal maps, combined metal/roughness, alpha masks), OBJ models with their materials, glTF models and
  sounds are not reloaded (listeners can rebuild them). On macOS the JDK polls for file changes, so they take a few
  seconds to show.
- MTL statements the renderer has no use for (`Ps`, `Pc`, `aniso`, reflection maps) and the texture options other than
  `-s -o -clamp -bm` are ignored; one uv transform is used for all of a material's maps.
