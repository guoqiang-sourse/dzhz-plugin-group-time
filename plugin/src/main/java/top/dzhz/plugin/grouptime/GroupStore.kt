package top.dzhz.plugin.grouptime

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

internal data class Shelf(val groups: List<Group> = emptyList(), val active: UUID? = null)

internal class GroupStore(directory: String) {
    private val file = AtomicFile(File(directory, "groups-v1.json"))
    private val privacyConsent = AtomicFile(File(directory, "privacy-consent-v2"))

    fun hasPrivacyConsent(): Boolean = try {
        privacyConsent.readFully().contentEquals(byteArrayOf(1))
    } catch (_: FileNotFoundException) {
        false
    }

    fun acceptPrivacyConsent() = privacyConsent.writeBytes(byteArrayOf(1))

    fun read(): Shelf = try {
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        val groups = json.getJSONArray("groups")
        val saved = (0 until groups.length()).map { index ->
            val item = groups.getJSONObject(index)
            val meeting = Sharing.meeting(item.getJSONObject("meeting"))
            val ballots = item.getJSONArray("ballots")
            val online = item.optJSONObject("online")?.let {
                OnlineAccess(
                    OnlineInvite.fromJson(it),
                    it.getString("memberKey"),
                    it.optString("organizerKey").takeIf(String::isNotEmpty),
                    it.optString("noticeKey").takeIf(String::isNotEmpty),
                )
            }
            val sentNotice = item.optJSONArray("sentNotice")?.let {
                TimeRange(it.getInt(0), it.getInt(1), it.getInt(2)).takeIf { time -> time.day < meeting.days }
            }
            val group = Group(meeting, UUID.fromString(item.getString("own")), online = online, sentNotice = sentNotice)
            (0 until ballots.length()).fold(group) { acc, i ->
                acc.put(Sharing.ballot(ballots.getJSONObject(i)))
            }
        }
        val active = json.optString("active").takeIf { it.isNotBlank() }?.let(UUID::fromString)
        Shelf(saved, active)
    } catch (_: FileNotFoundException) {
        Shelf()
    }

    fun write(shelf: Shelf) {
        val groups = JSONArray()
        for (group in shelf.groups) {
            val ballots = JSONArray()
            group.ballots.forEach { ballots.put(Sharing.ballotJson(it)) }
            val item = JSONObject().put("meeting", Sharing.meetingJson(group.meeting))
                .put("own", group.ownMember.toString()).put("ballots", ballots)
            group.online?.let {
                item.put("online", it.invite.toJson()
                    .put("memberKey", it.memberKey)
                    .put("organizerKey", it.organizerKey)
                    .put("noticeKey", it.noticeKey))
            }
            group.sentNotice?.let { item.put("sentNotice", JSONArray(listOf(it.day, it.start, it.end))) }
            groups.put(item)
        }
        val bytes = JSONObject().put("groups", groups)
            .put("active", shelf.active?.toString().orEmpty()).toString().toByteArray(Charsets.UTF_8)
        file.writeBytes(bytes)
    }

    private fun AtomicFile.writeBytes(bytes: ByteArray) {
        val output = startWrite()
        try {
            output.write(bytes)
            finishWrite(output)
        } catch (error: Exception) {
            failWrite(output)
            throw error
        }
    }
}
