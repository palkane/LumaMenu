# LumaMenu 使用指南

LumaMenu 用只发给本人的展示实体绘制菜单，点击和悬停交给透明的原版 Dialog 处理。玩家不用装模组，只需接收服务器资源包。

## 运行环境

- Paper 或 Leaf **1.21.6–26.3**，Java **21** 及以上
- PacketEvents **2.14.0**
- 一个能合并 LumaMenu 资源包的服务器资源包
- 可选：PlaceholderAPI（`papi` 数据）、Skript + skript-reflect（`skript` 数据、集合）、CraftEngine（CE 图片与物品）

启动时会检查服务端和 PacketEvents 版本，不符合就停用自身。

玩家客户端需要 **1.21.6–26.3**（同版本直连或经 ViaVersion 都可以），参数按每个玩家的客户端版本选择。较旧的客户端少以下内容：

| 客户端 | 差别 |
| --- | --- |
| 26.3 | 全部功能 |
| 1.21.6–26.2 | 只能用**兼容**模式（增强模式的世界着色器只做了 26.3） |
| 1.21.6–1.21.8 | 另外：镜头页按普通菜单打开（没有 Mannequin，不飞镜头、无替身）；服务端低于 1.21.9 时所有玩家都这样 |
| 1.21.6–1.21.10 | 另外：Dialog 正文没有内边距，定位与 1.21.11 起的客户端不通用，换客户端版本要重新定位；`reach-up` 上延区比新客户端少 4 像素 |

服务端字宽按 26.3 计算；1.21.6–1.21.10 与 26.2 有少量罕见字符宽度不同（ASCII 和常用汉字相同），静态文字恰好贴边时可能差一点。

## 安装

1. 把 `LumaMenu-<版本>.jar` 和 PacketEvents 放进 `plugins/`，启动一次。
2. 插件生成 `plugins/LumaMenu/`：`config.yml`、`themes.yml`、示例布局和 `resourcepack/lumamenu-26.3.zip`。新安装时，服务器 JVM 语言为中文就用中文，否则用英文（`config.yml` 的 `language`）。
3. 把 `resourcepack/lumamenu-26.3.zip` 合并进玩家下载的资源包（见下文）并发布。
4. 进服接收资源包，执行 `/lumamenu open`。第一次会先要求定位。

首次定位默认先点左上两次，再点右下两次，共四次。窗口或 GUI 缩放变化时，点击顶部的尺寸提示，可以直接切换已有档案，或点「直接校准」后依次点击两个十字中心。快速校准假设视野角度不变，成功后覆盖当前档案并保留名称，不会新建档案。十字不在可点范围内时可换范围；视野角度也变了请用 `/lumamenu calibrate` 完整定位。

## 资源包

资源包里有点击区字体、图片模型和几个核心着色器（`gui`、`text`、`item`、`entity`、`position_color`、`position_tex_color`、`glint`）。基础目录是 26.3 的着色器；较旧的客户端由 overlay 按资源包格式换回各自版本的原版着色器，并带上准星、屏幕变化提示、焦点框、隐藏底栏按钮和去模糊的移植版本（`pack.mcmeta` 同时写新旧两套格式字段）。合包工具必须保留 overlay 目录和 `pack.mcmeta` 的 `overlays`，否则旧客户端会加载 26.3 的着色器而出错。增删图片或改了与资源包有关的选项（`hide-warning`、`background-blur`、`hide-focus-outline`、`escape-footer`、`replace-crosshair`、`resource-namespace`）或首次升级到带 `zoom` 的版本后，要重新导出并合包；`/lumamenu reload` 和 `/lumamenu export` 都会重写 zip。

**保留背景模糊（默认开启）**：服务端和客户端均为 26.3 时生效。配置缺少 `background-blur` 时按 `true` 处理，已有的 `false` 不会被覆盖。升级后首次启用或修改此选项时，需重新导出并合包。普通界面沿用客户端的模糊强度；打开菜单时，近处的展示实体保持清晰，后方世界仍然模糊。安装客户端模组时，菜单已在模糊之后绘制，无需标记。设为 `false` 或使用旧版本时仍全局去除模糊。

开启后，GUI 模糊需要额外保留一份清晰画面，使用世界实体显示菜单时还会多两次全屏处理。判定依据是深度，不是实体 ID：贴近镜头的其他物体也可能保持清晰。改写深度或透明度的光影、覆盖 `minecraft:post_effect/blur.json` 的资源包可能影响效果。

- **CraftEngine**：在 CraftEngine 的 `config.yml` 里把 `LumaMenu/resourcepack/lumamenu-26.3.zip` 加进 `merge-external-zip-files`，然后 `ce reload all`。如果别的资源包也带 `assets/minecraft/shaders/core/*`，在 `duplicated-files-handler` 里让 LumaMenu 的文件优先。
- **其他资源包管理插件**（ItemsAdder、Nexo、手工资源包）：用该插件“合并外部 zip/文件夹”的功能，或直接把 zip 内容解压进资源包。核心着色器必须是 LumaMenu 的版本；如果你的资源包已经改过同名核心着色器，两边需要手工合并。
- `resource-namespace: minecraft` 把全部资源放到 `minecraft:lumamenu/…` 下，适合不喜欢多出命名空间的合包工具（需重启）。

光影（Iris/OptiFine）会替换核心着色器。默认的**兼容**模式开不开光影外观一致；**增强**模式需要关闭光影。

## 定位

服务器读不到玩家的窗口大小、GUI 缩放和视野，所以没装客户端模组的玩家要定位一次：默认只点左上和右下的十字中心（每角 2 次）。完成后打开检查页 `calibration-check`，显示实际点击区。

- 每人最多保存 5 个预设（`/lumamenu calibrate`），换窗口大小、GUI 缩放或视野时切换。
- GUI 高度与定位时不同时，菜单第一行显示 `screen-change-notice`。改视野检测不到。
- 画布是 452×180 GUI 单位，GUI 缩放小时菜单会变小、小字缺笔画。`zoom: true`（默认）时 GUI 高 H 的玩家菜单放大 H/360 倍（1080p 窗口 3 倍缩放不变），画面和点击区一起放大，Dialog 正文随之加宽（最宽 1024，按 4:3 屏幕留边）；页面放不下时自动缩小倍数。只对 1.21.11 起的客户端生效。
- 水下和岩浆里客户端会缩小视野，菜单拒绝打开。
- 装了可选客户端模组（Fabric）的玩家不需要定位。

## 菜单打开期间

从 0.6.30 起，只按住潜行键时不必等角色站起来，菜单就能显示。无模组玩家在地面刚蹲下就打开菜单时，插件会补偿视角高度的变化，减轻画面上下滑动。按着方向键或跳跃键时，菜单仍会稍等按键释放，以免切换视角后角色继续移动。

如果蹲着打开菜单、松键后返回上一页时，只有新出现的图标和文字从上方滑入，请将服务端升级到 0.6.31 或更新版本。无需修改布局、重新定位或更新资源包。

对该玩家隐藏 Boss 栏、计分板侧边栏、标题与副标题、动作栏，关闭菜单后恢复（标题只显示剩余时间）。聊天栏照常显示，因为提示会发在那里。开启 `hide-experience-bar` 时经验条也会隐藏。

## 命令与权限

| 命令 | 权限 | |
| --- | --- | --- |
| `/lumamenu open [页面]` | `lumamenu.use`（加页面的 `permission`） | 打开页面（默认 `showcase`） |
| `/lumamenu list` | `lumamenu.use` | 列出布局文件及页面 |
| `/lumamenu calibrate` | `lumamenu.use` | 定位预设 |
| `/lumamenu close` | `lumamenu.use` | 关闭自己的菜单 |
| `/lumamenu mode [compatible\|enhanced]` | `lumamenu.use` | 自己的显示模式 |
| `/lumamenu theme [主题]` | `lumamenu.use` | 自己的主题 |
| `/lumamenu reload [文件]` | `lumamenu.admin` | 重新编译全部布局、主题和配置，或只重读一个布局文件；在后台编译，完成接管时才关闭已打开的菜单 |
| `/lumamenu export` | `lumamenu.admin` | 重写资源包 zip |
| `/lumamenu status` | `lumamenu.admin` | 页面数、玩家缓存、会话 |
| `/lumamenu debug [on\|off]` | `lumamenu.admin` | 给实际点击区着色 |
| `/lumamenu edit [文件]` | `lumamenu.admin` | 打开网页编辑器（LumaMenuEditor 附属） |
| `/lumamenu timeline <时间线\|stop> [玩家]` | `lumamenu.admin` | 播放/停止时间线 |
| `/lumamenu bench [间隔] [轮数] [连开数]` | `lumamenu.admin` | 在自己身上逐页压测 |

`lumamenu.use` 默认所有人，`lumamenu.admin` 默认 OP。别名 `/luma`。

## 配置与语言

`config.yml` 每一项都在文件里有说明。`language: en | zh_CN` 选择消息语言；任意一条文字可以在 `plugins/LumaMenu/lang/<语言>.properties` 里按内置文件的键覆盖（没写的键仍用内置）。修改后执行 `/lumamenu reload`。

## 数据目录

| 路径 | |
| --- | --- |
| `layouts/*.yml` | 菜单（见 [layouts.md](layouts.md)） |
| `themes.yml` | 主题 |
| `timelines/*.yml` | 时间线（页面动效写在布局里） |
| `images/` | `type: image` 用的 PNG |
| `sets/*.nbt` | 镜头布景用的结构文件 |
| `calibration*.properties`、`render-modes.properties`、`player-themes.properties` | 玩家数据；多个服务器可以共用同一个目录 |
| `cache/` | 编译缓存；删掉或过期会自动重建 |
| `resourcepack/` | 导出的资源包 |

多个服务器可以用软链共用一个数据目录；改完后每个服务器各执行一次 `/lumamenu reload`。

## 常见问题

- **点击落在按钮旁边**：定位后改了窗口大小、GUI 缩放或视野，执行 `/lumamenu calibrate`。`/lumamenu debug` 能看到实际点击位置。
- **菜单显示紫黑方块或方框**：合并后的资源包过期，重新导出、合包并发布。
- **reload 失败**：提示里有文件和元素名；整个 reload 成功之前不会替换任何内容。
- **开光影后显示异常**：让玩家切回 `compatible` 模式。
