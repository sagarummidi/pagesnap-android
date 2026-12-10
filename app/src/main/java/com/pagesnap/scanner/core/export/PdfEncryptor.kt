package com.pagesnap.scanner.core.export

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure-Kotlin PDF 1.4 Standard Security Handler (V=2, R=3, 128-bit RC4).
 * Compatible with Android Drive PDF Viewer, Chrome, Adobe Acrobat, Apple Preview, and Edge.
 */
class PdfEncryptor(
    userPassword: String,
    ownerPassword: String = userPassword,
    val fileId: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) },
    val permissions: Int = -44 // Allow printing (high-res) & accessibility; restrict modification
) {
    val ownerKeyO: ByteArray
    val userKeyU: ByteArray
    private val encryptionKey: ByteArray

    init {
        ownerKeyO = computeOwnerKey(ownerPassword, userPassword)
        encryptionKey = computeEncryptionKey(userPassword, ownerKeyO, permissions, fileId)
        userKeyU = computeUserKey(encryptionKey, fileId)
    }

    /**
     * Encrypts a PDF stream or string for the specified indirect object number (generation 0).
     */
    fun encryptObjectBytes(objNumber: Int, data: ByteArray, genNumber: Int = 0): ByteArray {
        val md5 = MessageDigest.getInstance("MD5")
        md5.update(encryptionKey)
        md5.update(
            byteArrayOf(
                (objNumber and 0xFF).toByte(),
                ((objNumber shr 8) and 0xFF).toByte(),
                ((objNumber shr 16) and 0xFF).toByte(),
                (genNumber and 0xFF).toByte(),
                ((genNumber shr 8) and 0xFF).toByte()
            )
        )
        val objKey = md5.digest() // 16 bytes (min(n + 5, 16) = 16 for 128-bit key)
        return rc4(objKey, data)
    }

    fun fileIdHex(): String = toHex(fileId)
    fun ownerKeyHex(): String = toHex(ownerKeyO)
    fun userKeyHex(): String = toHex(userKeyU)

    companion object {
        private val PDF_PADDING = byteArrayOf(
            0x28, 0xBF.toByte(), 0x4E, 0x5E, 0x4E, 0x75, 0x8A.toByte(), 0x41,
            0x64, 0x00, 0x4E, 0x56, 0xFF.toByte(), 0xFA.toByte(), 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6.toByte(), 0xD0.toByte(), 0x68, 0x3E, 0x80.toByte(),
            0x2F, 0x0C, 0xA9.toByte(), 0xFE.toByte(), 0x64, 0x53, 0x69, 0x7A
        )

        private fun padPassword(password: String): ByteArray {
            val raw = password.toByteArray(StandardCharsets.ISO_8859_1)
            val padded = ByteArray(32)
            val len = minOf(raw.size, 32)
            System.arraycopy(raw, 0, padded, 0, len)
            if (len < 32) {
                System.arraycopy(PDF_PADDING, 0, padded, len, 32 - len)
            }
            return padded
        }

        private fun computeOwnerKey(ownerPwd: String, userPwd: String): ByteArray {
            val md5 = MessageDigest.getInstance("MD5")
            var digest = md5.digest(padPassword(ownerPwd.ifEmpty { userPwd }))
            repeat(50) {
                digest = md5.digest(digest)
            }
            var data = padPassword(userPwd)
            for (i in 0 until 20) {
                val iterKey = ByteArray(16) { idx -> (digest[idx].toInt() xor i).toByte() }
                data = rc4(iterKey, data)
            }
            return data
        }

        private fun computeEncryptionKey(
            userPwd: String,
            oValue: ByteArray,
            pValue: Int,
            id0: ByteArray
        ): ByteArray {
            val md5 = MessageDigest.getInstance("MD5")
            md5.update(padPassword(userPwd))
            md5.update(oValue)
            md5.update(
                byteArrayOf(
                    (pValue and 0xFF).toByte(),
                    ((pValue shr 8) and 0xFF).toByte(),
                    ((pValue shr 16) and 0xFF).toByte(),
                    ((pValue shr 24) and 0xFF).toByte()
                )
            )
            md5.update(id0)
            var digest = md5.digest()
            repeat(50) {
                digest = md5.digest(digest)
            }
            return digest.copyOf(16)
        }

        private fun computeUserKey(encKey: ByteArray, id0: ByteArray): ByteArray {
            val md5 = MessageDigest.getInstance("MD5")
            md5.update(PDF_PADDING)
            md5.update(id0)
            var data = md5.digest()
            for (i in 0 until 20) {
                val iterKey = ByteArray(16) { idx -> (encKey[idx].toInt() xor i).toByte() }
                data = rc4(iterKey, data)
            }
            val u = ByteArray(32)
            System.arraycopy(data, 0, u, 0, 16)
            return u
        }

        internal fun rc4(key: ByteArray, input: ByteArray): ByteArray {
            val s = IntArray(256) { it }
            var j = 0
            for (i in 0 until 256) {
                j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
            }
            val out = ByteArray(input.size)
            var i = 0
            j = 0
            for (k in input.indices) {
                i = (i + 1) and 0xFF
                j = (j + s[i]) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
                val keystream = s[(s[i] + s[j]) and 0xFF]
                out[k] = ((input[k].toInt() and 0xFF) xor keystream).toByte()
            }
            return out
        }

        private fun toHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format("%02X", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
