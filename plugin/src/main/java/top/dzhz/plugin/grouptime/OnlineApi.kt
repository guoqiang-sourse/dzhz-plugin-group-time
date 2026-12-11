package top.dzhz.plugin.grouptime

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.PrivateKey
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class AttendanceAnswer(val wire: Byte, val label: String) {
    Accept(1, "参加"), Decline(2, "不能参加"),
}

internal data class MemberNotice(
    val time: TimeRange,
    val ciphertext: String,
    val canReply: Boolean,
    val reply: AttendanceAnswer?,
)

internal data class MemberAttendance(val member: UUID, val time: TimeRange, val reply: AttendanceAnswer?)
internal data class AttendanceCollection(val members: List<MemberAttendance>, val invalid: Int)

internal data class OnlineCollection(val ballots: List<Ballot>, val invalid: Int)

internal data class NoticeRecipient(val member: UUID, val keyTag: String, val wrappedKey: String)

internal object OnlineApi {
    private const val ENDPOINT = "https://immediate-pike-d2gzjtcnc53ea8f51.api.tcloudbasegateway.com/v1/rdb/rest/rpc/grouptime_online"
    private const val NOTICE_ENDPOINT = ENDPOINT + "_notice"
    private const val ATTENDANCE_ENDPOINT = ENDPOINT + "_attendance"
    // CloudBase publishable key grants the anonymous role. It carries no database admin permissions.
    private const val PUBLISHABLE_KEY = "eyJhbGciOiJSUzI1NiIsImtpZCI6ImQ4YmEwNTI3LWU0ZTctNGY3OS04YjRiLTNhMWNmODhjMzkzMCJ9.eyJpc3MiOiJodHRwczovL2ltbWVkaWF0ZS1waWtlLWQyZ3pqdGNuYzUzZWE4ZjUxLmFwLXNoYW5naGFpLnRjYi1hcGkudGVuY2VudGNsb3VkYXBpLmNvbSIsInN1YiI6ImFub24iLCJhdWQiOiJpbW1lZGlhdGUtcGlrZS1kMmd6anRjbmM1M2VhOGY1MSIsImV4cCI6NDA5OTkwODY1NSwiaWF0IjoxNzk2MjI1NDU1LCJub25jZSI6InUyUTBueDJZUmtlRjdaYmZpdl9pZ1EiLCJhdF9oYXNoIjoidTJRMG54MllSa2VGN1piZml2X2lnUSIsIm5hbWUiOiJBbm9ueW1vdXMiLCJzY29wZSI6ImFub255bW91cyIsInByb2plY3RfaWQiOiJpbW1lZGlhdGUtcGlrZS1kMmd6anRjbmM1M2VhOGY1MSIsIm1ldGEiOnsicGxhdGZvcm0iOiJQdWJsaXNoYWJsZUtleSJ9LCJyb2xlIjoiYW5vbiIsImlzX2Fub255bW91cyI6dHJ1ZSwiYXBwX21ldGFkYXRhIjp7InByb3ZpZGVyIjoiYW5vbnltb3VzIiwicHJvdmlkZXJzIjpbImFub255bW91cyJdfSwidXNlcl9tZXRhZGF0YSI6eyJuYW1lIjoiQW5vbnltb3VzIn0sInVzZXJfdHlwZSI6IiIsImNsaWVudF90eXBlIjoiY2xpZW50X3VzZXIiLCJpc19zeXN0ZW1fYWRtaW4iOmZhbHNlfQ.yQRAO6TsPmHhQ2pzXoF13HmEESzV7-MJuFDnlHj5oxtetZon39RpwavWzmZ4Lso2APVH2gUtv8s_DGh0iCHYmZa1VOoikqq-YcV3k4kkIoXCNzNxY-BnlUCjv_eQzX1h141sMdcyQIUgyChJvoRxB4VEYKXHmpLNhCi3qp4k9iboXOdahlNudEs-qHlIPzQkWn46kGMk1N0cljEDq_vIm0yrCC7m-TThnBPZapMz6j9zDxwuuCgyrzSiUuwN-sWcNA3JPO27iXbgM3-WiQOykH7fcGymU47hDDOX2Amo29wCYYwmniO0kR4zvFMuQU7mkIk5T1pxOVqGLyvfrVxO7A"
    private const val MAX_RESPONSE_BYTES = 128 * 1024

    fun create(id: UUID, access: OnlineAccess) {
        call("create", id, requireNotNull(access.organizerKey)) {
            put("p_invite", access.invite.joinKey)
        }
    }

    fun submit(ballot: Ballot, access: OnlineAccess) {
        val ciphertext = OnlineCrypto.encrypt(ballot, OnlineCrypto.readPublicKey(access.invite.publicKey))
        call("submit", ballot.meeting, access.invite.joinKey) {
            put("p_member", ballot.member.toString())
            put("p_member_key", access.memberKey)
            put("p_ciphertext", ciphertext)
        }
    }

    fun collect(meeting: Meeting, access: OnlineAccess, privateKey: PrivateKey): OnlineCollection {
        val replies = call("list", meeting.id, requireNotNull(access.organizerKey)).getJSONArray("ballots")
        require(replies.length() <= MAX_MEMBERS)
        var validated = Group(meeting, UUID.randomUUID())
        var invalid = 0
        for (index in 0 until replies.length()) {
            try {
                val reply = replies.getJSONObject(index)
                val member = UUID.fromString(reply.getString("member"))
                val ballot = OnlineCrypto.decrypt(meeting.id, member, reply.getString("ciphertext"), privateKey)
                validated = validated.put(ballot)
            } catch (_: Exception) {
                invalid++
            }
        }
        return OnlineCollection(validated.ballots, invalid)
    }

    fun remove(id: UUID, member: UUID, access: OnlineAccess) {
        call("remove", id, requireNotNull(access.organizerKey)) { put("p_member", member.toString()) }
    }

    fun close(id: UUID, access: OnlineAccess) {
        try {
            call("close", id, requireNotNull(access.organizerKey))
        } catch (error: OnlineError) {
            if (error.status != 410) throw error
        }
    }

    fun readNotice(meeting: Meeting, member: UUID, access: OnlineAccess): MemberNotice? {
        val key = OnlineCrypto.noticeKey(requireNotNull(access.noticeKey))
        val result = call("read", meeting.id, access.memberKey, NOTICE_ENDPOINT) {
            put("p_member", member.toString())
            put("p_key_tag", OnlineCrypto.noticeKeyTag(key))
            put("p_wrapped_key", OnlineCrypto.wrapNoticeKey(key, OnlineCrypto.readPublicKey(access.invite.publicKey)))
        }
        if (result.isNull("ciphertext")) return null
        val notice = result.getString("ciphertext")
        val time = OnlineCrypto.decryptNotice(meeting.id, member, notice, key)
        require(time.day < meeting.days)
        val response = try {
            call("read", meeting.id, access.memberKey, ATTENDANCE_ENDPOINT) {
                put("p_member", member.toString())
                put("p_notice", notice)
            }
        } catch (_: Exception) {
            // Attendance is optional until the migration is live. The meeting notice and calendar
            // are still useful when attendance is temporarily unavailable.
            return MemberNotice(time, notice, canReply = false, reply = null)
        }
        val reply = response.takeUnless { it.isNull("response") }?.getString("response")?.let {
            OnlineCrypto.decryptAttendance(meeting.id, member, notice, it, key)
        }
        return MemberNotice(time, notice, canReply = true, reply = reply)
    }

    fun submitAttendance(id: UUID, member: UUID, notice: MemberNotice, answer: AttendanceAnswer, access: OnlineAccess) {
        val key = OnlineCrypto.noticeKey(requireNotNull(access.noticeKey))
        val response = OnlineCrypto.encryptAttendance(id, member, notice.ciphertext, answer, key)
        call("submit", id, access.memberKey, ATTENDANCE_ENDPOINT) {
            put("p_member", member.toString())
            put("p_notice", notice.ciphertext)
            put("p_response", response)
        }
    }

    fun collectAttendance(meeting: Meeting, access: OnlineAccess, privateKey: PrivateKey): AttendanceCollection {
        val entries = call("list", meeting.id, requireNotNull(access.organizerKey), ATTENDANCE_ENDPOINT)
            .getJSONArray("members")
        require(entries.length() <= MAX_MEMBERS)
        val members = (0 until entries.length()).mapNotNull { index ->
            runCatching {
                val row = entries.getJSONObject(index)
                val member = UUID.fromString(row.getString("member"))
                val key = OnlineCrypto.unwrapNoticeKey(row.getString("wrapped_key"), privateKey)
                require(OnlineCrypto.noticeKeyTag(key) == row.getString("key_tag"))
                val notice = row.getString("notice")
                val time = OnlineCrypto.decryptNotice(meeting.id, member, notice, key)
                require(time.day < meeting.days)
                val reply = row.takeUnless { it.isNull("response") }?.getString("response")?.let {
                    OnlineCrypto.decryptAttendance(meeting.id, member, notice, it, key)
                }
                MemberAttendance(member, time, reply)
            }.getOrNull()
        }
        return AttendanceCollection(members, entries.length() - members.size)
    }

    fun noticeRecipients(id: UUID, access: OnlineAccess): List<NoticeRecipient> {
        val entries = call("recipients", id, requireNotNull(access.organizerKey), NOTICE_ENDPOINT)
            .getJSONArray("recipients")
        require(entries.length() <= MAX_MEMBERS)
        return (0 until entries.length()).map { index ->
            val entry = entries.getJSONObject(index)
            NoticeRecipient(UUID.fromString(entry.getString("member")), entry.getString("key_tag"), entry.getString("wrapped_key"))
        }
    }

    fun sendNotice(
        id: UUID,
        time: TimeRange,
        recipients: List<NoticeRecipient>,
        access: OnlineAccess,
        privateKey: PrivateKey,
    ) {
        val encrypted = JSONArray()
        for (recipient in recipients) {
            val key = OnlineCrypto.unwrapNoticeKey(recipient.wrappedKey, privateKey)
            require(OnlineCrypto.noticeKeyTag(key) == recipient.keyTag) { "收件人密钥无效，请刷新后重试。" }
            encrypted.put(JSONObject()
                .put("member", recipient.member.toString())
                .put("key_tag", recipient.keyTag)
                .put("ciphertext", OnlineCrypto.encryptNotice(id, recipient.member, time, key)))
        }
        call("send", id, requireNotNull(access.organizerKey), NOTICE_ENDPOINT) { put("p_messages", encrypted) }
    }

    private fun call(
        action: String,
        id: UUID,
        key: String,
        endpoint: String = ENDPOINT,
        args: JSONObject.() -> Unit = {},
    ): JSONObject {
        val payload = JSONObject().put("p_action", action).put("p_group", id.toString()).put("p_key", key)
            .apply(args).toString().toByteArray(Charsets.UTF_8)
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $PUBLISHABLE_KEY")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            if (status != 200) throw OnlineError(status)
            val output = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(4096)
                while (true) {
                    val size = stream.read(buffer)
                    if (size == -1) break
                    require(output.size() + size <= MAX_RESPONSE_BYTES)
                    output.write(buffer, 0, size)
                }
            }
            return JSONObject(output.toString(Charsets.UTF_8.name()))
        } finally {
            connection.disconnect()
        }
    }
}

internal class OnlineError(val status: Int) : Exception()
