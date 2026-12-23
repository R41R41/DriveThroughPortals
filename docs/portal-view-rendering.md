# Portal view rendering (the "other side" of a portal)

Both Minecraft versions draw the world behind a portal the same way: a second, complete `LevelRenderer` draws the
destination into a texture, and a quad ("pane") on the portal plate pastes that texture over the picture. This replaces
the old OpenGL-direct renderer (`client/render/**`, kept in the tree but no longer compiled).

## Per frame

1. **Select panes.** Every linked portal in the player's dimension that is within `range` blocks and inside the view
   frustum, nearest first. The nearest `panes` of them get a live view, the rest a flat colour.
2. **Virtual camera.** `PortalViewMath.compute(entrance, exit, cameraPos, viewRotation)`: the camera is moved by the
   portal transform (rotation about the plate centres plus the half-turn through the plate), so `view_B = view_A * R^T`.
3. **Oblique near plane.** `ObliqueClip.apply` puts the near plane on the exit plate (Lengyel). It works for standard and
   reversed Z and for `[-1,1]` and `[0,1]` depth ranges (26.x uses reversed Z with `[0,1]` on Vulkan). Within 0.3 blocks of
   the plate the plain projection is used and a cover quad (`PaneGeometry.nearPlaneCover`) fills the hole that the
   plate would otherwise get when it is nearer than the near plane, so crossing shows no jump.
4. **Render.** The destination `LevelRenderer` draws into the view's `TextureTarget`. The sky uses the plain projection,
   everything from the main pass on uses the oblique one (an extra frame-graph pass switches the projection).
5. **Paste.** After the main level render (so after a shader pack's final pass) and before the hand, each pane is drawn
   as a quad on the plate. The fragment shader reads the view texture at `gl_FragCoord.xy / ScreenSize`, so the view
   needs no texture coordinates. Panes without a live view (not loaded, shader pack, failure, over the pane limit) are a flat
   colour of the destination dimension's sky/fog (`DimensionFallback`), never black.

Same dimension: the destination is the player's own level. Other dimension: `PortalWorlds.get(dimension)`; `null`
gives the flat colour. Same dimension but too far away to be loaded: `PortalWorlds.far(exit)`, a copy of that part which the server
sends under a name of its own (`RemoteKey`, at most 3 per player, the nearest portals first).

The terrain of a view ends at `/portalview distance`, but its sky and fog colours are worked out with the real render distance. With the
short one the sky behind the portal had another colour than the sky around it, and it jumped when the player came out.

## Entry points

| | 26.4.1 | 1.21.11 |
|---|---|---|
| client entry | `client/view/v26/PortalViewClient26` | `client/view/v121/PortalViewClient121` |
| view system | `PortalViews26`, `ViewSlot26`, `PaneDrawer26` | `PortalViews121`, `ViewSlot121`, `PaneDrawer121` |
| hooks | `GameRendererViewMixin` (extract, before 3D hud, `mainRenderTarget`), `LevelRendererViewMixin` (oblique pass) | `LevelRendererViewMixin121` (head and return of `renderLevel`, oblique pass, dirty forwarding), `MinecraftTargetMixin121` |
| shaders | `shaders/core/portal_pane_view|solid` (`#include`, layout locations) | `shaders/core/portal_pane_view121|solid121` (`#moj_import`) |

Shared: `client/view/PortalViewSettings` (tunables, `/portalview ...`), `ShaderPackState` (Iris by reflection),
`DimensionFallback`, `PortalClientBootstrap`, `PortalPerfLog`, and the pure maths in `com.renderingportal.viewmath`
(unit-tested in `ObliqueClipTest`, `PortalViewMathTest`).

## Shared-state rules that matter

- Every view has its own `LevelRenderer` (own chunk meshes, visibility graph, sky/cloud/weather), fog buffer,
  resource pool, projection buffers and render target. The same dimension is also drawn by a second renderer.
- 26.x: the extractor's `levelRenderState` is shared and overwritten by every extract, so the views are rendered inside
  `GameRenderer.extract` right after `extractCamera` and before the main `LevelExtractor.extract`. The main
  `CameraRenderState` is copied before and restored after. `ClientChunkCache.flipUpdateTrackingSets` is a no-op while a
  view extracts, otherwise the main view and other panes of the same level would lose chunk events; copied levels are
  flipped once after all views (`flipChunkChanges`). Dirty notifications of the level are forwarded to the view extractors.
- 26.x: the game reports only chunk *changes*. A view that is new, or was not drawn for some frames, gets the full list of
  loaded chunks (`ViewSlot26.syncChunks`). Without it a pane into the player's own dimension shows nothing but sky.
- Both versions: the terrain shader subtracts the camera position of the `Globals` uniform. It must hold the view's camera
  while the view is drawn and the player's again afterwards. Otherwise only the blocks are shifted by the distance between
  the portals; entities, particles and the sky still look right, so check the ground when you test.
- 1.21.11: the second renderer has its own `LevelRenderState`, `RenderBuffers`, `SubmitNodeStorage` and
  `FeatureRenderDispatcher`. Dirty calls on the main renderer are forwarded. Chunks of another dimension are only seen by
  the packet handler's main renderer, so the view rebuilds when the loaded-chunk count changes.
- `Options.getEffectiveRenderDistance` is overridden while a view runs (`distance`), the main view is not affected.
- Floor/ceiling plates: the linked block states use the empty model, so the pane does not z-fight with a glass plate.

## Settings and `/portalview`

`/portalview [on|off|scale <0.25-1>|distance <chunks>|panes <n>|range <blocks>]`; defaults come from
`-Drenderingportal.view.{scale,distance,panes,range,nesting,off}`. Defaults: scale 0.75, distance 6, panes 2, range 96.
Nesting depth is 1: a pane seen inside a view shows the flat colour (the view itself is not re-entered).

## Shader packs

With Iris installed and a pack active (`IrisApi.isShaderPackInUse`, by reflection; if Iris is present but its API cannot be
read, the pack is assumed active) no live view is drawn; panes are flat colours. The mod never depends on Iris.

## Development

`-Pdev=true` enables `/portalmod dev scene <faceA> <wA> <hA> <faceB> <wB> <hB> <same|nether>` and
`/portalmod dev camera <x> <y> <z> <yaw> <pitch>`, and logs `[portal-perf]` lines (fps, panes, view time).

## Into another dimension without a loading screen

- `CrossingScreenMixin` leaves out the vanilla loading screen when the player comes through a portal. "Loaded" is reported to the server as
  soon as the chunk the player stands in is there (`ClientLevel.hasChunkAt` always says yes: ask the chunk source). If it does not come
  for 5 seconds, the normal loading screen appears after all.
- A rider who does not steer (minecart, back seat) is moved by the server alone: `WarpClient.beforeNewLevel` finds the portal the vehicle
  was heading for when the new world arrives, so the bridge view is there from the first frame.
- Through a portal to a far part of the same dimension the client moves at once and there is no new world to wait for. The copy stands in
  as the view, and its chunks are put into the real level until the server's own arrive (`RemoteWorlds.arriveFar`), or the player would
  sink into the ground. The server does not take the vehicle away meanwhile (`TrackedEntityMixin`).
- Inside a dimension the server tells a rider who does not steer about the crossing with `RemotePayloads.Carried`, before the chunks around
  the entrance go away. The client remembers the entrances near the vehicle for it (`WarpClient.noteEntrances`).
- Right after the crossing the server sends speed 0 for the vehicle the player steers (it does not simulate it). `WarpClient` keeps the
  speed (`afterServerMotion`).
- The copy of the new world stands in until the real terrain is built (`ArrivalTerrain`: 97 % of the sections the copy draws are there, or
  nothing is left to build), at most 4 seconds. Ending it by the number of arrived chunks alone showed a second or two of bare fog.
- `-Drenderingportal.debugCrossing=true` logs one line per crossing: how long the copy stood in and what it waited for.
- RaceLine moves its vehicles before the chunks are there, so with it "loaded" is reported at once for the driver.

## Changes behind the portal

`RemoteGuard` keeps changes of the copy away from the main world's renderer. The renderers of the portal views draw the copy and must hear of
them: pass changes on with `RemoteGuard.passToViews`, or a block placed behind the portal stays invisible until the chunk is loaded again.
