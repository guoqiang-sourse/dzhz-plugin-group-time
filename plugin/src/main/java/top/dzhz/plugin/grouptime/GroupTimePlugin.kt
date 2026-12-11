package top.dzhz.plugin.grouptime

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import com.xjtu.toolbox.plugin.api.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.concurrent.thread

class GroupTimePlugin : PluginEntry {
    override fun create(context: PluginContext): Plugin = object : Plugin {
        private val page = GroupPage(context)
        override fun pages(): List<PluginPage> = listOf(page)
        override fun tools(): List<PluginTool> = emptyList()
    }
}

private enum class Tab(val label: String) { Vote("选时段"), Exchange("收集"), Results("结果") }

private enum class TimePicker(val label: String, val end: Boolean, val hour: Boolean) {
    StartHour("开始时间 · 小时", end = false, hour = true),
    StartMinute("开始时间 · 分钟", end = false, hour = false),
    EndHour("结束时间 · 小时", end = true, hour = true),
    EndMinute("结束时间 · 分钟", end = true, hour = false);

    val lastHour get() = if (end) 24 else 23
}

private data class NoticeTarget(val ballot: Ballot, val recipient: NoticeRecipient)
private data class NoticeDraft(val time: TimeRange, val targets: List<NoticeTarget>, val waiting: Int)

private class GroupPage(private val context: PluginContext) : PluginPage() {
    private val store by lazy { GroupStore(context.dataDir()) }
    private var shelf = Shelf()
    private val group get() = shelf.groups.firstOrNull { it.meeting.id == shelf.active }
    private var tab = Tab.Vote
    private var day = 0
    private var name = ""
    private var ranges = emptyList<TimeRange>()
    private var fromDraft: Int? = null
    private var toDraft: Int? = null
    private var timePicker: TimePicker? = null
    private var minuteGroup = 0
    private var editingRange: TimeRange? = null
    private var titleDraft = ""
    private var startDraft = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
    private var daysDraft = 7
    private var code = ""
    private var minimumMinutes = 60
    private var resultPage = 0
    private var storageError = false
    private var privacyAccepted = false
    private var privacyDeclined = false
    private var pendingRemove: UUID? = null
    private var pendingDelete: UUID? = null
    private var pickedMember: UUID? = null
    private var syncBusy = false
    private var received = emptyList<Ballot>()
    private var invalidReplies = 0
    private var memberNotice: MemberNotice? = null
    private var attendance: AttendanceCollection? = null
    private var noticeDraft: NoticeDraft? = null
    private var selectedRecipients = emptySet<UUID>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private val visibleGroup: Group?
        get() = group?.let { saved ->
            if (saved.online?.isOrganizer != true) saved
            else saved.copy(ballots = saved.ballots + received.filter { reply ->
                saved.ballots.none { it.member == reply.member }
            })
        }

    override fun id() = "home"

    override fun onStart() {
        privacyDeclined = false
        privacyAccepted = runCatching { store.hasPrivacyConsent() }.getOrDefault(false)
        if (privacyAccepted) loadGroups()
        invalidate()
    }

    private fun loadGroups() {
        try {
            shelf = store.read()
            storageError = false
            restoreBallot()
            clearReceived()
        } catch (_: Exception) {
            storageError = true
        }
    }

    override fun onResume() {
        if (!privacyAccepted || storageError) return
        group?.let { current ->
            if (current.online?.isOrganizer == false) refreshMemberNotice(current)
            else if (tab != Tab.Vote) refreshOnline(current)
        }
    }

    override fun render(): UiNode {
        if (!privacyAccepted) return privacyNotice()
        if (storageError) return UiEmptyNode("暂时打不开本地小组", "原有数据仍在，请退出页面后重试。")
        val current = visibleGroup ?: return lobby()
        if (current.online?.isOrganizer == false) {
            return full(column(meetingHeader(current), noticeInbox(current), vote(current)))
        }
        return full(column(
            meetingHeader(current),
            full(UiGridNode(3, Tab.entries.map { menu ->
                button(menu.label, "tab:${menu.name}", if (menu == tab) UiButtonStyle.Filled else UiButtonStyle.Tonal, !syncBusy)
            })),
            when (tab) {
                Tab.Vote -> vote(current)
                Tab.Exchange -> if (current.online == null) exchange(current) else onlineExchange(current)
                Tab.Results -> if (current.online == null) results(current)
                    else full(column(
                        syncControls(),
                        attendanceSummary(current),
                        results(current),
                    ))
            },
        ))
    }

    private fun privacyNotice(): UiNode = full(card(
        UiTextNode("使用前请确认", UiTextStyle.Title, bold = true),
        if (privacyDeclined) {
            caption("你已选择暂不使用。可以返回岱宗盒子，或重新查看隐私说明。")
        } else {
            caption("插件使用你填写的昵称和空闲时段。在线应答由创组设备解密，组织者能看到你提交的昵称和时段。会议通知和出席回复均加密，指定成员和组织者可读取各自对应的内容。")
        },
        if (privacyDeclined) {
            button("重新查看隐私说明", "privacy:review")
        } else {
            full(column(
                caption("离线应答由你主动分享，收到应答的人可以读取。请手动填写组员认识的昵称。"),
                button("同意并使用", "privacy:accept"),
                button("暂不使用", "privacy:decline", UiButtonStyle.Plain),
            ))
        },
    ))

    private fun handlePrivacyAction(actionId: String) {
        when (actionId) {
            "privacy:accept" -> {
                if (privacyDeclined) return
                try {
                    store.acceptPrivacyConsent()
                    privacyAccepted = true
                    loadGroups()
                    group?.let(::refreshMemberNotice)
                } catch (_: Exception) {
                    context.toast("暂时无法保存你的选择，请重试。")
                }
            }
            "privacy:decline" -> privacyDeclined = true
            "privacy:review" -> privacyDeclined = false
        }
        invalidate()
    }

    private fun lobby() = full(column(
        full(card(
            UiRowNode(listOf(UiIconNode("calendar", 22), UiTextNode("小组约时间", UiTextStyle.Title, bold = true))),
            caption("发出邀请，收齐大家的空闲时段，找一个都能到的时间。"),
        )),
        heading("发起小组"),
        full(card(
            UiFieldNode("小组名称", titleDraft, "title", "如课程展示彩排"),
            UiFieldNode("起始日期", startDraft, "start", "YYYY-MM-DD"),
            UiSelectNode("选择范围", daysDraft.toString(), listOf(3, 7, 14).map {
                UiOption(it.toString(), "${it}天")
            }, "days"),
            button("发起在线小组", "createOnline", enabled = !syncBusy),
            button("发起离线小组", "create", UiButtonStyle.Tonal, !syncBusy),
            caption(if (syncBusy) "正在创建在线小组…" else "在线应答会在设备上加密，只有创组设备能解密。"),
        )),
        heading("加入小组"),
        full(card(
            UiFieldNode("粘贴邀请", code, "code", "可直接粘贴整条邀请消息"),
            button("加入小组", "join", UiButtonStyle.Tonal, !syncBusy),
        )),
        if (shelf.groups.isEmpty()) caption("离线小组通过聊天分享邀请和应答。")
        else full(card(*buildList {
            add(heading("我的小组"))
            shelf.groups.forEach { saved ->
                val meeting = saved.meeting
                add(UiListItemNode(meeting.title, dateRange(meeting), "${saved.ballots.size} 份应答", "open:${meeting.id}"))
                if (pendingDelete == meeting.id) {
                    add(caption(if (saved.online?.isOrganizer == true)
                        "删除后邀请失效，云端密文和此设备上的解密密钥都会移除。"
                    else "删除会清除此设备中的小组及应答。"))
                    add(button("确认移除", "delete:${meeting.id}", UiButtonStyle.Tonal, !syncBusy))
                    add(button("取消", "cancelDelete", UiButtonStyle.Plain))
                } else {
                    val removeLabel = if (saved.online?.isOrganizer == true) "结束并移除在线小组" else "移除本机小组"
                    add(UiTextNode(removeLabel, UiTextStyle.Caption, actionId = "askDelete:${meeting.id}"))
                }
            }
        }.toTypedArray())),
    ))

    private fun meetingHeader(group: Group): UiNode = full(card(
        full(UiRowNode(listOf(
            UiBadgeNode("${group.ballots.size} 份应答", UiBadgeTone.Accent),
            UiWeightNode(1f, UiSpacerNode(0)),
            UiIconButtonNode("close", "home", enabled = !syncBusy, description = "返回小组首页"),
        ))),
        UiTextNode(group.meeting.title, UiTextStyle.Title, bold = true, maxLines = 2),
        caption(dateRange(group.meeting)),
        if (group.online == null) UiSpacerNode(0) else caption(if (syncBusy) "正在同步…" else "加密在线小组"),
    ))

    private fun vote(group: Group): UiNode {
        val date = group.meeting.start.plusDays(day.toLong())
        val dayRanges = ranges.filter { it.day == day }
        val dayDuration = dayRanges.sumOf { it.duration }
        return full(column(
            full(card(
                UiFieldNode("你的昵称", name, "name", "组员认识的名字"),
                full(UiRowNode(listOf(
                    UiButtonNode("‹ 前一天", "previous", UiButtonStyle.Plain, enabled = day > 0),
                    UiWeightNode(1f, full(UiColumnNode(listOf(
                        UiTextNode(dateText(date), UiTextStyle.Body, bold = true),
                        caption("第 ${day + 1}/${group.meeting.days} 天 · ${durationText(dayDuration)}"),
                    ), 2, UiAlign.Center))),
                    UiButtonNode("后一天 ›", "next", UiButtonStyle.Plain, enabled = day + 1 < group.meeting.days),
                ), spacingDp = 3)),
                timeSelection("开始时间", fromDraft, TimePicker.StartHour, TimePicker.StartMinute),
                timeSelection("结束时间", toDraft, TimePicker.EndHour, TimePicker.EndMinute),
                timePicker?.let(::timeOptions) ?: UiSpacerNode(0),
                button(if (editingRange == null) "添加时段" else "保存时段", "addRange", UiButtonStyle.Tonal),
                when {
                    editingRange != null -> button("取消编辑", "clearRangeDraft", UiButtonStyle.Plain)
                    fromDraft != null || toDraft != null -> button("清空本次选择", "clearRangeDraft", UiButtonStyle.Plain)
                    else -> caption("可为同一天添加多个时段。")
                },
                *dayRanges.map { range ->
                    UiListItemNode(
                        "${timeText(range.start)} – ${timeText(range.end)}",
                        durationText(range.duration), "编辑", "editRange:${range.start}",
                    )
                }.toTypedArray(),
                if (editingRange != null) button("移除这段时间", "removeRange", UiButtonStyle.Plain)
                else UiSpacerNode(0),
            )),
            full(card(
                UiKeyValueNode("你已选择", "${durationText(ranges.sumOf { it.duration })}"),
                button(if (group.online == null) "保存并复制应答" else "加密提交", "save", enabled = !syncBusy),
                caption(if (group.online == null) "没有空也可以提交。修改后请把新应答发给组织者。"
                    else "只有组织者能解密。没有空也可以提交，重新提交会更新自己的应答。"),
            )),
        ))
    }

    private fun exchange(group: Group): UiNode = full(column(
        full(card(
            heading("邀请组员"),
            caption("把邀请发到群里。组员加入后勾选时段，再把应答发回来。"),
            full(UiGridNode(2, listOf(button("复制邀请", "invite"), button("分享到…", "share", UiButtonStyle.Tonal)))),
            if (group.ballots.any { it.member == group.ownMember }) {
                button("复制我的应答", "copyReply", UiButtonStyle.Plain)
            } else UiSpacerNode(0),
        )),
        full(card(
            heading("收回应答"),
            UiFieldNode("粘贴应答", code, "code", "可直接粘贴整条应答消息"),
            button("添加到小组", "import"),
            caption("重复提交会更新同一人的应答。"),
        )),
        full(card(*buildList {
            add(heading("已收集 · ${group.ballots.size} 人"))
            if (group.ballots.isEmpty()) add(caption("还没有人提交应答。"))
            group.ballots.forEach { ballot ->
                val own = ballot.member == group.ownMember
                add(UiListItemNode(
                    ballot.name + if (own) "（我）" else "",
                    if (ballot.ranges.isEmpty()) "没有空闲" else "已选 ${durationText(ballot.ranges.sumOf { it.duration })}",
                    if (own) "修改" else "移除",
                    if (own) "tab:Vote" else "askRemove:${ballot.member}",
                ))
                if (pendingRemove == ballot.member) {
                    add(button("确认移除这份应答", "remove:${ballot.member}", UiButtonStyle.Tonal))
                    add(button("取消", "cancelRemove", UiButtonStyle.Plain))
                }
            }
            if (group.ballots.size >= 2) add(button("看共同空闲", "tab:Results"))
        }.toTypedArray())),
    ))

    private fun timeSelection(label: String, value: Int?, hours: TimePicker, minutes: TimePicker): UiNode =
        full(UiColumnNode(listOf(
            caption(label),
            full(UiRowNode(listOf(
                UiWeightNode(1f, button(
                    value?.let { "${twoDigits(it / 60)} 时" } ?: "选小时", "pickTime:${hours.name}",
                    if (timePicker == hours) UiButtonStyle.Filled else UiButtonStyle.Tonal,
                )),
                UiTextNode(":", UiTextStyle.Body),
                UiWeightNode(1f, button(
                    value?.let { "${twoDigits(it % 60)} 分" } ?: "选分钟", "pickTime:${minutes.name}",
                    if (timePicker == minutes) UiButtonStyle.Filled else UiButtonStyle.Tonal,
                    enabled = value != null && value < MINUTES_PER_DAY,
                )),
            ))),
        ), spacingDp = 4))

    private fun timeOptions(picker: TimePicker): UiNode {
        val value = timeDraft(picker)
        val selected = if (picker.hour) value?.div(60) else value?.rem(60)
        val choices = if (picker.hour) 0..picker.lastHour
            else minuteGroup * 10 until (minuteGroup + 1) * 10
        return full(UiColumnNode(listOf(
            heading(picker.label),
            if (picker.hour) UiSpacerNode(0) else UiSelectNode(
                "分钟范围", minuteGroup.toString(), (0..5).map {
                    UiOption(it.toString(), "${twoDigits(it * 10)}–${twoDigits(it * 10 + 9)} 分")
                }, "minuteGroup",
            ),
            full(UiGridNode(4, choices.map {
                button(twoDigits(it), "setTime:$it", if (it == selected) UiButtonStyle.Filled else UiButtonStyle.Tonal)
            })),
            button("收起", "closeTimePicker", UiButtonStyle.Plain),
        ), spacingDp = 6))
    }

    private fun onlineExchange(group: Group): UiNode = full(column(
        full(card(
            heading("邀请组员"),
            caption("组员需要支持在线小组的插件版本。在线邀请在创建后 30 天失效。"),
            caption("只有本设备能解密应答。清除岱宗盒子数据或换手机后无法取回。"),
            full(UiGridNode(2, listOf(button("复制邀请", "invite"), button("分享到…", "share", UiButtonStyle.Tonal)))),
        )),
        syncControls(),
        full(card(*buildList {
            add(heading("已收集 · ${group.ballots.size} 人"))
            group.ballots.forEach { ballot ->
                val own = ballot.member == group.ownMember
                add(UiListItemNode(
                    ballot.name + if (own) "（我）" else "",
                    if (ballot.ranges.isEmpty()) "没有空闲" else durationText(ballot.ranges.sumOf { it.duration }),
                    if (pickedMember == ballot.member) "收起" else "查看时段",
                    "details:${ballot.member}",
                ))
                if (pickedMember == ballot.member) {
                    ballot.ranges.groupBy { it.day }.forEach { (dayIndex, ranges) ->
                        val date = dateText(group.meeting.start.plusDays(dayIndex.toLong()))
                        val times = ranges.joinToString("、") { "${timeText(it.start)}–${timeText(it.end)}" }
                        add(caption("$date · $times"))
                    }
                    if (own) add(button("修改我的应答", "tab:Vote", UiButtonStyle.Plain))
                    else if (pendingRemove == ballot.member) {
                        add(button("确认移除这份应答", "remove:${ballot.member}", UiButtonStyle.Tonal, !syncBusy))
                        add(button("取消", "cancelRemove", UiButtonStyle.Plain))
                    } else add(button("移除这份应答", "askRemove:${ballot.member}", UiButtonStyle.Plain))
                }
            }
        }.toTypedArray())),
    ))

    private fun syncControls() = full(card(
        button(if (syncBusy) "正在同步…" else "刷新在线应答", "refreshOnline", UiButtonStyle.Tonal, !syncBusy),
        if (invalidReplies == 0) UiSpacerNode(0) else caption("有 $invalidReplies 份应答未能解密或校验。"),
    ))

    private fun results(group: Group): UiNode {
        noticeDraft?.let { return noticeComposer(group.meeting, it) }
        if (group.ballots.size < 2) return full(card(
            heading("等大家回复"),
            caption("收到两份应答后，这里会列出可以一起开会的时段。"),
            button("去收集应答", "tab:Exchange", UiButtonStyle.Tonal),
        ))
        val matches = availability(group, minimumMinutes)
        val shared = matches.unanimous.isNotEmpty()
        val candidates = if (shared) matches.unanimous else matches.bestPartial
        val count = group.ballots.size
        val headline = when {
            shared -> "全员可用"
            candidates.isNotEmpty() -> "最多 ${candidates.first().count} 人可用"
            else -> "暂时约不上"
        }
        val pageSize = 5
        val pages = ((candidates.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        val page = resultPage.coerceIn(0, pages - 1)
        return full(column(
            full(card(
                UiBadgeNode("按已回复的 $count 人统计", UiBadgeTone.Accent),
                UiTextNode(headline, UiTextStyle.Title, bold = true, color = if (shared) UiTextColor.Success else UiTextColor.Default),
                UiSelectNode("至少连续", minimumMinutes.toString(), meetingLengths.map {
                    UiOption(it.toString(), durationText(it))
                }, "minimum"),
                caption(if (shared) "有 ${candidates.size} 段共同空闲，较长的排在前面。"
                    else if (candidates.isEmpty()) "没有达到这个时长的连续空闲。可缩短时长，或邀请组员更新应答。"
                    else "没有全员都空闲的时段。下面列出同一批人可以连续参加的时间。"),
            )),
            *candidates.drop(page * pageSize).take(pageSize).map { window -> full(card(
                UiBadgeNode(dateText(group.meeting.start.plusDays(window.day.toLong()))),
                UiTextNode("${timeText(window.fromMinute)} – ${timeText(window.toMinute)}", UiTextStyle.Title, bold = true),
                UiProgressNode(window.count.toFloat() / count, "${window.count}/$count 人"),
                if (window.count == count) caption("所有已回复的成员可参加")
                else caption("可参加：${window.available.joinToString("、") { it.name }}"),
                if (group.online?.isOrganizer == true) {
                    val end = window.fromMinute + minimumMinutes
                    button("选定 ${timeText(window.fromMinute)}–${timeText(end)}", "notice:choose:${window.day}:${window.fromMinute}:$end")
                } else UiSpacerNode(0),
                button("复制这个时间", "result:${window.day}:${window.fromMinute}:${window.toMinute}", UiButtonStyle.Tonal),
            )) }.toTypedArray(),
            if (pages > 1) full(UiGridNode(2, listOf(
                button("‹ 上一页", "resultPage:${page - 1}", UiButtonStyle.Plain, page > 0),
                button("下一页 ›", "resultPage:${page + 1}", UiButtonStyle.Plain, page + 1 < pages),
            ))) else UiSpacerNode(0),
        ))
    }

    private fun noticeInbox(group: Group): UiNode {
        val notice = memberNotice
        if (notice == null && group.ballots.none { it.member == group.ownMember }) return UiSpacerNode(0)
        return full(card(*buildList {
            add(heading("组长通知"))
            when {
                notice != null -> {
                    add(UiTextNode(noticeTimeText(group.meeting, notice.time), UiTextStyle.Title, bold = true))
                    if (notice.canReply) {
                        add(caption(notice.reply?.let { "你的回复 · ${it.label}" } ?: "请确认能否参加。"))
                        add(full(UiGridNode(2, AttendanceAnswer.entries.map { answer ->
                            button(
                                answer.label,
                                "notice:reply:${answer.name}",
                                if (notice.reply == answer) UiButtonStyle.Filled else UiButtonStyle.Tonal,
                                !syncBusy && notice.reply != answer,
                            )
                        })))
                    } else {
                        add(caption("当前服务暂时无法接收出席回复。"))
                    }
                    add(button("添加到系统日历", "notice:calendar", UiButtonStyle.Plain, !syncBusy))
                }
                syncBusy -> add(caption("正在查收会议通知…"))
                else -> add(caption("还没有发给你的会议时间。"))
            }
            add(button("刷新通知", "notice:refresh", UiButtonStyle.Plain, !syncBusy))
        }.toTypedArray()))
    }

    private fun attendanceSummary(current: Group): UiNode {
        val collected = attendance
        val rows = collected?.members.orEmpty()
        val sent = current.sentNotice
        if (sent == null && rows.isEmpty()) return UiSpacerNode(0)
        val ballots = current.ballots.associateBy(Ballot::member)
        return full(card(*buildList {
            add(heading("会议出席确认"))
            sent?.let {
                add(caption("最近发送 · ${noticeTimeText(current.meeting, it)}"))
                add(button("添加到系统日历", "notice:calendar", UiButtonStyle.Plain, !syncBusy))
            }
            if (collected == null) {
                add(caption("暂时无法读取出席回复，可刷新重试。"))
            } else {
                if (collected.invalid > 0) add(caption("${collected.invalid} 条通知或回复无法解密。"))
                if (rows.isEmpty()) add(caption("暂无可显示的通知。"))
                rows.groupBy { it.time }.forEach { (time, members) ->
                    add(caption(noticeTimeText(current.meeting, time)))
                    val accept = members.count { it.reply == AttendanceAnswer.Accept }
                    val decline = members.count { it.reply == AttendanceAnswer.Decline }
                    add(caption("参加 $accept 人 · 不能参加 $decline 人 · 等待回复 ${members.size - accept - decline} 人"))
                    members.forEach { attendee ->
                        val name = ballots[attendee.member]?.name ?: "组员"
                        add(UiTextNode("$name · ${attendee.reply?.label ?: "等待回复"}"))
                    }
                }
            }
        }.toTypedArray()))
    }

    private fun noticeComposer(meeting: Meeting, draft: NoticeDraft): UiNode = full(card(*buildList {
        add(heading("确认会议时间"))
        add(UiTextNode(noticeTimeText(meeting, draft.time), UiTextStyle.Title, bold = true))
        if (draft.waiting > 0) add(caption("${draft.waiting} 位已回复成员还需用新版打开小组，才能接收通知。"))
        if (draft.targets.isEmpty()) add(caption("目前没有可接收通知的成员。"))
        else {
            add(button("全选可接收成员", "notice:all", UiButtonStyle.Tonal, !syncBusy))
            draft.targets.forEach { target ->
                val ballot = target.ballot
                val canAttend = ballot.ranges.any { it.day == draft.time.day && it.start <= draft.time.start && it.end >= draft.time.end }
                add(UiSwitchNode(ballot.name, ballot.member in selectedRecipients, "notice:member:${ballot.member}",
                    summary = if (canAttend) "该时段有空" else "该时段未填为空闲", enabled = !syncBusy))
            }
            add(button("发送通知（${selectedRecipients.size} 人）", "notice:send", enabled = selectedRecipients.isNotEmpty() && !syncBusy))
        }
        add(button("返回时间结果", "notice:cancel", UiButtonStyle.Plain, !syncBusy))
    }.toTypedArray()))

    override fun onAction(actionId: String, value: String?) {
        if (!privacyAccepted) {
            handlePrivacyAction(actionId)
            return
        }
        if (syncBusy || storageError) return
        if (updateInput(actionId, value)) {
            invalidate()
            return
        }
        try {
            if (!handleLobbyAction(actionId)) {
                group?.let { handleGroupAction(it, actionId, value) }
            }
        } catch (error: IllegalArgumentException) {
            context.toast(error.message ?: "请检查填写内容")
        } catch (_: Exception) {
            context.toast("操作未完成，请重试")
        }
        invalidate()
    }

    private fun handleLobbyAction(actionId: String): Boolean {
        when {
            actionId == "create" || actionId == "createOnline" -> {
                require(titleDraft.isNotBlank()) { "请输入小组名称。" }
                val start = runCatching { LocalDate.parse(startDraft) }.getOrElse {
                    throw IllegalArgumentException("日期格式应为 YYYY-MM-DD。")
                }
                require(start.year in 2000..2100) { "请填写 2000 至 2100 年之间的日期。" }
                val meeting = Meeting(UUID.randomUUID(), titleDraft.trim(), start, daysDraft)
                if (actionId == "createOnline") createOnline(meeting) else open(meeting, Tab.Exchange)
            }
            actionId == "join" -> {
                val (meeting, invite) = decodeCode(invite = true, Sharing::readGroupInvite)
                open(meeting, Tab.Vote, invite?.let { OnlineAccess(it, OnlineCrypto.token()) })
            }
            actionId.startsWith("open:") -> shelf.groups.firstOrNull { it.meeting.id.toString() == actionId.substringAfter(':') }
                ?.let { saved ->
                    val organizer = saved.online?.isOrganizer == true
                    open(saved.meeting, if (organizer) Tab.Results else Tab.Vote)
                    if (organizer) refreshOnline(saved)
                }
            actionId.startsWith("askDelete:") -> pendingDelete = UUID.fromString(actionId.substringAfter(':'))
            actionId == "cancelDelete" -> pendingDelete = null
            actionId.startsWith("delete:") -> {
                val id = UUID.fromString(actionId.substringAfter(':'))
                if (id == pendingDelete) {
                    val selected = shelf.groups.firstOrNull { it.meeting.id == id }
                    val access = selected?.online
                    if (access?.isOrganizer == true) {
                        sync({
                            OnlineApi.close(id, access)
                            OrganizerKeys.delete(id)
                        }) { deleteLocal(id) }
                    } else deleteLocal(id)
                }
                pendingDelete = null
            }
            else -> return false
        }
        return true
    }

    private fun handleGroupAction(current: Group, actionId: String, value: String?) {
        if (handleTimePickerAction(actionId, value) || handleNoticeAction(current, actionId, value)) return
        when {
            actionId == "home" -> {
                saveShelf(shelf.copy(active = null))
                restoreBallot()
                clearReceived()
                code = ""
                pendingRemove = null
                pendingDelete = null
            }
            actionId == "refreshOnline" -> refreshOnline(current)
            actionId.startsWith("details:") -> {
                val id = UUID.fromString(actionId.substringAfter(':'))
                pickedMember = id.takeUnless { it == pickedMember }
                pendingRemove = null
            }
            actionId.startsWith("tab:") -> {
                tab = Tab.valueOf(actionId.substringAfter(':'))
                code = ""
                pendingRemove = null
                pickedMember = null
                clearNoticeDraft()
                if (tab != Tab.Vote) refreshOnline(current)
            }
            actionId == "previous" || actionId == "next" -> {
                applyPendingRange()
                timePicker = null
                val delta = if (actionId == "previous") -1 else 1
                day = (day + delta).coerceIn(0, current.meeting.days - 1)
            }
            actionId == "addRange" -> applyPendingRange(required = true)
            actionId.startsWith("editRange:") -> {
                val start = actionId.substringAfter(':').toInt()
                applyPendingRange()
                ranges.firstOrNull { it.day == day && it.start == start }?.let {
                    editingRange = it
                    fromDraft = it.start
                    toDraft = it.end
                }
            }
            actionId == "clearRangeDraft" -> clearRangeDraft()
            actionId == "removeRange" -> {
                ranges = ranges.filterNot { it == editingRange }
                clearRangeDraft()
            }
            actionId == "invite" -> copy(inviteText(current), "已复制邀请")
            actionId == "share" -> shareInvite(current)
            actionId == "copyReply" -> current.ballots.firstOrNull { it.member == current.ownMember }
                ?.let { copy(replyText(current.meeting, it), "已复制应答") }
            actionId == "save" -> saveReply(current)
            actionId == "import" && current.online == null -> {
                val ballot = decodeCode(invite = false) { Sharing.readReply(it) }
                saveGroup(current.put(ballot))
                if (ballot.member == current.ownMember) restoreBallot()
                code = ""
                resultPage = 0
                context.toast("已收录 ${ballot.name} 的应答")
            }
            actionId.startsWith("askRemove:") -> pendingRemove = UUID.fromString(actionId.substringAfter(':'))
            actionId == "cancelRemove" -> pendingRemove = null
            actionId.startsWith("remove:") -> removeReply(current, actionId.substringAfter(':'))
            actionId == "minimum" -> {
                minimumMinutes = value?.toIntOrNull()?.takeIf { it in meetingLengths } ?: 60
                resultPage = 0
            }
            actionId.startsWith("resultPage:") -> resultPage = actionId.substringAfter(':').toInt().coerceAtLeast(0)
            actionId.startsWith("result:") -> {
                val time = actionId.split(':').drop(1).map(String::toInt)
                val date = current.meeting.start.plusDays(time[0].toLong())
                copy("「${current.meeting.title}」${dateText(date)} ${timeText(time[1])}–${timeText(time[2])}（北京时间）", "已复制时间")
            }
        }
    }

    private fun saveReply(current: Group) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "请填一个昵称。" }
        applyPendingRange()
        val ballot = Ballot(current.meeting.id, current.ownMember, cleanName, ranges)
        val updated = current.put(ballot)
        val access = current.online
        if (access == null) {
            saveGroup(updated)
            copy(replyText(current.meeting, ballot), "已保存并复制应答")
            tab = Tab.Exchange
        } else {
            sync({ OnlineApi.submit(ballot, access) }) {
                saveGroup(updated)
                context.toast("应答已加密提交")
                refreshMemberNotice(updated)
            }
        }
    }

    private fun removeReply(current: Group, memberId: String) {
        val id = UUID.fromString(memberId)
        if (id == pendingRemove && id != current.ownMember) {
            val access = current.online
            if (access == null) {
                saveGroup(current.copy(ballots = current.ballots.filterNot { it.member == id }))
                resultPage = 0
            } else if (access.isOrganizer) {
                sync({ OnlineApi.remove(current.meeting.id, id, access) }) {
                    received = received.filterNot { it.member == id }
                    pickedMember = null
                    resultPage = 0
                }
            }
        }
        pendingRemove = null
    }

    private fun updateInput(actionId: String, value: String?): Boolean {
        when (actionId) {
            "name" -> name = value.orEmpty().take(MAX_NAME)
            "title" -> titleDraft = value.orEmpty().take(MAX_TITLE)
            "start" -> startDraft = value.orEmpty().take(10)
            "days" -> daysDraft = value?.toIntOrNull()?.takeIf { it in listOf(3, 7, 14) } ?: 7
            "code" -> code = value.orEmpty().take(4097)
            else -> return false
        }
        return true
    }

    private fun open(meeting: Meeting, nextTab: Tab, online: OnlineAccess? = null) {
        val existing = shelf.groups.firstOrNull { it.meeting.id == meeting.id }
        require(existing == null || existing.meeting == meeting && (online == null || existing.online?.invite == online.invite)) {
            "邀请与本机已有的小组不一致。"
        }
        require(existing != null || shelf.groups.size < MAX_MEETINGS) { "本机小组已满，请先移除一个旧小组。" }
        val groups = if (existing == null) shelf.groups + Group(meeting, UUID.randomUUID(), online = online) else shelf.groups
        saveShelf(Shelf(groups, meeting.id))
        restoreBallot()
        tab = nextTab
        day = 0
        code = ""
        minimumMinutes = 60
        resultPage = 0
        pendingRemove = null
        pendingDelete = null
        clearReceived()
        group?.let(::refreshMemberNotice)
    }

    private fun clearReceived() {
        received = emptyList()
        invalidReplies = 0
        pickedMember = null
        memberNotice = null
        attendance = null
        clearNoticeDraft()
    }

    private fun clearNoticeDraft() {
        noticeDraft = null
        selectedRecipients = emptySet()
    }

    private fun handleNoticeAction(group: Group, actionId: String, value: String?): Boolean {
        if (!actionId.startsWith("notice:")) return false
        if (actionId == "notice:refresh") {
            refreshMemberNotice(group)
            return true
        }
        val online = group.online ?: return true
        if (actionId == "notice:calendar") {
            val time = if (online.isOrganizer) group.sentNotice else memberNotice?.time
            time?.let { openCalendar(group.meeting, it) }
            return true
        }
        if (actionId.startsWith("notice:reply:") && !online.isOrganizer) {
            val answer = AttendanceAnswer.entries.firstOrNull { it.name == actionId.substringAfterLast(':') }
            val notice = memberNotice?.takeIf { it.canReply }
            if (answer != null && notice != null) replyToNotice(group, notice, answer, online)
            return true
        }
        val access = online.takeIf { it.isOrganizer } ?: return true
        when {
            actionId.startsWith("notice:choose:") -> {
                val parts = actionId.removePrefix("notice:choose:").split(':').map(String::toInt)
                require(parts.size == 3 && parts[0] in 0 until group.meeting.days)
                prepareNotice(group, TimeRange(parts[0], parts[1], parts[2]), access)
            }
            actionId == "notice:all" -> selectedRecipients = noticeDraft?.targets.orEmpty().map { it.ballot.member }.toSet()
            actionId.startsWith("notice:member:") -> {
                val member = UUID.fromString(actionId.removePrefix("notice:member:"))
                if (noticeDraft?.targets.orEmpty().any { it.ballot.member == member }) {
                    selectedRecipients = if (value == "true") selectedRecipients + member else selectedRecipients - member
                }
            }
            actionId == "notice:send" -> sendNotice(group, access)
            actionId == "notice:cancel" -> clearNoticeDraft()
        }
        return true
    }

    private fun prepareNotice(group: Group, time: TimeRange, access: OnlineAccess) {
        val ballots = visibleGroup?.ballots.orEmpty().filterNot { it.member == group.ownMember }
        sync({ OnlineApi.noticeRecipients(group.meeting.id, access) }) { recipients ->
            val byMember = recipients.associateBy { it.member }
            val targets = ballots.mapNotNull { ballot -> byMember[ballot.member]?.let { NoticeTarget(ballot, it) } }
            selectedRecipients = emptySet()
            noticeDraft = NoticeDraft(time, targets, ballots.size - targets.size)
        }
    }

    private fun sendNotice(group: Group, access: OnlineAccess) {
        val draft = noticeDraft ?: return
        val recipients = draft.targets.map { it.recipient }.filter { it.member in selectedRecipients }
        require(recipients.isNotEmpty()) { "请至少选择一位收件人。" }
        val id = group.meeting.id
        sync({
            val key = OrganizerKeys.privateKey(id)
            OnlineApi.sendNotice(id, draft.time, recipients, access, key)
            runCatching { OnlineApi.collectAttendance(group.meeting, access, key) }.getOrNull()
        }) { collected ->
            attendance = collected
            clearNoticeDraft()
            val saved = runCatching { saveGroup(group.copy(sentNotice = draft.time)) }.isSuccess
            context.toast(if (saved) "已向 ${recipients.size} 位成员发送通知"
                else "通知已发出，本机未能保存发送记录。")
        }
    }

    private fun refreshMemberNotice(group: Group) {
        if (syncBusy) return
        val access = group.online?.takeUnless { it.isOrganizer } ?: return
        if (group.ballots.none { it.member == group.ownMember }) return
        val registered = if (access.noticeKey != null) access else access.copy(noticeKey = OnlineCrypto.token())
        try {
            if (registered != access) saveGroup(group.copy(online = registered))
        } catch (_: Exception) {
            context.toast("暂时无法保存通知密钥，请重试。")
            return
        }
        sync({ OnlineApi.readNotice(group.meeting, group.ownMember, registered) }) { memberNotice = it }
    }

    private fun replyToNotice(group: Group, notice: MemberNotice, answer: AttendanceAnswer, access: OnlineAccess) {
        sync({
            try {
                OnlineApi.submitAttendance(group.meeting.id, group.ownMember, notice, answer, access)
                notice.copy(reply = answer) to true
            } catch (error: OnlineError) {
                if (error.status != 409) throw error
                OnlineApi.readNotice(group.meeting, group.ownMember, access) to false
            }
        }) { (latest, saved) ->
            memberNotice = latest
            context.toast(if (saved) "出席回复已提交" else "会议时间已更新，请重新确认。")
        }
    }

    private fun openCalendar(meeting: Meeting, time: TimeRange) {
        val date = meeting.start.plusDays(time.day.toLong())
        val startOfDay = date.atStartOfDay(ZoneId.of("Asia/Shanghai"))
        val event = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, meeting.title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startOfDay.plusMinutes(time.start.toLong()).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startOfDay.plusMinutes(time.end.toLong()).toInstant().toEpochMilli())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.applicationContext.startActivity(event)
        } catch (_: ActivityNotFoundException) {
            context.toast("设备上没有支持新建日程的日历应用。")
        }
    }

    private fun deleteLocal(id: UUID) {
        saveShelf(shelf.copy(groups = shelf.groups.filterNot { it.meeting.id == id }))
    }

    private fun createOnline(meeting: Meeting) {
        require(shelf.groups.size < MAX_MEETINGS) { "本机小组已满，请先移除一个旧小组。" }
        sync({
            val publicKey = OrganizerKeys.create(meeting.id)
            val access = OnlineAccess(
                OnlineInvite(OnlineCrypto.token(), OnlineCrypto.encode(publicKey.encoded)),
                OnlineCrypto.token(),
                OnlineCrypto.token(),
            )
            try {
                OnlineApi.create(meeting.id, access)
                access
            } catch (error: Exception) {
                runCatching { OrganizerKeys.delete(meeting.id) }
                throw error
            }
        }) { open(meeting, Tab.Exchange, it) }
    }

    private fun refreshOnline(group: Group) {
        val access = group.online ?: return
        if (!access.isOrganizer) return
        sync({
            val key = OrganizerKeys.privateKey(group.meeting.id)
            val ballots = OnlineApi.collect(group.meeting, access, key)
            val replies = runCatching { OnlineApi.collectAttendance(group.meeting, access, key) }.getOrNull()
            ballots to replies
        }) { (result, replies) ->
            attendance = replies
            received = result.ballots
            invalidReplies = result.invalid
            if (pickedMember != group.ownMember && received.none { it.member == pickedMember }) pickedMember = null
            resultPage = 0
        }
    }

    private fun <T> sync(task: () -> T, done: (T) -> Unit) {
        if (syncBusy) return
        syncBusy = true
        invalidate()
        thread(name = "grouptime-online") {
            val result = runCatching(task)
            main.post {
                syncBusy = false
                try {
                    done(result.getOrThrow())
                } catch (error: OnlineError) {
                    context.toast(when (error.status) {
                        403 -> "没有权限，请检查在线邀请。"
                        409 -> "在线小组已满或发生冲突。"
                        410 -> "在线小组已结束或过期。"
                        429 -> "在线服务暂时繁忙，请稍后重试。"
                        else -> "在线操作失败，请重试。"
                    })
                } catch (error: IllegalArgumentException) {
                    context.toast(error.message ?: "在线操作失败，请重试。")
                } catch (_: Exception) {
                    context.toast("在线操作失败，请检查网络后重试。")
                }
                invalidate()
            }
        }
    }

    private fun saveShelf(next: Shelf) {
        store.write(next)
        shelf = next
    }

    private fun saveGroup(next: Group) =
        saveShelf(shelf.copy(groups = shelf.groups.map { if (it.meeting.id == next.meeting.id) next else it }))

    private fun restoreBallot() {
        val current = group
        val ballot = current?.ballots?.firstOrNull { it.member == current.ownMember }
        name = ballot?.name.orEmpty()
        ranges = ballot?.ranges.orEmpty()
        clearRangeDraft()
    }

    private fun handleTimePickerAction(actionId: String, value: String?): Boolean {
        when {
            actionId.startsWith("pickTime:") -> openTimePicker(TimePicker.valueOf(actionId.substringAfter(':')))
            actionId == "minuteGroup" -> minuteGroup = value?.toIntOrNull()?.takeIf { it in 0..5 } ?: minuteGroup
            actionId.startsWith("setTime:") -> selectTimeValue(actionId.substringAfter(':').toInt())
            actionId == "closeTimePicker" -> timePicker = null
            else -> return false
        }
        return true
    }

    private fun timeDraft(picker: TimePicker) = if (picker.end) toDraft else fromDraft

    private fun openTimePicker(picker: TimePicker) {
        timePicker = picker.takeUnless { it == timePicker }
        minuteGroup = (timeDraft(picker) ?: 0) % 60 / 10
    }

    private fun selectTimeValue(choice: Int) {
        val picker = timePicker ?: return
        val current = timeDraft(picker)
        val next = if (picker.hour) {
            require(choice in 0..picker.lastHour)
            if (choice == 24) MINUTES_PER_DAY else choice * 60 + (current ?: 0) % 60
        } else {
            require(current != null && current < MINUTES_PER_DAY && choice in 0..59)
            current / 60 * 60 + choice
        }
        if (picker.end) toDraft = next else fromDraft = next
        timePicker = null
    }

    private fun applyPendingRange(required: Boolean = false) {
        val from = fromDraft
        val to = toDraft
        if (!required && from == null && to == null && editingRange == null) return
        require(from != null && to != null) { "请选择开始和结束时间。" }
        val range = TimeRange(day, from, to)
        val updated = normalize(ranges.filterNot { it == editingRange } + range)
        require(updated.count { it.day == day } <= MAX_RANGES_PER_DAY) {
            "一天最多填写 ${MAX_RANGES_PER_DAY} 段不相连的时间。"
        }
        ranges = updated
        clearRangeDraft()
    }

    private fun clearRangeDraft() {
        fromDraft = null
        toDraft = null
        editingRange = null
        timePicker = null
    }

    private fun <T> decodeCode(invite: Boolean, decode: (String) -> T): T = try {
        decode(code)
    } catch (error: Exception) {
        val fallback = if (invite) "邀请" else "应答"
        throw IllegalArgumentException("${fallback}代码无效或不完整，请重新复制。", error)
    }

    private fun inviteText(group: Group): String {
        val meeting = group.meeting
        return "来参加「${meeting.title}」· ${dateRange(meeting)}\n在岱宗盒子打开「小组约时间」，粘贴这条消息加入。\n" +
            Sharing.invite(meeting, group.online?.invite)
    }

    private fun replyText(meeting: Meeting, ballot: Ballot) =
        "「${meeting.title}」· ${ballot.name} 的应答\n${Sharing.reply(ballot)}"

    private fun copy(text: String, message: String) {
        val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)
            ?: throw IllegalStateException("没有剪贴板服务")
        clipboard.setPrimaryClip(ClipData.newPlainText("小组约时间", text))
        context.toast(message)
    }

    private fun shareInvite(group: Group) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inviteText(group))
        val chooser = Intent.createChooser(send, "发送小组邀请").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.applicationContext.startActivity(chooser)
    }
}

private val meetingLengths = listOf(15, 30, 45, 60, 90, 120, 180)

private fun durationText(minutes: Int): String {
    val hours = minutes / 60
    val remaining = minutes % 60
    return when {
        hours == 0 -> "$remaining 分钟"
        remaining == 0 -> "$hours 小时"
        else -> "$hours 小时 $remaining 分钟"
    }
}

private fun noticeTimeText(meeting: Meeting, time: TimeRange) =
    "${dateText(meeting.start.plusDays(time.day.toLong()))} ${timeText(time.start)}–${timeText(time.end)}（北京时间）"

private fun dateRange(meeting: Meeting) =
    "${dateText(meeting.start)} – ${dateText(meeting.end)} · 北京时间"
private fun full(child: UiNode) = UiFillWidthNode(child)
private fun twoDigits(value: Int) = value.toString().padStart(2, '0')
private fun heading(text: String) = UiTextNode(text, UiTextStyle.Section, bold = true)
private fun caption(text: String) = UiTextNode(text, UiTextStyle.Caption, secondary = true)
private fun column(vararg children: UiNode) = UiColumnNode(children.toList(), spacingDp = 14)
private fun card(vararg children: UiNode) = UiCardNode(UiColumnNode(children.toList(), spacingDp = 10), paddingDp = 16)
private fun button(label: String, action: String, style: UiButtonStyle = UiButtonStyle.Filled, enabled: Boolean = true) =
    UiButtonNode(label, action, style, enabled, fillWidth = true)
