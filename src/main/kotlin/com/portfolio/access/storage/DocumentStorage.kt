package com.portfolio.access.storage

import com.portfolio.access.config.AccessProperties
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

interface DocumentStorage {
    fun store(bytes: ByteArray): String
    fun load(key: String): ByteArray
    fun delete(key: String)
}

/**
 * AES-256-GCM. 저장 형식: [12바이트 IV][암호문+16바이트 인증태그]
 * GCM 은 무결성까지 검증하므로 저장 파일이 바뀌면 복호화가 실패한다.
 */
class AesGcmCipher(base64Key: String) {
    private val key = SecretKeySpec(
        Base64.getDecoder().decode(base64Key).also {
            require(it.size == 32) { "암호화 키는 32바이트(AES-256)여야 합니다." }
        },
        "AES",
    )
    private val random = SecureRandom()

    fun encrypt(plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_LENGTH).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return iv + cipher.doFinal(plain)
    }

    fun decrypt(data: ByteArray): ByteArray {
        val iv = data.copyOfRange(0, IV_LENGTH)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(data, IV_LENGTH, data.size - IV_LENGTH)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128
    }
}

/** 로컬 파일 시스템 구현. 운영에서는 같은 인터페이스로 S3 등 오브젝트 스토리지 구현을 붙인다. */
@Component
class EncryptedFileDocumentStorage(props: AccessProperties) : DocumentStorage {
    private val root: Path = Paths.get(props.storage.dir).toAbsolutePath().also { Files.createDirectories(it) }
    private val cipher = AesGcmCipher(props.storage.encryptionKey)

    override fun store(bytes: ByteArray): String {
        val key = UUID.randomUUID().toString()
        Files.write(pathOf(key), cipher.encrypt(bytes))
        return key
    }

    override fun load(key: String): ByteArray = cipher.decrypt(Files.readAllBytes(pathOf(key)))

    override fun delete(key: String) {
        Files.deleteIfExists(pathOf(key))
    }

    private fun pathOf(key: String): Path {
        // 키는 항상 서버가 만든 UUID 지만, 경로 조작을 막기 위해 형식을 한 번 더 확인한다.
        require(KEY_PATTERN.matches(key)) { "잘못된 저장 키" }
        return root.resolve("$key.bin")
    }

    companion object {
        private val KEY_PATTERN = Regex("^[0-9a-f-]{36}$")
    }
}
