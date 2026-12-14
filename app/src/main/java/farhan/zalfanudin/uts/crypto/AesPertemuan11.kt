package farhan.zalfanudin.uts.crypto

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.StringTokenizer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Implementasi Kriptografi AES persis sesuai Modul Kuliah:
 * Pemrograman Mobile Lanjut - Pertemuan 11 / PML 14
 * Dosen: Benni Agung Nugroho, S.Kom., M.Cs.
 * Algoritma: AES/CBC/PKCS5PADDING dengan dummy prefix verifikasi.
 */
// Fitur UAS #10 (Encryption/Decryption AES): enkripsi dan dekripsi data sensitif transaksi pesanan.
object AesPertemuan11 {

    val panjangKey = setOf(16, 24, 32)
    const val dummyStr = "0000000000000000:;"

    fun generateSecretKey(secret: String): SecretKeySpec? {
        if (secret.length !in panjangKey) {
            return null
        }
        return SecretKeySpec(secret.toByteArray(), "AES")
    }

    fun generateInitVect(): IvParameterSpec {
        val iv = ByteArray(16)
        val secureRandom = SecureRandom()
        secureRandom.nextBytes(iv)
        return IvParameterSpec(iv)
    }

    fun encrypt(plainText: String, secretKey: SecretKey?, iv: IvParameterSpec): String {
        if (secretKey == null) return ""
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5PADDING")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, iv)
            val encryptedText = cipher.doFinal((dummyStr + plainText).toByteArray())
            // Simpan IV di depan (16 bytes) agar saat dekripsi IV dapat dipulihkan
            val combined = iv.iv + encryptedText
            Base64.encodeToString(combined, Base64.DEFAULT)
        } catch (e: Exception) {
            ""
        }
    }

    fun decrypt(encryptedText: String, secretKey: SecretKey?): String {
        if (secretKey == null) return ""
        return try {
            val decoded = Base64.decode(encryptedText, Base64.DEFAULT)
            if (decoded.size < 16) return ""
            val ivBytes = decoded.copyOfRange(0, 16)
            val cipherBytes = decoded.copyOfRange(16, decoded.size)

            val iv = IvParameterSpec(ivBytes)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5PADDING")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, iv)
            val decryptedBytes = cipher.doFinal(cipherBytes)
            val tokens = StringTokenizer(String(decryptedBytes), ":;")
            tokens.nextToken() // buang dummyStr
            tokens.nextToken() // ambil plainText asli
        } catch (e: GeneralSecurityException) {
            ""
        } catch (e: Exception) {
            ""
        }
    }

    // =========================================================================
    // PENERAPAN KOTLIN COROUTINE & THREADING (SESUAI MATERI PML)
    // =========================================================================
    // 1. Dispatchers.Default / Dispatchers.IO:
    //    Menjalankan proses enkripsi & dekripsi AES yang memakan siklus CPU
    //    di THREAD LATAR BELAKANG (Background Worker Thread) via Kotlin Coroutine.
    // 2. Dispatchers.Main (Main Thread / UI Thread):
    //    Thread utama yang memanggil coroutine ini dan menerima hasil teks pulih
    //    untuk langsung ditampilkan ke komponen UI (TextView, Toast, Card).
    // =========================================================================

    /**
     * Enkripsi AES asinkron berbasis KOTLIN COROUTINE.
     * Menggunakan withContext(Dispatchers.Default) agar tidak membebani Main Thread.
     */
    suspend fun encryptCoroutine(plainText: String, secretKey: SecretKey?, iv: IvParameterSpec): String =
        withContext(Dispatchers.Default) {
            // [BACKGROUND THREAD / COROUTINE WORKER]
            // Komputasi matematis cipher AES dijalankan di background thread
            encrypt(plainText, secretKey, iv)
        }

    /**
     * Dekripsi AES asinkron berbasis KOTLIN COROUTINE.
     * Menggunakan withContext(Dispatchers.Default) agar tidak membekukan (freeze) Main Thread.
     */
    suspend fun decryptCoroutine(encryptedText: String, secretKey: SecretKey?): String =
        withContext(Dispatchers.Default) {
            // [BACKGROUND THREAD / COROUTINE WORKER]
            // Operasi dekripsi byte array AES diproses di background thread
            decrypt(encryptedText, secretKey)
        }

    /**
     * Enkripsi AES/CBC/PKCS5PADDING yang aman untuk field database (mendukung karakter ':' atau ';').
     * Menghasilkan payload berawalan "AES1:" agar kompatibel dengan record plaintext lama.
     */
    fun encryptSafe(plainText: String, secretKey: SecretKey?): String {
        if (plainText.isEmpty() || secretKey == null) return plainText
        return try {
            val iv = generateInitVect()
            val cipher = Cipher.getInstance("AES/CBC/PKCS5PADDING")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, iv)
            val encryptedBytes = cipher.doFinal((dummyStr + plainText).toByteArray(Charsets.UTF_8))
            val combined = iv.iv + encryptedBytes
            "AES1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            plainText
        }
    }

    /**
     * Dekripsi AES/CBC/PKCS5PADDING untuk field database yang dienkripsi dengan [encryptSafe].
     * Otomatis fallback mengembalikan nilai asli apabila data lama belum terenkripsi.
     */
    fun decryptSafe(storedValue: String, secretKey: SecretKey?): String {
        if (!storedValue.startsWith("AES1:") || secretKey == null) return storedValue
        return try {
            val rawBase64 = storedValue.removePrefix("AES1:")
            val decoded = Base64.decode(rawBase64, Base64.NO_WRAP)
            if (decoded.size <= 16) return storedValue
            val ivBytes = decoded.copyOfRange(0, 16)
            val cipherBytes = decoded.copyOfRange(16, decoded.size)

            val cipher = Cipher.getInstance("AES/CBC/PKCS5PADDING")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, IvParameterSpec(ivBytes))
            val plainWithDummy = String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            if (plainWithDummy.startsWith(dummyStr)) {
                plainWithDummy.removePrefix(dummyStr)
            } else {
                storedValue
            }
        } catch (_: Exception) {
            storedValue
        }
    }
}

