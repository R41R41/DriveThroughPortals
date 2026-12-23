# Portal data, crossing and API

This describes the portal data model and the crossing logic (rewritten 2026-12-21). Rendering is separate.

## Data model

- A portal is one block entity (`PortalBlockEntity`) on an *anchor* block, plus `portal_surface_block` blocks that
  fill the rest of the plate. The anchor's block state `facing` has 6 values: `north south east west` (wall plates),
  `up` (floor plate, front side up) and `down` (ceiling plate, front side down).
- Size: `Width` x `Height` blocks, 1..16. Along the plate's "right" axis the plate spans
  `PortalMath.minIndex(width) .. maxIndex(width)` blocks around the anchor (width 3: -1..1, width 4: -1..2); along
  "up" it spans `0 .. height-1`. Height 3 / width 3 is the old shape, so old worlds load unchanged.
- Axes of every plate (`PortalPlane`): `normal` (front), `up`, `right = normal x up`, so `normal = up x right`.
  Wall plates: `up = (0,1,0)`. Floor / ceiling plates: `up` is a horizontal direction stored as `UpDir` (set to the way
  the placer looks when placing).
- Link: `LinkedPortalId`, `LinkedPortalX/Y/Z`, `LinkedDim` (missing = same dimension), plus a copy of the exit's
  shape (`LinkedFacing`, `LinkedUp`, `LinkedWidth`, `LinkedHeight`) so the exit need not be loaded. The server resolves
  the real exit (loading its chunk) when it moves something.
- NBT keys written: `PortalId Width Height UpDir LinkedPortalId LinkedPortalX LinkedPortalY LinkedPortalZ LinkedDim
  LinkedFacing LinkedUp LinkedWidth LinkedHeight`.

## Placing, sizing, linking

- Place: the plate faces the face you click (side of a wall = wall plate, top of a floor = floor plate, underside of a
  ceiling = ceiling plate). Sneak while placing for an upright plate facing you (old behavior).
- Size: `/portalsize <width> <height>` sets the size of the portals you place next and resizes the portal you look
  at (8 blocks). The partner's copy of the shape is updated.
- Link: Portal Linker item, right-click portal 1 then portal 2 (can be in different dimensions). Sneak + right-click a
  portal with the linker to unlink.

## Crossing

- The side that decides an entity's movement checks the crossing: the client for the local player and for the vehicle
  the player steers, the server for everything else (also for players whose client lacks the mod).
- Every tick: segment from the bounding-box center at the end of the previous tick to the center now, against all linked
  plates loaded in the level. Works from both sides of a plate and at any speed. A position that the server sets
  (`/tp`, ender pearl, correction) is not a movement: the next segment starts there. Segments longer than 64 blocks are
  ignored.
- The plate is half a block in front of what it was placed on, and only the center of a body counts. Somebody who stands on a floor
  plate, or a boat against a wall, never gets that far: they go through as soon as they touch the block behind the plate
  (`PortalTouch`). Not the one they have just come out of, until they have left it. Arrows and other things that fly go through
  before they hit that block (`ProjectileMixin`).
- Where the body comes out (`PortalPlacement`): the turned center, moved to where the upright box fits the exit plate, so
  nobody comes out with their feet in the ground. Out of a wall: inside the plate (what stuck out of an entrance in a wall may
  stick out of the exit as well, so two plates of the same size in walls change nothing). Out of a floor or a ceiling: the
  whole body in front of the plate, and out of a floor at least 0.5 blocks per tick upward, enough to step off the plate.
  It uses only the shapes of the plates and of the box, so the client and the server agree.
- Fall distance: what counts afterwards is the height that gives the downward speed that is left (none out of a wall).
- Client: moves the entity (and riders) on the spot, keeps the transformed velocity, sends `WarpRequestPayload`. Server:
  checks the report (plate really crossed, entity near the claimed place, not on cooldown), makes the same move, tells
  the movement checker of the vehicle's player where it is now (`ServerGamePacketListenerAccessor`), and the normal
  entity tracking shows it to others. Differences between the client's and the server's result are logged.
- Other dimension: the server moves the whole stack with `Entity.teleport(TeleportTransition)` (riders are taken off,
  moved and put back on) and keeps velocity and view direction.
- An anchor block that is gone for any reason (broken, exploded, `/fill`, `/setblock`) unlinks its partner and removes its
  surface blocks (`PortalRemovals`). A link whose exit is missing is dropped when somebody goes through.
- Cooldown: per entity, per exit portal, `PortalWarp.COOLDOWN_TICKS` (5) game ticks.
- Transformation: `PortalTransformation` (`(x,y,z) -> (-x,y,-z)` in plate frames, a proper rotation).

## API (`com.renderingportal.api`)

- `PortalApi.getPortals(level)`, `getPortal(level, id)`, `findCrossing(level, p0, p1[, includeUnlinked])`,
  `getTransformation(PortalInfo)`, `getTransformation(from, to)`, `tryCross(entity, from, to)`.
- Server side, for other mods that build a scene: `PortalApi.place(level, anchor, facing, upDir, width, height)` places a
  complete plate (its plane passes through the center of the anchor block) and returns its `PortalInfo`;
  `PortalApi.link(server, a, b)` links two portals (also across dimensions).
- `PortalInfo` (id, dimension, center, normal, up, width, height, link), `PortalLink` (same shape, the exit),
  `PortalPlane` (common interface, `right()`), `PortalCrossing`, `PortalTransformation` (`point`, `vector`, `look`,
  `rotation`, `inverse`).
- `PortalEvents.BEFORE_CROSS` (return false to cancel) and `PortalEvents.AFTER_CROSS`, with `PortalCrossEvent`
  (entity, entrance, exit, transformation, crossingPoint, velocityBefore, velocityAfter, clientSide). They fire on the
  deciding side first and again on the server when it applies a client's report.

## Development helpers

- Unit tests: `./gradlew :1.21.11:test :26.4.1:test`.
- `-Pdev=true` (Gradle property for `runClient`) enables `/portaldev ...` commands (setup scenarios, launch, place,
  linklast, boat, list) and trace logging (`[portal-warp]` and `[portal-trace]` lines).
- `-Pautotest=<script>` runs a script in the client after joining a world (`wait`, `cmd`, `shot`, `quit`);
  `-Pquickplay=<world folder>` opens a save directly.

## Notes for the renderer

- `PortalData` has `center normal up right width height facing dimension link`. Do not assume `up = (0,1,0)` or that the
  anchor is the plate center (even widths).
- `link()` can point to another dimension, or to a place of the same one that is too far away to be loaded; the client keeps a copy of
  the part near the exit (`PortalWorlds`).

## Drawing for the view behind a portal (other mods' render hooks)

Each portal view is drawn by a second level renderer with its own camera, matrices and submit collector. Fabric's render
events (`LevelRenderEvents` on 26.x, `WorldRenderEvents` on 1.21.11) fire for these views exactly as for the main view,
so a hook that draws from the context it is given (camera position and orientation, pose stack, submit collector) shows
up behind the portal on its own.

What a hook cannot tell from the context is the **world** being drawn. `com.renderingportal.client.view.PortalViewContext`
(client side, the same on both versions) answers that:

| call | meaning |
| --- | --- |
| `inPortalView()` | a portal view (not the player's own view) is being extracted or rendered |
| `currentLevel()` | the `ClientLevel` being drawn (the view's world inside a portal view, `Minecraft.level` otherwise) |
| `playerLevel()` | the player's own `ClientLevel` |
| `drawingOtherWorld()` | the view shows another dimension than the player's |

A hook that draws per-world data (a road, markers, ghosts) should use `currentLevel().dimension()` instead of
`Minecraft.level.dimension()`. Data of another dimension is not on the client by itself: the other mod has to keep it
for the dimensions its portals lead to. By default the portal mod also sets `Minecraft.level` to the view's world for the time the view is drawn (restored
afterwards), so hooks that look at `Minecraft.level` see the right dimension without any change.
`-Drenderingportal.view.swapLevel=false` turns that off. Each view also gets the light map and fog of its own dimension.

Debug switches (dev only): `-Drenderingportal.debugPanes=true` logs every pane, `-Drenderingportal.debugShots=<dir>` saves
the main target after the panes were drawn when the camera is closer than 2 blocks to a pane.

For a road of another dimension to show in a view, the client of the other mod has to hold the tracks of every dimension a
portal leads to (not only the current one) and look them up with `PortalViewContext.currentLevel().dimension()`.

Client commands for trying settings in a running game: `/portalview distance <chunks>`, `panes <n>`, `range <blocks>`,
`scale <0.25..1>`, `on`, `off`.

## Crossing into another dimension (what the player sees while the server answers)

A crossing into another dimension needs the server: the client sends the request and waits for the new level. To keep the
picture continuous the client renderer does the following (`com.renderingportal.client.view`):

1. **Pending**: from the moment the client has asked for the crossing (`WarpClient`) until the new level arrives, the pane of the
   entrance stays drawn. Once the camera has passed the plate the view fills the whole screen (the old world never shows up).
   The player's vehicle and riders are drawn inside the view at the pose they have behind the portal (`PortalGhosts`).
2. **Bridge**: when the new level arrives it has no chunks yet. The copy of that dimension that was behind the portal is kept
   (`RemoteWorlds.bridge()`, `PortalWorlds.bridge()`) and drawn from the real camera until the real level has at least 30 chunks
   and 8 frames have passed (at most 10 s). While the new level has no vehicle for the player, the old vehicle is drawn at the
   same place relative to the camera.
3. The sky, fog and light of a view come from the dimension it shows. The first frame in a new dimension resets the camera's
   environment probe (`CameraFreshMixin`), so the colours are those of the new world at once.

`PortalViewContext.crossingPhase(mc)` tells which phase is running (`NONE`, `PENDING`, `BRIDGE`). Other mods that move the
camera or draw the player's vehicle themselves (a race mod) do not need to draw anything for these frames.
