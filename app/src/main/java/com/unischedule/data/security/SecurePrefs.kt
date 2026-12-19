package com.unischedule.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 教务系统密码的加密存储。
 *
 * ## 为什么不用 androidx.security
 *
 * 构建环境离线，加不了新依赖。而需求本身很小：一个 AES-GCM 加解密 +
 * KeyStore 取密钥，一百行以内，且完全可控。
 *
 * ## 密钥放哪
 *
 * AndroidKeyStore —— 密钥由系统（TEE/StrongBox）保管，**应用读不到明文密钥**，
 * 即使 APK 被反编译、SharedPreferences 被 root 导出，没有硬件里的密钥也解不开。
 * 这是 Android 上保存凭据的推荐做法。
 *
 * ## 存什么
 *
 * 密文与 IV 一起以 Base64 存进普通 SharedPreferences。IV 是公开的（GCM 要求每次
 * 加密都换一个），不需要保密；它只保证同样的明文每次密文都不同。
 */
object SecurePrefs {

    private const val PREFS = "secure_prefs"
    private const val KEY_ALIAS = "unischedule.hub.credentials"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128

    /** 学号：明文保存。它本身不是秘密，且要回填到输入框 */
    fun saveUsername(context: Context, username: String) {
        prefs(context).edit().putString(KEY_USERNAME, username).apply()
    }

    fun loadUsername(context: Context): String? =
        prefs(context).getString(KEY_USERNAME, null)?.takeIf { it.isNotBlank() }

    /** 密码：加密保存。传 null 清除 */
    fun savePassword(context: Context, password: String?) {
        val editor = prefs(context).edit()
        if (password.isNullOrEmpty()) {
            editor.remove(KEY_PASSWORD).apply()
            return
        }
        val encrypted = runCatching { encrypt(password) }.getOrNull()
        if (encrypted == null) {
            // 加密失败（极罕见：KeyStore 不可用）时宁可不存，也不明文落盘
            editor.remove(KEY_PASSWORD).apply()
        } else {
            editor.putString(KEY_PASSWORD, encrypted).apply()
        }
    }

    /** 解密失败（换机、清 KeyStore）时返回 null，调用方回退为「请重新输入密码」 */
    fun loadPassword(context: Context): String? {
        val stored = prefs(context).getString(KEY_PASSWORD, null) ?: return null
        return runCatching { decrypt(stored) }.getOrNull()
    }

    fun hasPassword(context: Context): Boolean =
        prefs(context).contains(KEY_PASSWORD)

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    // ---------------- 加解密 ----------------

    /** 返回 "base64(iv):base64(ciphertext)" */
    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(cipherText, Base64.NO_WRAP)
        return "$iv:$body"
    }

    private fun decrypt(stored: String): String? {
        val parts = stored.split(':')
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val body = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // 不要求用户认证：自动登录时不能弹指纹框
                .setUserAuthenticationRequired(false)
                .build()
        )
        return generator.generateKey()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val KEY_USERNAME = "hub_username"
    private const val KEY_PASSWORD = "hub_password_enc"
}
