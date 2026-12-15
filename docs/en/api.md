# API

Add the LumaMenu jar as a `compileOnly` dependency and `depend: [LumaMenu]` (or `softdepend`) in your `plugin.yml`. Every call and callback runs on the server main thread.

```java
LumaMenuApi menus = Bukkit.getServicesManager().load(LumaMenuApi.class);

LumaMenuApi.Handle handle = menus.open(this, player, "shop",
    Map.of("coins", "120"),                       // values for data with type: external
    action -> {                                   // callback: <value> actions of this session
        if (action.value().equals("buy")) {
            action.handle().update(Map.of("coins", "100"));   // redraw only what changed
        }
    },
    closed -> getLogger().info(closed.player().getName() + " closed: " + closed.reason()));
```

## LumaMenuApi

| Method | |
| --- | --- |
| `open(owner, player, page, values, callback, closed)` | Opens a page owned by your plugin and returns a `Handle`. Closed when `owner` is disabled. |
| `openPage(player, page)` | Opens a LumaMenu-owned page (YAML actions only); calibrates first if needed. |
| `pages()` / `page(player)` / `session(player)` | Known pages / the player's open page / its session ID |
| `refresh(player)` | Redraws the open page with fresh data and permissions |
| `calibrated(player)` / `calibrate(player)` | Calibration state / start calibrating |
| `close(player)` | Close the player's menu |
| `mode(player)` / `mode(player, mode)` | Render mode (`COMPATIBLE`, `ENHANCED`) |
| `play(player, loop)` / `stop(player, loop)` | Loops of the open page's `motion:` |
| `timeline(player, id)` / `stopTimeline(player)` | Timelines |
| `shot(player, name)` / `redressStandIn(player)` | Cinematic camera shots / resend the stand-in's equipment |
| `MenuIcons.install(provider)` (static, separate from the service) | Register an optional icon provider and run the returned cleanup on disable. `item(id)` receives the resolved item or model ID, `picture(path)` a relative image path. Return a `MenuIcons.Icon(fontKey, characters)` (square, height 10, ascent 8, total advance 11 with padding) or `null` to keep the original visual. Do not perform I/O in lookups. Skins, rotations and nonempty tints retain their models. |
| `afterClose(player, then)` | Runs `then` once the closed menu has left the screen (cinematic camera home, exit motion played); open the next menu of a close from here |

## Handle

| Method | |
| --- | --- |
| `update(values)` | New external values; only changed parts are sent |
| `open(page)` / `back()` | Change page within the session |
| `open(page, values)` | Change page with new external values in one redraw (calling `update` then `open` draws the old page with the new values first, which flickers) |
| `openForm(form, submitted)` | Show `forms.<form>` of the layout; `submitted` gets all fields, then the menu returns |
| `suspend()` / `resume()` | Show your own Dialog without closing the menu, then bring it back |
| `close()` / `active()` / `id()` / `player()` / `page()` | |

`Action(handle, page, control, value)` is passed to the callback; `Closed(session, player, reason)` to the close callback.

## Close reasons

`CLOSED`, `REPLACED` (another menu opened), `RELOAD`, `PLAYER_QUIT`, `WORLD_CHANGED`, `TELEPORT`, `INVENTORY_OPENED`, `PLAYER_DIED`, `RESOURCE_PACK_CHANGED`, `OWNER_DISABLED`, `PERMISSION_LOST`, `PLUGIN_DISABLED`, `ERROR`, `DAMAGED`, `SUBMERGED` (eyes in water or lava; the player has already been told, do not retry or report an error).

## Events

- `LumaMenuClosedEvent` — any menu session ended (`getSession()`, `getPlayer()`, `getPage()`, `getOwner()`, `getReason()`).
- `LumaMenuStandInEvent` — the cinematic stand-in is about to be dressed; change `getEquipment()` (six slots).

## Skript (skript-reflect)

```applescript
import:
    org.bukkit.Bukkit

command /shop:
    trigger:
        set {_api} to Bukkit.getPluginManager().getPlugin("LumaMenu").getMenuApi()
        {_api}.openPage(player, "shop")
```

Write the data a page shows into Skript variables and read them with `type: skript` data; let buttons call your Skript commands with `run-here:`.
