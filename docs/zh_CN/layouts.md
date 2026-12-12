# 布局参考

布局文件是 `plugins/LumaMenu/layouts/<id>.yml`。未知字段会让 reload 报错而不是被忽略；整个 reload 成功之前不会替换任何内容。随包的 `showcase.yml`（功能一览）和 `motion.yml`（页面动效与时间线）都是可运行的示例。

## 文件

```yaml
format: 4                # 布局格式版本，必须是 4
id: shop                 # 必须等于文件名；[a-z0-9][a-z0-9_-]{0,63}
permission: myserver.shop
session:                 # 会话初始值，同一文件的所有页面共享
  notice: ''
data: {}
forms: {}
pages:
  shop:                  # 页面 ID 在所有文件中唯一
    title: 商店
    on-open: ['sound: ui.button.click']
    elements:
      panel: {panel: theme, size: [300, 170], header: 22, at: [226, 90], layer: -1}
      title: {text: '&l商店', color: '@title', align: left, wrap: 120, lines: 1, at: [140, 16]}
      star: {item: 'minecraft:nether_star', size: [28, 28], hint: '{notice}', at: [226, 80]}
      buy: {button: 购买, look: theme, tone: primary, size: [60, 20], click: ['notice: 已购买', 'play: pop'], at: [226, 140]}
    motion:
      enter: {ticks: 6, curve: ease-out, from: {zoom: 0.9, alpha: 51}}
      leave: {ticks: 4, curve: ease-in, to: {alpha: 25}}
      loops:
        spin: {element: star, turn: {0: [0, 0, 0], 40: [0, 0, 360]}, repeat: forever}
        pop: {element: buy, zoom: {0: 1, 3: 1.2, 8: 1}, curve: ease-out, start: play}
```

- 文件字段：`format`、`id`、`title`、`permission`、`theme`、`look-down`、`corner-close`、`close-with-escape`、`reach-up`、`on-open`、`on-close`、`area`、`cinematic`、`session`、`data`、`forms`、`collections`、`entries`、`messages`、`samples`、`characters`、`pages`。
- 页面字段：`title`、`permission`、`elements`、`grids`、`motion`、`area`、`reach-up`、`look-down`、`corner-close`、`close-with-escape`、`on-open`、`on-close`、`cinematic`。页面没写的取文件级的值（`elements`、`grids`、`motion` 只在页面上写）。
- 不写 `theme:` 时布局跟随玩家主题，每个主题各编译一份。
- 按钮点击声用页面所画主题的 `click-sound`：写了 `theme:` 的布局用该主题；各主题外观相同的页面不另编译，用默认主题，不随玩家选择变化。
- 用 YAML 锚点（`frame: &frame {...}` / `frame: *frame`）在页面之间复用元素。
- 旧格式文件用 `tools/convert_format4.py` 和 `tools/convert_motion.py` 一次性转换（需要 `ruamel.yaml`）。

## 坐标

- 画布 452×180 单位，原点在左上角，Y 向下。`at: [x, y]` 是元素**中心**；`layer` 只是图层顺序（越大越靠前），不是距离。`group` 子元素的 `at` 叠加父组。
- 画面可以超出画布，点击区会被裁到画布内。`reach-up: <9 的倍数, ≤90>` 让点击区在屏幕放得下时向画布上方延伸。
- `area: [w, h]` 以中心缩小画布：宽为偶数，高为 `180 − 18k`。
- `corner-close: true`（默认）在右上角 10×9 单位画 ×，页面自带 `close` 控件时不画。`corner-close: false` 改用原生“关闭”按钮，画布 Y ≥ 162 不能放点击区。
- 最后两行（Y ≥ 162）有可点控件时，Esc 要等按移动键才收起；想要 Esc 立即关闭就把控件放高一点。

## 元素

每个元素只写一个**种类键**，它的值就是这个种类的主值：

| 种类键 | 值 | 主要字段 | |
| --- | --- | --- | --- |
| `panel` | `theme` | `size` `header` | 主题外框：外晕、描边、高光、标题栏、角饰。放最低层（`layer: -1`）。 |
| `card` | `theme` | `size` | 主题信息卡，可点。 |
| `badge` | `theme` | `size` | 缺角小方块。 |
| `button` | 文字 | `size` `look: flat\|vanilla\|theme` `tone: normal\|primary\|disabled` `icon` `icon-size` | 用 `look: theme` 跟随主题。 |
| `tab` | 文字 | `selected` `icon` `icon-size` | 主题标签。 |
| `text` | 文字 | `font-size`（8）`align` `wrap` + `lines` `alpha`（4..255）`font` | 支持 `&`/`§` 颜色与格式、`&#RRGGBB`。服务端按 26.3 真实字宽换行；静态文字放不下时 reload 报错，动态文字以“…”截断。 |
| `bar` | `0..1`、`a/b` 或 `n%` | `size` | 进度条（可用变量）。 |
| `rect` / `line` / `frame` | 颜色 | `size` / `thickness` | 纯色平面；`frame` 画四边。 |
| `group` | 子元素 | | 子元素一起移动；`at` 可写 `'{变量}'`（自身与上下级不能有 `turn`/`stretch`）。 |
| `item` / `block` | 物品 ID | `model` `profile` `tints` `bounds` `dim` | 未旋转、正方形、无 `profile`/`tints`/`bounds`、非变量时，按物品栏图标的可见面画成 TextDisplay（每面一个，显示玩家资源包里的真实贴图，光照与物品栏一致，不受世界光照和光影影响；需开启 `block-icons`）。其余情况为物品展示实体：旋转或缩放过的、`model: '{变量}'`、玩家头、被页面 `motion` 循环移动的、随世界变化的指南针/时钟、默认带附魔光效的物品、箱子/头颅/砧/盾牌等特殊模型，以及一页面实体超过 256 个时。`minecraft:` 以外带命名空间的 ID 是 CraftEngine 物品；只有一张贴图的 CraftEngine 物品画成字形（`model: '{变量}'` 的值是这种物品时也一样）。`profile` 用于 `minecraft:player_head`；`dim: true` 显示为变黑图标。 |
| `image` | 图片 | `size` `tintable` | `images/` 下的 PNG、`minecraft:item/…` / `minecraft:block/…` 贴图、`craftengine:image/<id>`、`craftengine:item/<id>`、`craftengine:<包>/<路径>`，或 `'{变量}'`（images 下的 PNG、CraftEngine 贴图或平面物品）。按原比例放进框内。除原版贴图外都用 TextDisplay 字形绘制，不受世界光照影响；PNG 超过 256 像素会自动切块，高度超过 512 的只能作固定来源。 |
| `grid` | 间距 | `size` `color` | 调试用的坐标线，不是物品网格。 |

通用字段：`at`、`layer`、`size: [w, h]`（任一边可写 `auto`）、`zoom`（等比，0.01..100）、`stretch: [x, y, z]`、`turn: [x, y, z]`（度）、`hidden: true`（不编译）、`show-if: '{变量}'`（必须得到 `true`/`false`，group 子元素继承）、`color`（`'#RRGGBB'`、`'@令牌'` 或 `'{变量}'`）、`click`、`double-click`、`hint`（字符串或列表，可用 `&` 颜色）、`permission`、`passive: true`（只显示不可点）。

只有 `text`、`button`、`tab`、`card`、`item`、`block`、`image` 能写 `click`/`hint`。每页最多 256 个显示实体。

## 主题

颜色写 `'@令牌'`（要加引号）：`panel`、`panel-border`、`panel-glow`、`panel-highlight`、`header`、`header-line`、`title`、`text`、`muted`、`accent`、`accent-dark`、`accent-light`、`accent-text`、`on-accent`、`button`、`button-border`、`button-shade`、`disabled`、`disabled-border`、`card`、`card-border`、`track`、`slot-empty`，以及可选的 `panel-shade`、`panel-inset`、`header-gem`、`card-stripe`、`card-light`、`button-light`、`button-text`。主题写在 `themes.yml`（文件内有说明）；玩家用 `/lumamenu theme` 或 `theme:` 动作选择。

## 动作

`click` 和 `double-click` 可写字符串或列表。同时写了 `double-click` 时，单击会等 6 tick 看是否双击。整条动作链执行完后只重画变化处。

| 动作 | |
| --- | --- |
| `page: <页面>` / `back` / `home` / `close` | 换页（会话保留）/ 上一页 / 首页 / 关闭 |
| `run: <指令>` | 先关闭菜单，再由玩家执行指令（除非指令里打开了新菜单） |
| `run-here: <指令>` | 玩家执行指令，菜单保持打开并刷新 |
| `console: <指令>` | 先关闭，再由控制台执行 |
| `set: <键> <值>` / `toggle: <键>` / `notice: <文字>` | 修改会话值（键须在 `session:` 声明） |
| `form: <id>` | 显示 `forms.<id>`；后面的动作在提交后执行 |
| `theme: <名字>` | 切换玩家主题 |
| `say: <文字>` | 纯文本聊天消息 |
| `sound: <ID>[-音量[-音调]]` | 播放声音（`block.note_block.bell` 或 `UI_BUTTON_CLICK`） |
| `callback: <值>` | 交给 API 调用方的回调 |
| `calibrate` | 重新定位 |
| `play: <循环>` / `stop: <循环>` | 播放 / 停止本页 `motion.loops` 里的循环 |
| `slot: <网格> <格>` / `entry: <集合> <ID>` | 网格条目 |

`on-open`、`on-close` 只允许 `say` 和 `sound`。

## 数据与会话

- `{名字}` 可用于文字、颜色、`show-if`、图片与物品 ID、`model`、`profile`、`tints`、进度条的值和 group 的 `at`。内置：`{player}`、`{uuid}`、`{server}`、`{page}`、`{theme}`。
- `session:` 是会话初始值（字符串），同一文件的页面共享，每个新会话重置。
- `data:` 按顺序求值。`type: literal | session | papi | skript | external`，配 `source`，可选 `values`（映射，如 `{'true': 开, 'false': 关}`）、`fallback`、`preview`、`max-length`。
- 数据值只当数据：值里的 `%占位符%` 不会再次展开。

## 表单

```yaml
format: 4
id: search
session:
  q: ''
forms:
  search:
    title: 搜索
    submit: 搜索
    cancel: 返回
    fields:
      q: {label: 物品名字, initial: '{q}', max-length: 24}
pages:
  search:
    elements:
      find: {button: 搜索, look: theme, size: [60, 20], at: [226, 90], click: ['form: search', 'run-here: shop search {q}']}
      query: {text: '上次搜索：{q}', wrap: 200, lines: 1, at: [226, 120]}
```

`form: search` 把菜单的 Dialog 换成原生输入框 Dialog，画面保留；答案写进会话值 `q`，再执行后续动作。取消或 Esc 回到菜单。`max-length` 1..256，同时决定输入框大小（≤48 单行，更长最多 8 行）。

## 网格与集合

- 页面 `grids.<id>`：`collection`、`slots`（≤64）、`columns`、`at`（第一格中心）、`step: [x, y]`、`size: [w, h]`、`background`（`theme` 或图片）、`icon-at`、`icon-size`、`model-size`、`text-x`、`color`、`items`、`empty-label`、`empty-click`、`unknown-label`。格子按行从左到右、行向下排列。
- `collections.<id>`：`external: true`（由 API 提供）或 Skript 列表（`load`、`list`、`status`、`loading`、`ready`、`write`、`token`、`result`，可选 `edit-session`）。
- `entries.<id>`：`label`、`model` 或 `image`、`click`、`hint`。label 与 hint（以及 `empty-label`、`unknown-label`）可以使用 `{数据}`。`entry: <集合> <ID>` 可以从任何控件执行条目，集合处于编辑状态时改为加入/移出。

## 页面动效（`motion:`）

写在页面里（见文件示例）：

- `enter` / `leave`：整个菜单打开、关闭时的过场。`ticks`（默认 8）、`curve`（默认进场 `ease-out`、离场 `ease-in`），`enter.from` / `leave.to` 写起止状态：`at: [dx, dy]`、`zoom`（一个数或 `[x, y]`）、`alpha`（0..255）。
- `loops.<id>`：移动单个元素（及其子元素）。`element`，再写**一个**属性，值是以 tick 为键的关键帧；`curve`（默认 `linear`）、`curves: {tick: 曲线}`（只改从该关键帧开始的那一段）、`repeat: once | forever | bounce`（默认 `once`）、`start: open | play`（默认 `open`；`play` 由 `play:` 动作或 API 启动）。循环的长度就是最后一个关键帧的 tick。

属性：`at: [dx, dy]`（相对原位的画布单位）、`zoom`（一个数、`[x, y]` 或 `[x, y, z]`，0 视为最小）、`turn: [x, y, z]`（叠加的度数）、`alpha`（0..255，乘以元素本身的不透明度）、`color`（`'#RRGGBB'`）、`text`（文字元素的内容）、`size: [w, h]`（单个元素的画布尺寸，任一边可写 `auto`）、`shown`（`true`/`false`，在关键帧处切换）。曲线 `linear`、`step`、`ease-in`、`ease-out`、`ease-in-out` 或 4 个数的贝塞尔 `[x1, y1, x2, y2]`。关键帧必须是整数 tick。

客户端原生插值，服务端每段只发一次包，不逐帧发包。悬停不能触发动效（Dialog 悬停不通知服务端）。

## 时间线（`timelines/<id>.yml`）

```yaml
format: 1
page: shop               # 在哪个页面上播放
ticks: 60                # 总长
after: close             # close（默认）| stay
channels:
  - {element: panel, set: alpha, keys: {0: 0, 10: 255}, curve: ease-out}
  - {element: star, set: at, keys: {0: [0, -30], 20: [0, 0]}, curves: {0: ease-out}}
  - {element: title, set: shown, keys: {0: false, 20: true}}
signals:
  0: ['sound: block.amethyst_block.chime-0.45-0.8']
  20: ['console: tellraw {player} "欢迎"']
```

时间线像菜单一样打开 `page`，所有通道同时开始；结束时关闭菜单，`after: stay` 则停在最后一帧。`repeat: true` 会循环播放（信号每轮都发，tick 须小于 `ticks`）。通道的 `set` 用上面的属性名，关键帧 tick 在 `0..ticks` 内。`signals` 以 tick 为键，只允许 `sound:`、`console:`（`{player}` 换成观看者）和 `say:`，都不会关闭菜单。可选 `permission`。用 `/lumamenu timeline <id>` 或 API 播放；切到别的页面时时间线结束，那个页面保持打开。

## 镜头页

页面写 `cinematic: true` 或设置项，玩家的镜头会飞出并显示一个玩家替身：`distance`、`side`、`height`、`pitch`、`ticks`、`slide`、`orbit`、`subject-height`、`subject-radius`、`look-at-camera`、`shots.<名字>`（其他机位，经 API 切换）、`clear-view`（只对本人隐藏玩家周围方块）、`light: 1..15`、`set: <名字>`（对本人搭出 `sets/<名字>.nbt`）、`fade: <tick>`（换场黑屏）、`backdrop: '#RRGGBB'`、`hide-entities`（只对本人隐藏其他所有实体：玩家、生物、盔甲架、物品展示框、展示实体与家具）。世界本身不改动，所有方块和实体变化只发给本人。镜头和替身需要服务端与该玩家客户端都至少 1.21.9（Mannequin），达不到时同一页按普通菜单打开。布景底层放在玩家脚下（或脚所在的半砖、地毯）那一格，替身和镜头随之抬到底层上面；替身显示期间，玩家自己的乘客（其他插件的装饰品、名牌等）对本人改骑在替身上。
