# Layout reference

Layouts are `plugins/LumaMenu/layouts/<id>.yml`. Unknown keys fail the reload instead of being ignored, and nothing is replaced until the whole reload succeeds. The bundled `showcase.yml` (the feature tour) and `motion.yml` (page motion and a timeline) are working examples.

## File

```yaml
format: 4                # layout format version, must be 4
id: shop                 # must equal the file name; [a-z0-9][a-z0-9_-]{0,63}
permission: myserver.shop
session:                 # session start values, shared by the file's pages
  notice: ''
data: {}
forms: {}
pages:
  shop:                  # page IDs are unique across all files
    title: Shop
    on-open: ['sound: ui.button.click']
    elements:
      panel: {panel: theme, size: [300, 170], header: 22, at: [226, 90], layer: -1}
      title: {text: '&lShop', color: '@title', align: left, wrap: 120, lines: 1, at: [140, 16]}
      star: {item: 'minecraft:nether_star', size: [28, 28], hint: '{notice}', at: [226, 80]}
      buy: {button: Buy, look: theme, tone: primary, size: [60, 20], click: ['notice: Bought', 'play: pop'], at: [226, 140]}
    motion:
      enter: {ticks: 6, curve: ease-out, from: {zoom: 0.9, alpha: 51}}
      leave: {ticks: 4, curve: ease-in, to: {alpha: 25}}
      loops:
        spin: {element: star, turn: {0: [0, 0, 0], 40: [0, 0, 360]}, repeat: forever}
        pop: {element: buy, zoom: {0: 1, 3: 1.2, 8: 1}, curve: ease-out, start: play}
```

- File keys: `format`, `id`, `title`, `permission`, `theme`, `look-down`, `corner-close`, `close-with-escape`, `reach-up`, `on-open`, `on-close`, `area`, `cinematic`, `session`, `data`, `forms`, `collections`, `entries`, `messages`, `samples`, `characters`, `pages`.
- Page keys: `title`, `permission`, `elements`, `grids`, `motion`, `area`, `reach-up`, `look-down`, `corner-close`, `close-with-escape`, `on-open`, `on-close`, `cinematic`. A page takes the file's value for any key it leaves out (`elements`, `grids` and `motion` exist on pages only).
- Without `theme:` a layout follows the player's theme and is compiled once per theme.
- Buttons click with the `click-sound` of the theme the page is drawn in: a layout's `theme:` when it names one; pages that look the same in every theme are not compiled again and use the default theme, whatever the player chose.
- YAML anchors (`frame: &frame {...}` / `frame: *frame`) reuse elements across pages.
- Older files convert once with `tools/convert_format4.py` and `tools/convert_motion.py` (they need `ruamel.yaml`).

## Coordinates

- The canvas is 452×180 units with its origin at the top left and Y growing downwards. `at: [x, y]` is an element's **centre**; `layer` is draw order only (higher is in front), not distance. Children of a `group` add their `at` to the group's.
- Visuals may leave the canvas; click areas are clipped to it. `reach-up: <multiple of 9, ≤90>` lets click areas reach above the canvas where the screen has room.
- `area: [w, h]` shrinks the canvas around its centre: even width, height `180 − 18k`.
- `corner-close: true` (default) draws a 10×9 × in the top-right corner unless the page has its own `close` control. `corner-close: false` uses the native "Close" button instead, and no click area may sit at canvas Y ≥ 162.
- When the bottom two rows (Y ≥ 162) hold clickable controls, Esc only closes once the player presses a movement key; keep controls higher if Esc should close at once.

## Elements

Every element has exactly one **kind key**, whose value is the kind's main value:

| Kind key | Value | Main keys | |
| --- | --- | --- | --- |
| `panel` | `theme` | `size` `header` | Themed frame: glow, border, highlight, header, corner gems. Put it lowest (`layer: -1`). |
| `card` | `theme` | `size` | Themed info card, clickable. |
| `badge` | `theme` | `size` | Small notched tile. |
| `button` | text | `size` `look: flat\|vanilla\|theme` `tone: normal\|primary\|disabled` `icon` `icon-size` | `look: theme` follows the theme. |
| `tab` | text | `selected` `icon` `icon-size` | Themed tab. |
| `text` | text | `font-size` (8) `align` `wrap` + `lines` `alpha` (4..255) `font` | `&`/`§` colours and formats, `&#RRGGBB`. Wrapped at the real 26.3 glyph widths; static text that does not fit fails the reload, dynamic text ends in "…". |
| `bar` | `0..1`, `a/b` or `n%` | `size` | Progress bar (variables allowed). |
| `rect` / `line` / `frame` | colour | `size` / `thickness` | Flat colour; `frame` draws four edges. |
| `group` | child elements | | Children move together; `at` may be `'{variable}'` (no `turn`/`stretch` on it or around it). |
| `item` / `block` | item ID | `model` `profile` `tints` `bounds` `dim` | Unturned, square, without `profile`/`tints`/`bounds` and not variable: drawn as TextDisplays from the visible faces of its inventory icon (one per face, showing the real texture of the player's pack, lit like the inventory and untouched by world light or shader packs; needs `block-icons`). Otherwise an item display: turned or scaled ones, `model: '{variable}'`, player heads, elements a page `motion` loop moves, compasses and clocks (they follow the world), items shining by default, special models such as chests, skulls, anvils and shields, and when a page would exceed 256 displays. A namespaced ID other than `minecraft:` is a CraftEngine item; a CraftEngine item drawn from a single texture is shown as a glyph (also when `model: '{variable}'` names one). `profile` is for `minecraft:player_head`; `dim: true` shows a darkened icon. |
| `image` | image | `size` `tintable` | A PNG in `images/`, a `minecraft:item/…` / `minecraft:block/…` texture, `craftengine:image/<id>`, `craftengine:item/<id>`, `craftengine:<pack>/<path>`, or `'{variable}'` (a PNG in `images/`, a CraftEngine texture or flat item). Fitted into the box keeping its aspect. Everything but vanilla textures is drawn as a TextDisplay glyph, unaffected by world lighting; PNGs over 256 pixels are split into tiles, and those taller than 512 can only be fixed sources. |
| `grid` | spacing | `size` `color` | Coordinate lines for debugging, not an item grid. |

Common keys: `at`, `layer`, `size: [w, h]` (either may be `auto`), `zoom` (uniform, 0.01..100), `stretch: [x, y, z]`, `turn: [x, y, z]` (degrees), `hidden: true` (not compiled), `show-if: '{variable}'` (must give `true`/`false`; group children inherit it), `color` (`'#RRGGBB'`, `'@token'` or `'{variable}'`), `click`, `double-click`, `hint` (a string or list, `&` colours allowed), `permission`, `passive: true` (shown, not clickable).

Only `text`, `button`, `tab`, `card`, `item`, `block` and `image` take `click`/`hint`. A page holds at most 256 display entities.

## Themes

Colours name a token as `'@token'` (quoted): `panel`, `panel-border`, `panel-glow`, `panel-highlight`, `header`, `header-line`, `title`, `text`, `muted`, `accent`, `accent-dark`, `accent-light`, `accent-text`, `on-accent`, `button`, `button-border`, `button-shade`, `disabled`, `disabled-border`, `card`, `card-border`, `track`, `slot-empty`, and the optional `panel-shade`, `panel-inset`, `header-gem`, `card-stripe`, `card-light`, `button-light`, `button-text`. Themes live in `themes.yml` (documented inside); players pick one with `/lumamenu theme` or a `theme:` action.

## Actions

`click` and `double-click` take a string or a list. With a `double-click`, a single click waits 6 ticks for a second one. After the whole chain has run only what changed is redrawn.

| Action | |
| --- | --- |
| `page: <page>` / `back` / `home` / `close` | Change page (the session stays) / previous page / first page / close |
| `run: <command>` | Close the menu, then the player runs the command (unless it opened another menu) |
| `run-here: <command>` | The player runs the command; the menu stays open and refreshes |
| `console: <command>` | Close, then the console runs it |
| `set: <key> <value>` / `toggle: <key>` / `notice: <text>` | Change session values (keys declared in `session:`) |
| `form: <id>` | Show `forms.<id>`; the rest of the chain runs after submit |
| `theme: <name>` | Switch the player's theme |
| `say: <text>` | Plain chat message |
| `sound: <ID>[-volume[-pitch]]` | Play a sound (`block.note_block.bell` or `UI_BUTTON_CLICK`) |
| `callback: <value>` | Hand the value to the API caller |
| `calibrate` | Locate again |
| `play: <loop>` / `stop: <loop>` | Start / stop a loop of this page's `motion.loops` |
| `slot: <grid> <slot>` / `entry: <collection> <ID>` | Grid entries |

`on-open` and `on-close` allow `say` and `sound` only.

## Data and session

- `{name}` works in texts, colours, `show-if`, image and item IDs, `model`, `profile`, `tints`, bar values and a group's `at`. Built in: `{player}`, `{uuid}`, `{server}`, `{page}`, `{theme}`.
- `session:` holds the session's start values (strings), shared by the file's pages and reset for every new session.
- `data:` is evaluated in order. `type: literal | session | papi | skript | external` with a `source`, optional `values` (a mapping such as `{'true': On, 'false': Off}`), `fallback`, `preview`, `max-length`.
- Data values are data only: `%placeholders%` inside them are not expanded again.

## Forms

```yaml
format: 4
id: search
session:
  q: ''
forms:
  search:
    title: Search
    submit: Search
    cancel: Back
    fields:
      q: {label: Item name, initial: '{q}', max-length: 24}
pages:
  search:
    elements:
      find: {button: Search, look: theme, size: [60, 20], at: [226, 90], click: ['form: search', 'run-here: shop search {q}']}
      query: {text: 'Last search: {q}', wrap: 200, lines: 1, at: [226, 120]}
```

`form: search` swaps the menu's Dialog for a native input Dialog and keeps the picture; the answer goes into the session value `q` and the chain continues. Cancel or Esc returns to the menu. `max-length` 1..256 also sizes the input (≤48 one line, longer up to 8 lines).

## Grids and collections

- Page `grids.<id>`: `collection`, `slots` (≤64), `columns`, `at` (first slot's centre), `step: [x, y]`, `size: [w, h]`, `background` (`theme` or an image), `icon-at`, `icon-size`, `model-size`, `text-x`, `color`, `items`, `empty-label`, `empty-click`, `unknown-label`. Slots fill rows left to right, rows downwards.
- `collections.<id>`: `external: true` (filled by the API) or a Skript list (`load`, `list`, `status`, `loading`, `ready`, `write`, `token`, `result`, optional `edit-session`).
- `entries.<id>`: `label`, `model` or `image`, `click`, `hint`. Labels and hints (also `empty-label` and `unknown-label`) may use `{data}` values. `entry: <collection> <ID>` runs an entry from any control; while the collection is being edited it adds or removes it instead.

## Page motion (`motion:`)

Written on the page (see the file example):

- `enter` / `leave`: the whole menu's motion as it opens and closes. `ticks` (default 8), `curve` (default `ease-out` in, `ease-in` out); `enter.from` / `leave.to` give the far state: `at: [dx, dy]`, `zoom` (a number or `[x, y]`), `alpha` (0..255).
- `loops.<id>`: moves one element (and its children). `element`, then **one** property whose value maps ticks to keys; `curve` (default `linear`), `curves: {tick: curve}` (only the segment starting at that key), `repeat: once | forever | bounce` (default `once`), `start: open | play` (default `open`; `play` waits for a `play:` action or the API). A loop lasts until its last key.

Properties: `at: [dx, dy]` (canvas units from the element's place), `zoom` (a number, `[x, y]` or `[x, y, z]`; 0 reads as the smallest scale), `turn: [x, y, z]` (degrees added), `alpha` (0..255 of the element's own opacity), `color` (`'#RRGGBB'`), `text` (a text element's text), `size: [w, h]` (canvas size of a single element, either may be `auto`), `shown` (`true`/`false`, switching at the key). Curves: `linear`, `step`, `ease-in`, `ease-out`, `ease-in-out` or a bezier `[x1, y1, x2, y2]`. Keys are whole ticks.

The client interpolates natively; the server sends one packet per segment, not one per tick. Hovering cannot start motion (Dialog hovers never reach the server).

## Timelines (`timelines/<id>.yml`)

```yaml
format: 1
page: shop               # the page it plays on
ticks: 60                # length
after: close             # close (default) | stay
channels:
  - {element: panel, set: alpha, keys: {0: 0, 10: 255}, curve: ease-out}
  - {element: star, set: at, keys: {0: [0, -30], 20: [0, 0]}, curves: {0: ease-out}}
  - {element: title, set: shown, keys: {0: false, 20: true}}
signals:
  0: ['sound: block.amethyst_block.chime-0.45-0.8']
  20: ['console: tellraw {player} "Welcome"']
```

A timeline opens its `page` like a menu and starts every channel at once; it closes the menu at the end, or holds the last frame with `after: stay`. `repeat: true` plays it over and over (signals every turn; their ticks stay below `ticks`). A channel's `set` names one of the properties above; key ticks lie within `0..ticks`. `signals` map ticks to `sound:`, `console:` (`{player}` is the viewer) and `say:` only, and never close the menu. Optional `permission`. Play one with `/lumamenu timeline <id>` or the API; moving to another page ends the timeline and leaves that page open.

## Cinematic pages

`cinematic: true` (or a section) flies the player's camera out and shows a stand-in of the player: `distance`, `side`, `height`, `pitch`, `ticks`, `slide`, `orbit`, `subject-height`, `subject-radius`, `look-at-camera`, `shots.<name>` (other camera spots, switched by the API), `clear-view` (hides blocks around the player for them only), `light: 1..15`, `set: <name>` (builds `sets/<name>.nbt` for them only), `fade: <ticks>` (blackout between shots), `backdrop: '#RRGGBB'`, `hide-entities` (hides every other entity — players, mobs, armor stands, item frames, displays and furniture — for them only). The world itself is never changed; every block and entity change goes to that player alone. The camera and stand-in need 1.21.9 (Mannequin) on both the server and that player's client; otherwise the same page opens as a plain menu. A set's bottom layer sits on the block the player stands on or in (a slab, a carpet); the stand-in and the camera are raised onto it. While the stand-in is shown, the player's own passengers (cosmetics, name tags from other plugins) ride it for that player.
