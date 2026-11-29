package top.dzhz.plugin.template.pages

import com.xjtu.toolbox.plugin.api.PluginContext
import com.xjtu.toolbox.plugin.api.PluginPage
import com.xjtu.toolbox.plugin.api.UiBadgeNode
import com.xjtu.toolbox.plugin.api.UiBadgeTone
import com.xjtu.toolbox.plugin.api.UiColumnNode
import com.xjtu.toolbox.plugin.api.UiGridNode
import com.xjtu.toolbox.plugin.api.UiIconButtonNode
import com.xjtu.toolbox.plugin.api.UiIconNode
import com.xjtu.toolbox.plugin.api.UiImageNode
import com.xjtu.toolbox.plugin.api.UiKeyValueNode
import com.xjtu.toolbox.plugin.api.UiListItemNode
import com.xjtu.toolbox.plugin.api.UiNode
import com.xjtu.toolbox.plugin.api.UiProgressNode
import com.xjtu.toolbox.plugin.api.UiRowNode
import com.xjtu.toolbox.plugin.api.UiTextNode
import com.xjtu.toolbox.plugin.api.UiTextStyle
import top.dzhz.plugin.template.caption
import top.dzhz.plugin.template.section

/** 数据展示：列表项、键值行、进度、徽章、图片、图标。 */
internal class DisplayPage(private val ctx: PluginContext) : PluginPage() {

    override fun id(): String = "display"

    override fun title(): String = "数据展示"

    /**
     * 宿主白名单里的全部 68 个语义名，按用途分组；最后一组放一个不认识的名字。
     * 名字是「语义名」，不是图标库的类名——宿主换图标集时插件不用改。
     */
    private val iconGroups: List<Pair<String, List<String>>> = listOf(
        "校园 / 学习" to listOf(
            "calendar", "grade", "book", "card", "bell", "school", "exam", "task",
            "classroom", "seat", "canteen", "bus", "doc", "time", "star", "warning", "check",
        ),
        "通用操作" to listOf(
            "refresh", "sync", "search", "filter", "settings", "info", "help", "add",
            "edit", "delete", "close", "more", "share", "copy", "link", "open",
            "download", "upload",
        ),
        "网络 / 账号" to listOf("wifi", "signal", "cloud", "lock", "key", "login", "logout", "user"),
        "文件 / 媒体" to listOf("file", "folder", "save", "image", "camera", "video", "music"),
        "时间 / 记录" to listOf("timer", "history"),
        "交流 / 位置" to listOf("mail", "chat", "call", "group", "location", "map"),
        "数据 / 钱" to listOf("money", "pay", "chart", "trend"),
        "杂项" to listOf("error", "success", "bug", "tool", "code", "lightbulb"),
        "不在名单里" to listOf("not_in_list"),
    )

    override fun render(): UiNode = UiColumnNode(
        spacingDp = 12,
        children = listOf(
            section(
                "列表项",
                "标题 + 可选副标题 + 可选右侧文字；actionId 非空时整行可点",
                UiListItemNode(title = "有副标题和右侧文字", subtitle = "副标题写这里", trailing = "右侧"),
                UiListItemNode(title = "可以点", subtitle = "点了会 toast", actionId = "row_click"),
                UiListItemNode(title = "只有标题"),
            ),
            section(
                "键值行",
                "左边标签右边值，成绩、余额一行一条",
                UiKeyValueNode("学号", "2023012345"),
                UiKeyValueNode("本学期学分", "23.5"),
                UiKeyValueNode("绩点", "3.82", secondary = true),
                UiKeyValueNode("校园卡余额", "¥ 86.40"),
            ),
            section(
                "进度条",
                "value 夹到 0..1；label 可省",
                UiProgressNode(value = 0.68f, label = "借阅额度 13/20"),
                UiProgressNode(value = 0.24f, label = "本月消费 ¥24 / ¥100"),
                UiProgressNode(value = 1f, label = "已完成"),
            ),
            section(
                "徽章",
                "三种色调：中性 / 主色 / 警告",
                UiRowNode(
                    children = listOf(
                        UiBadgeNode("可预约"),
                        UiBadgeNode("已选", UiBadgeTone.Accent),
                        UiBadgeNode("已满", UiBadgeTone.Warning),
                    ),
                ),
            ),
            section(
                "图片",
                "宿主用 Coil 加载，断网时显示占位块",
                UiImageNode(url = "https://picsum.photos/id/1025/900/420", heightDp = 140),
            ),
            section(
                "图标按钮",
                "只有图标的圆形按钮：40dp 触控区、按下有涟漪；enabled = false 时变灰、点不动（读屏会报「不可用」）",
                UiRowNode(
                    spacingDp = 12,
                    children = listOf(
                        UiIconButtonNode("refresh", "icon_button", description = "刷新"),
                        UiIconButtonNode("add", "icon_button", description = "新建"),
                        UiIconButtonNode("delete", "icon_button", description = "删除"),
                        UiIconButtonNode("refresh", "icon_button", enabled = false, description = "停用的刷新"),
                        UiIconButtonNode("not_in_list", "icon_button", description = "名字不在白名单"),
                    ),
                ),
            ),
        ) + iconGroups.mapIndexed { index, (group, names) ->
            section(
                "图标 · $group（${names.size} 个）",
                when {
                    index == 0 -> "名字是宿主的语义名，不是图标库类名；白名单只增不减"
                    group == "不在名单里" -> "不在名单里的画灰色占位，不崩也不会空白"
                    else -> ""
                },
                UiGridNode(
                    columns = 4,
                    children = names.map { name ->
                        UiColumnNode(
                            spacingDp = 6,
                            children = listOf(
                                UiIconNode(name),
                                UiTextNode(name, style = UiTextStyle.Caption, secondary = true),
                            ),
                        )
                    },
                ),
            )
        } + caption("完整名单见宿主的 docs/plugins.md，以及 wiki 的《插件 API 文档（v2）》。"),
    )

    override fun onAction(actionId: String, value: String?) {
        when (actionId) {
            "row_click" -> ctx.toast("列表项被点了")
            "icon_button" -> ctx.toast("图标按钮被点了")
        }
    }
}
