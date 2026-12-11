package top.dzhz.plugin.grouptime

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal data class OnlineInvite(val joinKey: String, val publicKey: String) {
    init {
        require(ONLINE_TOKEN.matches(joinKey))
        OnlineCrypto.readPublicKey(publicKey)
    }

    fun toJson() = JSONObject().put("joinKey", joinKey).put("publicKey", publicKey)

    companion object {
        fun fromJson(json: JSONObject) = OnlineInvite(json.getString("joinKey"), json.getString("publicKey"))
    }
}

internal data class OnlineAccess(
    val invite: OnlineInvite,
    val memberKey: String,
    val organizerKey: String? = null,
    val noticeKey: String? = null,
) {
    val isOrganizer get() = organizerKey != null
}

private val ONLINE_TOKEN = Regex("[A-Za-z0-9_-]{43}")

internal object OnlineCrypto {
    private const val RSA_BYTES = 256
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val PADDED_BYTES = 2048
    private const val CIPHERTEXT_BYTES = RSA_BYTES + NONCE_BYTES + TAG_BITS / 8 + PADDED_BYTES
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    // Android Keystore's OAEP implementation uses MGF1-SHA1 by default on API 31–34.
    private val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    fun token(): String = encode(randomBytes(32))
    fun encode(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun readPublicKey(encoded: String): PublicKey {
        require(encoded.length in 1..512)
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decoder.decode(encoded))) as RSAPublicKey
        require(key.modulus.bitLength() == RSA_BYTES * 8)
        return key
    }

    fun encrypt(ballot: Ballot, key: PublicKey): String {
        val data = Sharing.ballotJson(ballot).toString().toByteArray(Charsets.UTF_8)
        require(data.size <= PADDED_BYTES - Int.SIZE_BYTES)
        val padded = ByteBuffer.allocate(PADDED_BYTES).putInt(data.size).put(data).array()
        val aesKey = randomBytes(32)
        val nonce = randomBytes(NONCE_BYTES)
        val wrapping = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        wrapping.init(Cipher.ENCRYPT_MODE, key, oaep)
        val wrappedKey = wrapping.doFinal(aesKey)
        val cipher = gcm(Cipher.ENCRYPT_MODE, aesKey, nonce, ballot.meeting, ballot.member)
        return encode(wrappedKey + nonce + cipher.doFinal(padded))
    }

    fun decrypt(meeting: UUID, member: UUID, encrypted: String, key: PrivateKey): Ballot {
        require(encrypted.length == 3110)
        val binary = decoder.decode(encrypted)
        require(binary.size == CIPHERTEXT_BYTES)
        val wrapping = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        wrapping.init(Cipher.DECRYPT_MODE, key, oaep)
        val aesKey = wrapping.doFinal(binary, 0, RSA_BYTES)
        require(aesKey.size == 32)
        val offset = RSA_BYTES + NONCE_BYTES
        val nonce = binary.copyOfRange(RSA_BYTES, offset)
        val cipher = gcm(Cipher.DECRYPT_MODE, aesKey, nonce, meeting, member)
        val data = ByteBuffer.wrap(cipher.doFinal(binary, offset, binary.size - offset))
        val length = data.int
        require(length in 1..data.remaining())
        val plaintext = ByteArray(length).also { data.get(it) }
        return Sharing.ballot(JSONObject(plaintext.toString(Charsets.UTF_8))).also {
            require(it.meeting == meeting && it.member == member)
        }
    }

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, meeting: UUID, member: UUID): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD("grouptime-v1:$meeting:$member".toByteArray(Charsets.UTF_8))
        }

    fun noticeKey(encoded: String): ByteArray = decoder.decode(encoded).also { require(it.size == 32) }

    fun noticeKeyTag(key: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) }

    fun wrapNoticeKey(key: ByteArray, publicKey: PublicKey): String =
        encode(Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply {
            init(Cipher.ENCRYPT_MODE, publicKey, oaep)
        }.doFinal(key))

    fun unwrapNoticeKey(encoded: String, privateKey: PrivateKey): ByteArray =
        Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply {
            init(Cipher.DECRYPT_MODE, privateKey, oaep)
        }.doFinal(decoder.decode(encoded)).also { require(it.size == 32) }

    fun encryptNotice(meeting: UUID, member: UUID, time: TimeRange, key: ByteArray): String {
        val nonce = randomBytes(NONCE_BYTES)
        val plain = ByteBuffer.allocate(3 * Int.SIZE_BYTES).putInt(time.day).putInt(time.start).putInt(time.end)
        val cipher = noticeCipher(Cipher.ENCRYPT_MODE, key, nonce, meeting, member)
        return encode(nonce + cipher.doFinal(plain.array()))
    }

    fun decryptNotice(meeting: UUID, member: UUID, encoded: String, key: ByteArray): TimeRange {
        val bytes = decoder.decode(encoded)
        require(bytes.size == NONCE_BYTES + TAG_BITS / 8 + 3 * Int.SIZE_BYTES)
        val nonce = bytes.copyOfRange(0, NONCE_BYTES)
        val cipher = noticeCipher(Cipher.DECRYPT_MODE, key, nonce, meeting, member)
        val plain = ByteBuffer.wrap(cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES))
        return TimeRange(plain.int, plain.int, plain.int)
    }

    fun encryptAttendance(meeting: UUID, member: UUID, notice: String, answer: AttendanceAnswer, key: ByteArray): String {
        val nonce = randomBytes(NONCE_BYTES)
        val cipher = attendanceCipher(Cipher.ENCRYPT_MODE, key, nonce, meeting, member, notice)
        return encode(nonce + cipher.doFinal(byteArrayOf(answer.wire)))
    }

    fun decryptAttendance(meeting: UUID, member: UUID, notice: String, encoded: String, key: ByteArray): AttendanceAnswer {
        val bytes = decoder.decode(encoded)
        require(bytes.size == NONCE_BYTES + TAG_BITS / 8 + 1)
        val cipher = attendanceCipher(Cipher.DECRYPT_MODE, key, bytes.copyOfRange(0, NONCE_BYTES), meeting, member, notice)
        val answer = cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES).single()
        return AttendanceAnswer.entries.first { it.wire == answer }
    }

    private fun attendanceCipher(mode: Int, key: ByteArray, nonce: ByteArray, meeting: UUID, member: UUID, notice: String): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD("grouptime-attendance-v1:$meeting:$member:$notice".toByteArray(Charsets.UTF_8))
        }

    private fun noticeCipher(mode: Int, key: ByteArray, nonce: ByteArray, meeting: UUID, member: UUID): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD("grouptime-notice-v1:$meeting:$member".toByteArray(Charsets.UTF_8))
        }

    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
}

internal object OrganizerKeys {
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun alias(id: UUID) = "top.dzhz.plugin.grouptime.online.$id"

    fun create(id: UUID): PublicKey {
        val alias = alias(id)
        return store().getCertificate(alias)?.publicKey ?: KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore",
        ).apply {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .build(),
            )
        }.generateKeyPair().public
    }

    fun privateKey(id: UUID): PrivateKey = store().getKey(alias(id), null) as? PrivateKey
        ?: throw IllegalArgumentException("此设备上找不到组织者的解密密钥。")

    fun delete(id: UUID) = store().deleteEntry(alias(id))
}
