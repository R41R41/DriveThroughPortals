# Drive-Through Portals

[日本語](README.ja.md)

Portals you can look through and drive through. The other side is drawn live, also when it is in another dimension, and
whatever goes through keeps its speed.

![A portal to the Nether standing in the overworld](docs/images/portal.png)

- **See the other side.** The world behind the portal is really drawn, with its own sky, fog, light and mobs.
- **Go through without stopping.** Players, boats with their riders, minecarts, horses, items, arrows: all keep their speed and direction.
- **Walls, floors and ceilings,** from 1 x 1 to 16 x 16 blocks. Step on a portal on the floor and you go through; jump into one on the ceiling.
- **Another dimension, or thousands of blocks away,** works like next door. There is no loading screen in the way.

## Requirements

| Minecraft | Fabric Loader | Fabric API | Java |
| --- | --- | --- | --- |
| 1.21.11 | 0.20.1 or newer | yes | 21 |
| 26.4 / 26.4.1 | 0.20.1 or newer | yes | 25 |

Download the jar for your Minecraft version from [Releases](https://github.com/R41R41/DriveThroughPortals/releases) and put it in the `mods` folder.
Install it on the server and on every client. For single player, the client is enough.

## How to use

Craft the items, or take them from the creative menu (*Functional Blocks* and *Tools & Utilities*).

| Item | Recipe |
| --- | --- |
| 2 Drive-Through Portals | an ender pearl in the middle, glass on its four sides, obsidian in the corners |
| Portal Linker | in a column: copper ingot, ender pearl, copper ingot |

1. Place two **Drive-Through Portals**. The portal faces the side you click: a wall, a floor or a ceiling. Sneak while placing to
   stand it upright, facing you.
2. Right-click the first one with the **Portal Linker**, then the second one. They may be in different dimensions.
3. Walk, ride or throw something through.

Sneak + right-click with the linker removes a link. Any part of the portal will do.

| Command | What it does |
| --- | --- |
| `/portalsize <width> <height>` | Resizes the portal you look at, and sets the size of the next ones (1 to 16) |
| `/portalview` | Shows the current drawing settings |
| `/portalview on` / `off` | Turns the live view on or off |
| `/portalview distance <chunks>` | How far you see behind a portal (2 to 32, default 6) |
| `/portalview panes <n>` | How many portals show a live view at once (0 to 8, default 2) |
| `/portalview range <blocks>` | From how far away a portal shows a live view (8 to 512, default 96) |
| `/portalview scale <0.25-1>` | Sharpness of the view (default 0.75) |

If the game gets slow, lower `distance` first, then `panes`. The `/portalview` settings are only for you and last until you
close the game.

With [RaceLine](https://github.com/R41R41/RaceLine), a mod for drawing race courses, a course can run through portals.

## Known limits

- With a shader pack turned on (Iris), portals show a flat colour instead of the live view. Going through still works.
- A portal seen through another portal shows a flat colour.
- At most three far places of your own dimension are shown behind portals at once (the nearest portals first).
- When you follow somebody closely, they are not drawn for a moment (about 0.05 seconds) while they cross.

## For mod authors

Portals can be placed, linked and queried from code, and there are events before and after a crossing. See
[docs/portal-api.md](docs/portal-api.md). How the view is drawn: [docs/portal-view-rendering.md](docs/portal-view-rendering.md).
The other files in `docs/` are notes about the older renderer, which is no longer compiled.

## Building

You need JDK 25 to run Gradle, and JDK 21 for the 1.21.11 version.

```
./gradlew :1.21.11:build :26.4.1:build
```

The jars are in `versions/<Minecraft version>/build/libs/`. More: [docs/multiversion.md](docs/multiversion.md).

## License

[CC0-1.0](LICENSE)
