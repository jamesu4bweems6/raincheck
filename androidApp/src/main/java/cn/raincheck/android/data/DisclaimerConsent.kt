package cn.raincheck.android.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest

/** 同意记录只对应当前声明。忽略行尾差异，避免跨系统构建导致重复提示。 */
internal class DisclaimerConsent(
    markdown: String?,
    savedRevision: String?,
    private val saveRevision: (String) -> Unit,
) {
    val lines = markdown.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        .takeIf { it.size > 1 && it.first().startsWith("# ") }.orEmpty()
    private val revision = lines.takeIf { it.isNotEmpty() }?.let {
        MessageDigest.getInstance("SHA-256").digest(it.joinToString("\n").toByteArray())
            .joinToString("") { byte -> "%02x".format(byte) }
    }
    var accepted by mutableStateOf(revision != null && savedRevision == revision)
        private set

    fun accept() {
        val current = revision ?: return
        if (accepted) return
        saveRevision(current)
        accepted = true
    }

    companion object {
        fun load(context: Context): DisclaimerConsent {
            val prefs = context.getSharedPreferences("raincheck.disclaimer", Context.MODE_PRIVATE)
            val markdown = runCatching {
                context.assets.open("DISCLAIMER.md").bufferedReader().use { it.readText() }
            }.getOrNull()
            return DisclaimerConsent(markdown, prefs.getString("acceptedRevision", null)) {
                prefs.edit().putString("acceptedRevision", it).apply()
            }
        }
    }
}
