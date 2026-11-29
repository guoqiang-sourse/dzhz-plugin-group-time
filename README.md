# 岱宗盒子插件模板

一个能直接跑起来的插件骨架：一个页面把所有宿主支持的界面组件都摆了一遍，照着改就是你的插件。

- **不依赖 Compose**：界面用宿主给的 `UiNode` 描述，盒子自己用 miuix 渲染 —— 深色模式、主题色、字阶、圆角、动效自动跟盒子一致。
- **一个小 APK**：整个插件约 2–3 MB，没有 Compose / lifecycle / 协程。
- **包格式是 zip**：`dzhz.plugin.json` + `dzhz.plugin.sig` + 你的 APK，由 `package.py` 生成并签名。

## 目录

```
plugin-api/       宿主 API 的副本（PluginApi.kt / PluginUi.kt），不要改
plugin/           你的插件：TemplatePlugin / TemplatePage / TemplateTool
plugin.manifest.json   清单模板（id、名字、页面、工具、版本号）
package.py        打 zip 包 + 签名
signing/          签名私钥（首次打包自动生成，不要提交）
```

## 三步

**1. 改身份**。`plugin.manifest.json` 里的 `id`（小写字母开头，2–32 位，能带 `.` `_`）、`name`（1–14 字）、`author`；
`plugin/build.gradle.kts` 里的 `namespace` / `applicationId`；
`plugin/src/main/AndroidManifest.xml` 的 `android:label`；
包名（`top.dzhz.plugin.template`）改了就同步改源码目录和 `dex.entryClass`。

**2. 写页面**。`TemplatePage.render()` 返回一棵 `UiNode` 树。状态放字段里，改完调 `invalidate()`；用户操作从 `onAction(actionId, value)` 回来。

**3. 构建打包**。

```bash
./gradlew :plugin:assembleDebug
python3 package.py plugin/build/outputs/apk/debug/plugin-debug.apk
```

产物是一个 zip。装进盒子：**插件 → 右上角设置 → 从文件安装**。

## 页面在首页长什么样

`pages[]` 的每一项除了 `id` / `title` / `group`，还能带三项：

```json
{ "id": "text", "title": "文字与样式", "group": "基础",
  "icon": "doc", "iconColor": "#7C4DFF", "shortcut": true }
```

- `icon`：宿主图标白名单里的名字（`calendar` `grade` `book` `card` `bell` `school` `exam` `task` `classroom` `seat` `canteen` `bus` `doc` `download` `upload` `user` `time` `star` `warning` `check`），不写按类型给默认（dex 拼图 / web 地球）；
- `iconColor`：`#RRGGBB`，不写按类型给默认（dex 橙 `#F97316` / web 蓝 `#3B82F6`，跟列表里的类型徽章同色）；
- `shortcut`：默认 `true`，表示可以放到首页当快捷方式。`false` 就只能在插件侧栏里进（「关于」「设置」这种页建议关掉）。

能放首页的页面会进盒子的服务目录：首页最后那一组「插件」、首页编辑态的「添加卡片」面板（一个插件一段，段名是插件名）、全局搜索。

两种加法：插件页右上角菜单左边有个**加号**（加了变**对号**，再点可以移除），或者首页编辑态里自己加。首页卡片是**大字页面标题 + 小字插件名**，所以 `title` 要写清这一页是干什么的。

第一次遇到能上首页的页面时，盒子会给首页补一组「插件」；之后加不加、放哪儿，都是用户自己定。web 插件只有一个网页，天然就是公开页。

## 能用的组件

| 节点 | 作用 |
|---|---|
| `UiColumnNode(children, spacingDp)` | 竖排 |
| `UiRowNode(children, spacingDp)` | 横排，子节点垂直居中 |
| `UiTextNode(text, style, secondary, maxLines)` | 文字，`style` 有 Display / Title / Section / Body / Caption |
| `UiCardNode(child)` | 卡片，里面放任意节点 |
| `UiButtonNode(label, actionId, style, enabled)` | 按钮，三种外观 Filled / Tonal / Plain |
| `UiListItemNode(title, subtitle, trailing, actionId)` | 设置页那种行 |
| `UiFieldNode(label, value, actionId, hint)` | 输入框，每改一个字回传整段文本 |
| `UiIconNode(name, sizeDp)` | 图标，名字取自宿主白名单（只展示，点不了） |
| `UiIconButtonNode(name, actionId, enabled, sizeDp, description)` | 图标按钮（圆形，带按压反馈），点了回传 `actionId`；`enabled = false` 时变灰 |
| `UiImageNode(url, heightDp)` | 网络图片（宿主用 Coil 加载） |
| `UiDividerNode()` | 分隔线 |
| `UiSpacerNode(heightDp)` | 留白 |
| `UiLoadingNode(text)` | 加载中 |
| `UiEmptyNode(title, subtitle)` | 空状态 |

工具通过 `dex.tools[]` 声明。`name`、`definition.function.name` 和 `PluginTool.name()` 使用同一个原名，宿主会为模型生成唯一的工具标识。`echo` 要求一个字符串 `text`，通过参数校验后，宿主才调用 `PluginTool.execute(argsJson)`。

`apiVersion` 要与目标盒子版本的 `PluginApi.VERSION` 一致。用空参数工具时可以省略 `parameters`。可用的 JSON Schema 关键字和调用约定见[宿主插件文档](https://github.com/xjtu-dzhz/dzhz/blob/dev/docs/plugins.md)。

## 签名与更新

盒子对插件用 TOFU：**第一包装进来时记住签名者**（公钥 SPKI 的 sha256），之后同一个 `id` 的更新必须用同一把私钥签、`versionCode` 更大，否则拒装。

所以：

- `signing/plugin-ec.pem` 是你的身份，**别弄丢**，也别提交到仓库（`.gitignore` 已经挡了）；
- 换机器就把这把钥匙拷过去；
- 想换钥匙只能让用户先卸载再重装。

## plugin-api 是副本（不在本仓库里）

`plugin-api/src/main/java/.../api/` 下的 `PluginApi.kt` 和 `PluginUi.kt` **不在本仓库里**（`.gitignore` 挡了），它们是构建时从盒子仓库拉的副本：

- 平时不用管：`./gradlew :plugin:assembleDebug` 之前会自动补上缺的文件；
- 想立刻刷新到最新一份：`./sync-api.sh`，或者 `./gradlew :plugin-api:syncPluginApi -PsyncApi`；
- **不要在这两个文件里改东西**——宿主加了节点或字段，请去改盒子仓库的 `plugin/api/`，这边重新拉就同步了。字段只增不改，旧插件不会被弄坏。

## 注意

- 插件和盒子同进程、同 uid 运行，**权限等同 App**，能读到登录会话和本地数据。只装你信任来源的插件。
- 插件页在主线程 `render()`，别在里面做网络请求或读大文件；数据提前取好放字段里。
- 断网时 `UiImageNode` 会显示占位块，这是正常的。

## 许可证

[GPL-3.0](./LICENSE)，和盒子本体 [xjtu-dzhz/dzhz](https://github.com/xjtu-dzhz/dzhz) 一致。
