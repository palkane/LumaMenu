# API

把 LumaMenu 的 jar 作为 `compileOnly` 依赖，在 `plugin.yml` 写 `depend: [LumaMenu]`（或 `softdepend`）。所有调用和回调都在服务器主线程。

```java
LumaMenuApi menus = Bukkit.getServicesManager().load(LumaMenuApi.class);

LumaMenuApi.Handle handle = menus.open(this, player, "shop",
    Map.of("coins", "120"),                       // type: external 数据的值
    action -> {                                   // 本会话的 callback: <值> 动作
        if (action.value().equals("buy")) {
            action.handle().update(Map.of("coins", "100"));   // 只重画变化处
        }
    },
    closed -> getLogger().info(closed.player().getName() + " closed: " + closed.reason()));
```

## LumaMenuApi

| 方法 | |
| --- | --- |
| `open(owner, player, page, values, callback, closed)` | 打开属于你插件的页面，返回 `Handle`；`owner` 停用时自动关闭 |
| `openPage(player, page)` | 打开 LumaMenu 自己的页面（只执行 YAML 动作）；需要时先定位 |
| `pages()` / `page(player)` / `session(player)` | 全部页面 / 玩家当前页面 / 会话 ID |
| `refresh(player)` | 用最新数据和权限重画当前页 |
| `calibrated(player)` / `calibrate(player)` | 是否已定位 / 开始定位 |
| `close(player)` | 关闭玩家的菜单 |
| `mode(player)` / `mode(player, mode)` | 显示模式（`COMPATIBLE`、`ENHANCED`） |
| `play(player, loop)` / `stop(player, loop)` | 当前页 `motion:` 里的循环 |
| `timeline(player, id)` / `stopTimeline(player)` | 时间线 |
| `shot(player, name)` / `redressStandIn(player)` | 切换镜头机位 / 重发替身装备 |
| `MenuIcons.install(provider)`（独立静态入口） | 可选的菜单图标提供者。启用时注册，停用时调用返回的 `Runnable`。`item(id)` 接收展开后的物品或模型 ID，`picture(path)` 接收图片相对路径；返回 `MenuIcons.Icon(字体键, 字符串)`（方形，高 10、ascent 8、含补位总前进 11），没有匹配返回 `null`。不执行文件读写。皮肤、旋转和非空染色保留原模型。 |
| `afterClose(player, then)` | 关闭的菜单离开画面后（镜头飞回、退场动效播完）再执行 `then`；关闭后要接着开下一个菜单时在这里开 |

## Handle

| 方法 | |
| --- | --- |
| `update(values)` | 新的 external 值，只发送变化部分 |
| `open(page)` / `back()` | 会话内换页 |
| `open(page, values)` | 换页并同时换 external 值，只画一次（先 `update` 再 `open` 会先用新值画旧页，造成闪烁） |
| `openForm(form, submitted)` | 显示布局里的 `forms.<form>`；`submitted` 收到全部字段，之后回到菜单 |
| `suspend()` / `resume()` | 不关闭菜单而显示你自己的 Dialog，之后恢复 |
| `close()` / `active()` / `id()` / `player()` / `page()` | |

回调收到 `Action(handle, page, control, value)`；关闭回调收到 `Closed(session, player, reason)`。

## 关闭原因

`CLOSED`、`REPLACED`（打开了别的菜单）、`RELOAD`、`PLAYER_QUIT`、`WORLD_CHANGED`、`TELEPORT`、`INVENTORY_OPENED`、`PLAYER_DIED`、`RESOURCE_PACK_CHANGED`、`OWNER_DISABLED`、`PERMISSION_LOST`、`PLUGIN_DISABLED`、`ERROR`、`DAMAGED`、`SUBMERGED`（眼睛在水或岩浆里；已经提示过玩家，不要重试或报错）。

## 事件

- `LumaMenuClosedEvent`：任意菜单会话结束（`getSession()`、`getPlayer()`、`getPage()`、`getOwner()`、`getReason()`）。
- `LumaMenuStandInEvent`：镜头替身即将穿装备，可修改 `getEquipment()`（六个槽位）。

## Skript（skript-reflect）

```applescript
import:
    org.bukkit.Bukkit

command /shop:
    trigger:
        set {_api} to Bukkit.getPluginManager().getPlugin("LumaMenu").getMenuApi()
        {_api}.openPage(player, "shop")
```

把页面要显示的数据写进 Skript 变量，用 `type: skript` 数据读取；按钮用 `run-here:` 调用你的 Skript 命令。
