# LumaMenu guide

LumaMenu draws menus with display entities that only the viewing player receives, and takes clicks and hovers through a transparent vanilla Dialog. Players need no mod, only your server resource pack.

## Requirements

- Paper or Leaf **1.21.6–26.3**, Java **21** or later
- PacketEvents **2.14.0**
- A server resource pack that you can merge LumaMenu's pack into
- Optional: PlaceholderAPI (`papi` data), Skript + skript-reflect (`skript` data, collections), CraftEngine (CraftEngine images and items)

LumaMenu checks the server and PacketEvents versions at startup and disables itself on anything else.

Players need a **1.21.6–26.3** client (the same version directly or through ViaVersion); LumaMenu picks the parameters per player from their client version. Older clients get less:

| Client | Difference |
| --- | --- |
| 26.3 | Everything |
| 1.21.6–26.2 | **Compatible** mode only (the enhanced-mode world shaders exist for 26.3 alone) |
| 1.21.6–1.21.8 | Also: cinematic pages open as plain menus (no Mannequin: no camera flight, no stand-in); on a server below 1.21.9 this applies to everyone |
| 1.21.6–1.21.10 | Also: the Dialog body has no padding, so calibrations do not carry over to or from 1.21.11+ clients (calibrate again after switching); `reach-up` areas lose 4 pixels |

Text widths are computed with 26.3's font. 1.21.6–1.21.10 and 26.2 differ on a few rare characters (ASCII and common CJK are identical), so static text that exactly fits may be off by a little there.

## Installation

1. Put `LumaMenu-<version>.jar` and PacketEvents into `plugins/` and start the server once.
2. LumaMenu writes `plugins/LumaMenu/` with `config.yml`, `themes.yml`, example layouts and `resourcepack/lumamenu-26.3.zip`. A new install uses Chinese when the server JVM's language is Chinese, English otherwise (`language` in `config.yml`).
3. Merge `resourcepack/lumamenu-26.3.zip` into the resource pack your players download (see below) and publish it.
4. Join, accept the pack, and run `/lumamenu open`. The first time, you are asked to calibrate.

Initial calibration defaults to two clicks at the top left, then two at the bottom right (four total). After a resize or GUI scale change, click the notice to switch presets or choose quick calibration and click two cross centres. This assumes an unchanged FOV and updates only the active preset without renaming it. Switch range if the cross is outside the probe. For a changed FOV, use `/lumamenu calibrate` for full calibration.

## Resource pack

The pack holds the click-area fonts, image models and a few core shaders (`gui`, `text`, `item`, `entity`, `position_color`, `position_tex_color`, `glint`). The base directory carries the 26.3 shaders; for older clients, overlays chosen by resource-pack format put back that version's vanilla shaders and add ports of the crosshair, the screen-change notice, the focus outline, the hidden footer button and the no-blur pass (`pack.mcmeta` writes both the old and the new format fields). Your pack merger must keep the overlay directories and the `overlays` section of `pack.mcmeta`, or older clients load the 26.3 shaders and fail. Re-export and re-merge whenever you add images or change pack-related options (`hide-warning`, `background-blur`, `hide-focus-outline`, `escape-footer`, `replace-crosshair`, `resource-namespace`) or first update to a version with `zoom`; `/lumamenu reload` and `/lumamenu export` rewrite the zip.

**Background blur (on by default):** Applies when both server and client run 26.3. A missing `background-blur` key defaults to `true`; an explicit `false` is respected. Re-export and merge the pack when first enabling blur on upgrade or changing this option. Ordinary screens respect the client’s blur setting. In menus, nearby display entities stay sharp while the world behind them blurs. The client mod already draws after blur and needs no depth marker. Setting `background-blur: false` or using older versions keeps the global no-blur pass.

This adds a sharp copy to GUI blur and two full-screen passes while showing a world-space menu. Depth cannot distinguish entity IDs: other geometry very close to the camera may stay sharp too. Shaders that change depth or alpha and packs overriding `minecraft:post_effect/blur.json` may interfere.

- **CraftEngine**: add `LumaMenu/resourcepack/lumamenu-26.3.zip` to `merge-external-zip-files` in CraftEngine's `config.yml`, then `ce reload all`. If another pack also ships `assets/minecraft/shaders/core/*`, list LumaMenu's files first in `duplicated-files-handler` so its shaders win.
- **Other pack managers** (ItemsAdder, Nexo, a hand-made pack): use the manager's "merge external zip/folder" feature, or unzip the contents into your pack. The core shader files must end up as LumaMenu's versions; if your pack already modifies the same core shaders, the two sets have to be merged by hand.
- `resource-namespace: minecraft` moves everything under `minecraft:lumamenu/…` for pack managers that dislike extra namespaces (restart required).

Shader packs (Iris/OptiFine) replace core shaders. The default **compatible** mode is designed to look the same with or without shader packs; **enhanced** mode needs shader packs off.

## Calibration

The server cannot read a player's window size, GUI scale or FOV, so players without the client mod calibrate once: click the centre of the top-left cross twice, then the bottom-right cross twice by default. Afterwards a check page (`calibration-check`) shows the real click areas.

- Each player can keep up to 5 presets (`/lumamenu calibrate`) and switch when they change window size, GUI scale or FOV.
- When the GUI height no longer matches the calibration, the first line of the menu shows `screen-change-notice`. FOV changes cannot be detected.
- The canvas is 452×180 GUI units, so at a small GUI scale menus are small and small text loses strokes. With `zoom: true` (default) a player whose GUI is H high sees menus zoomed by H/360 (a 1080p window at GUI scale 3 is unchanged): displays and click areas grow together and the Dialog body widens (at most 1024, fitting a 4:3 screen); a page that does not fit zooms less. Clients from 1.21.11 only.
- Under water and in lava the client narrows the view, so menus refuse to open there.
- Players with the optional LumaMenu client mod (Fabric) never calibrate.

## While a menu is open

Since 0.6.30, holding only the sneak key no longer delays the menu until you stand up. If you open a menu just as you crouch on the ground without a client mod, LumaMenu compensates for the change in eye height to reduce vertical drift. It still waits briefly for movement and jump keys to be released so your character doesn't keep moving when the camera switches.

If new icons and text slide down when you open a menu while crouching, release sneak and return to the previous page, upgrade the server plugin to 0.6.31 or later. No layout changes, recalibration or resource pack update are needed.

Boss bars, the sidebar, title and subtitle, and the action bar are hidden from that player and come back when the menu closes (a title for what is left of its time). Chat stays visible, since notices arrive there. With `hide-experience-bar` the experience bar is hidden too.

## Commands and permissions

| Command | Permission | |
| --- | --- | --- |
| `/lumamenu open [page]` | `lumamenu.use` (+ the page's `permission`) | Open a page (default: `showcase`) |
| `/lumamenu list` | `lumamenu.use` | Layout files and their pages |
| `/lumamenu calibrate` | `lumamenu.use` | Calibration presets |
| `/lumamenu close` | `lumamenu.use` | Close your menu |
| `/lumamenu mode [compatible\|enhanced]` | `lumamenu.use` | Your render mode |
| `/lumamenu theme [theme]` | `lumamenu.use` | Your theme |
| `/lumamenu reload [file]` | `lumamenu.admin` | Recompile all layouts, themes and config, or one layout file; compiled in the background, open menus close when the result takes over |
| `/lumamenu export` | `lumamenu.admin` | Rewrite the resource pack zip |
| `/lumamenu status` | `lumamenu.admin` | Pages, cached players, sessions |
| `/lumamenu debug [on\|off]` | `lumamenu.admin` | Tint the real click areas |
| `/lumamenu edit [file]` | `lumamenu.admin` | Open the web editor (LumaMenuEditor add-on) |
| `/lumamenu timeline <id\|stop> [player]` | `lumamenu.admin` | Play/stop a timeline |
| `/lumamenu bench [interval] [rounds] [burst]` | `lumamenu.admin` | Benchmark every page on yourself |

`lumamenu.use` defaults to everyone, `lumamenu.admin` to operators. Alias: `/luma`.

## Configuration and language

Every option in `config.yml` is documented in the file. `language: en | zh_CN` picks the message language; any single text can be overridden in `plugins/LumaMenu/lang/<language>.properties` using the keys of the bundled file (other keys stay bundled). Run `/lumamenu reload` after changes.

## Data folder

| Path | |
| --- | --- |
| `layouts/*.yml` | Menus (see [layouts.md](layouts.md)) |
| `themes.yml` | Themes |
| `timelines/*.yml` | Timelines (page motion lives in the layouts) |
| `images/` | PNG images for `type: image` |
| `sets/*.nbt` | Structure files for cinematic sets |
| `calibration*.properties`, `render-modes.properties`, `player-themes.properties` | Per-player data; safe to share between servers through one folder |
| `cache/` | Compiled pages; deleted or stale caches are rebuilt |
| `resourcepack/` | Exported pack |

Several servers may share one data folder (symlink); run `/lumamenu reload` on each after editing.

## Troubleshooting

- **Clicks land beside the buttons**: the player changed window size, GUI scale or FOV since calibrating; `/lumamenu calibrate`. `/lumamenu debug` shows where clicks really land.
- **Menu shows missing textures or squares**: the merged pack is out of date; export, merge and publish again.
- **Reload fails**: the message names the file and element; nothing is replaced until the whole reload succeeds.
- **Looks wrong with shader packs**: switch the player to `compatible` mode.
