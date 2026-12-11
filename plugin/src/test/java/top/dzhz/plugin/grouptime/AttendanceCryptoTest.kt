package top.dzhz.plugin.grouptime

import java.util.UUID
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AttendanceCryptoTest {
    @Test
    fun aResponseIsBoundToOneMeetingMemberAndNotice() {
        val meeting = UUID.randomUUID()
        val member = UUID.randomUUID()
        val key = OnlineCrypto.noticeKey(OnlineCrypto.token())
        val notice = OnlineCrypto.encryptNotice(meeting, member, TimeRange(0, 600, 660), key)
        val replacement = OnlineCrypto.encryptNotice(meeting, member, TimeRange(0, 660, 720), key)
        for (answer in AttendanceAnswer.entries) {
            val encrypted = OnlineCrypto.encryptAttendance(meeting, member, notice, answer, key)
            assertEquals(39, encrypted.length)
            assertEquals(answer, OnlineCrypto.decryptAttendance(meeting, member, notice, encrypted, key))
            assertThrows(AEADBadTagException::class.java) {
                OnlineCrypto.decryptAttendance(meeting, member, replacement, encrypted, key)
            }
            assertThrows(AEADBadTagException::class.java) {
                OnlineCrypto.decryptAttendance(meeting, UUID.randomUUID(), notice, encrypted, key)
            }
            assertThrows(AEADBadTagException::class.java) {
                OnlineCrypto.decryptAttendance(meeting, member, notice, encrypted, OnlineCrypto.noticeKey(OnlineCrypto.token()))
            }
        }
    }
}
