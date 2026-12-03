# LumaMenu

Paper/Leaf 1.21.6–26.3 菜单引擎：画面由只发给本人的展示实体绘制，点击和悬停由原版 Dialog 处理。玩家不用装模组，只需接收资源包。

## 功能

- 文字、矩形、按钮、分组、物品/方块模型，支持旋转和拉伸
- 四角点击定位（每人最多 5 个预设），按实际变换计算点击区域
- 兼容（保留光影）与增强两种显示模式
- 动作、单击/双击、页面事件、表单、主题
- 页面动效（`motion:`）、时间线（`timelines/`）、镜头页（`cinematic:`）
- 镜头页机位切换与绕行、清场补光、背景墙、隐藏实体；替身装备事件 `LumaMenuStandInEvent`
- 物品/方块元素 `dim: true` 显示为变黑图标

## 文档

中文 [docs/zh_CN](docs/zh_CN/guide.md)（指南、布局参考、API），English [docs/en](docs/en/guide.md)。消息语言由 `config.yml` 的 `language`（`en`/`zh_CN`）决定。

## 运行环境

Paper 或 Leaf 1.21.6–26.3、Java 21+、PacketEvents 2.14.0；客户端 1.21.6–26.3（低于 26.3 只有兼容模式，各版本差别见指南）；把 `plugins/LumaMenu/resourcepack/` 导出的资源包合并进服务器资源包。

## 命令

| 命令 | 说明 |
| --- | --- |
| `/lumamenu open [页面]` | 打开页面（未校准时先校准） |
| `/lumamenu calibrate` | 定位校准 |
| `/lumamenu mode [compatible\|enhanced]` | 切换显示模式 |
| `/lumamenu reload [文件]` | 重新编译布局（管理员） |
| `/lumamenu timeline <时间线\|stop> [玩家]` | 播放或停止时间线（管理员） |

示例在 `src/main/resources/defaults/<语言>/`，动效演示：`/lumamenu open motion`，时间线演示：`/lumamenu timeline motion-intro`。

## API

通过 `ServicesManager` 获取 `dev.lumamenu.LumaMenuApi`，在主线程调用。

## 构建

```
./gradlew build
```

需要 Java 25 构建（产物是 Java 21 字节码，按 Paper 1.21.6 API 编译），依赖从 PaperMC 与 CodeMC 仓库下载。完整引擎检查（`./gradlew check`）还需要服务端：

```
export LUMAMENU_LOCAL_CLASSPATH=<Paper/Leaf 26.3 服务端 jar 及其依赖库>
export LUMAMENU_PACKETEVENTS_JAR=<packetevents-spigot-2.14.0.jar>
./gradlew check build
```

## 许可

Apache License 2.0 + Commons Clause，见 `LICENSE` 与 `NOTICE`。
