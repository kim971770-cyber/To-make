package com.phoneeye.app

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

class Prefs(c: Context) {
    private val p = c.applicationContext.getSharedPreferences("phone_eye", Context.MODE_PRIVATE)

    var relay: String
        get() = p.getString("relay", "")!!
        set(v) = p.edit().putString("relay", v).apply()

    var on: Boolean
        get() = p.getBoolean("on", false)
        set(v) = p.edit().putBoolean("on", v).apply()

    /** Lets Claude answer install and permission dialogs and fill password fields. Only the owner can turn it on. */
    var consent: Boolean
        get() = p.getBoolean("consent", false)
        set(v) = p.edit().putBoolean("consent", v).apply()

    /** The book of mistakes, as JSON. */
    var notes: String
        get() = p.getString("notes", "{}")!!
        set(v) = p.edit().putString("notes", v).apply()

    /** Known only to this phone. Claude's address carries its hash. */
    val key: String
        get() = p.getString("key", null) ?: newKey()

    fun newKey(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val k = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        p.edit().putString("key", k).apply()
        return k
    }

    val claudeUrl: String
        get() = "$relay/mcp/" + MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** Accepts what people paste and returns scheme://host[:port], or null. */
        fun cleanRelay(text: String): String? {
            val t = text.trim().trimEnd('/')
            val u = if ("://" in t) t else "https://$t"
            val m = Regex("(https?)://([A-Za-z0-9.-]+(?::\\d+)?)(/.*)?").matchEntire(u) ?: return null
            val host = m.groupValues[2].lowercase()
            if (m.groupValues[1] == "http" && host.substringBefore(':') !in listOf("localhost", "127.0.0.1", "10.0.2.2")) return null
            if ('.' !in host && !host.startsWith("localhost")) return null
            return "${m.groupValues[1]}://$host"
        }
    }
}
