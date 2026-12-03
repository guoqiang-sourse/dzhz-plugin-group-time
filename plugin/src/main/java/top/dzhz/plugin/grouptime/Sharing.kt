package top.dzhz.plugin.grouptime

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

internal object Sharing {
    private const val INVITE = "GT1I."
    private const val ONLINE_INVITE = "GT3I."
    private const val REPLY = "GT2R."
    private const val LEGACY_REPLY = "GT1R."
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun invite(meeting: Meeting, online: OnlineInvite? = null): String =
        if (online == null) encode(INVITE, meetingJson(meeting))
        else encode(ONLINE_INVITE, meetingJson(meeting).put("online", online.toJson()))
    fun reply(ballot: Ballot) = encode(REPLY, ballotJson(ballot))
    fun readInvite(text: String) = meeting(decode(text, INVITE))

    fun readGroupInvite(text: String): Pair<Meeting, OnlineInvite?> {
        require(text.length <= 4096) { "文本过长，请只粘贴这一条分享消息。" }
        val token = findToken(text, ONLINE_INVITE)
        if (token == null) return readInvite(text) to null
        val json = decodeToken(token)
        return meeting(json) to OnlineInvite.fromJson(json.getJSONObject("online"))
    }
    fun readReply(text: String) = ballot(decode(text, REPLY, LEGACY_REPLY))

    private fun encode(prefix: String, json: JSONObject) =
        prefix + encoder.encodeToString(json.toString().toByteArray(Charsets.UTF_8))

    private fun decode(text: String, prefix: String, fallback: String = prefix): JSONObject {
        require(text.length <= 4096) { "文本过长，请只粘贴这一条分享消息。" }
        val token = findToken(text, prefix, fallback)
            ?: throw IllegalArgumentException(if (prefix == INVITE) "没有找到邀请代码。" else "没有找到应答代码。")
        return decodeToken(token)
    }

    private fun findToken(text: String, vararg prefixes: String): String? {
        val pattern = prefixes.distinct().joinToString("|") { Regex.escape(it) }
        return Regex("""(?<![A-Za-z0-9_.-])(?:$pattern)([A-Za-z0-9_-]{8,3000})(?![A-Za-z0-9_-])""")
            .find(text)?.groupValues?.get(1)
    }

    private fun decodeToken(token: String): JSONObject = try {
        JSONObject(decoder.decode(token).toString(Charsets.UTF_8))
    } catch (_: Exception) {
        throw IllegalArgumentException("代码不完整，请重新复制。")
    }

    fun meetingJson(value: Meeting) = JSONObject()
        .put("id", value.id.toString()).put("title", value.title)
        .put("start", value.start.toString()).put("days", value.days)
    fun ballotJson(value: Ballot) = JSONObject()
        .put("meeting", value.meeting.toString()).put("member", value.member.toString())
        .put("name", value.name).put("ranges", JSONArray().apply {
            for (range in value.ranges) put(JSONArray(listOf(range.day, range.start, range.end)))
        })

    fun meeting(value: JSONObject): Meeting {
        val title = value.getString("title").trim()
        val date = LocalDate.parse(value.getString("start"))
        val days = value.getInt("days")
        require(title.length in 1..MAX_TITLE && days in 1..MAX_DAYS && date.year in 2000..2100) {
            "邀请里的日期或名称不符合要求。"
        }
        return Meeting(UUID.fromString(value.getString("id")), title, date, days)
    }

    fun ballot(value: JSONObject): Ballot {
        val name = value.getString("name").trim()
        require(name.length in 1..MAX_NAME) { "应答里的昵称不符合要求。" }
        val ranges = if (value.has("ranges")) {
            val items = value.getJSONArray("ranges")
            require(items.length() <= MAX_DAYS * MAX_RANGES_PER_DAY) { "应答中的时段太多。" }
            (0 until items.length()).map { index ->
                val range = items.getJSONArray(index)
                require(range.length() == 3) { "应答中的时段格式无效。" }
                TimeRange(range.getInt(0), range.getInt(1), range.getInt(2))
            }
        } else {
            legacyRanges(value.getJSONArray("slots"))
        }
        return Ballot(UUID.fromString(value.getString("meeting")), UUID.fromString(value.getString("member")), name, normalize(ranges))
    }

    private fun legacyRanges(slots: JSONArray): List<TimeRange> {
        val hoursPerDay = 15
        require(slots.length() <= MAX_DAYS * hoursPerDay) { "应答中的时段太多。" }
        return (0 until slots.length()).map { index ->
            val slot = slots.getInt(index)
            require(slot in 0 until MAX_DAYS * hoursPerDay) { "应答码里有无效时段。" }
            val start = (8 + slot % hoursPerDay) * 60
            TimeRange(slot / hoursPerDay, start, start + 60)
        }
    }
}
