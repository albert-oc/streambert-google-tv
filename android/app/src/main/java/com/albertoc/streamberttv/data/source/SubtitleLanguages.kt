package com.albertoc.streamberttv.data.source

data class SubtitleLanguage(
    val code: String,
    val label: String,
)

object SubtitleLanguages {
    val defaults: List<SubtitleLanguage> = listOf(
        SubtitleLanguage("en", "English"),
        SubtitleLanguage("es", "Spanish"),
        SubtitleLanguage("pt", "Portuguese"),
        SubtitleLanguage("fr", "French"),
        SubtitleLanguage("de", "German"),
        SubtitleLanguage("it", "Italian"),
        SubtitleLanguage("ja", "Japanese"),
        SubtitleLanguage("ko", "Korean"),
        SubtitleLanguage("zh", "Chinese"),
        SubtitleLanguage("off", "Off"),
    )

    fun labelFor(code: String): String =
        defaults.firstOrNull { it.code.equals(code, true) }?.label
            ?: code.uppercase()

    fun normalize(code: String?): String {
        val c = code?.trim()?.lowercase().orEmpty()
        if (c.isBlank() || c == "und" || c == "unknown") return ""
        return c.take(2)
    }

    /** Rough expectation before play — not a guarantee the provider has that track. */
    fun sourceSubtitleHint(sourceId: String): String {
        val src = PlayerSources.byId(sourceId)
        return when {
            src.nativeHls -> "Usually includes subtitles (native HLS)"
            src.langParam != null -> "Supports subtitle language request (${src.langParam})"
            src.id == "vidnest" -> "May include subtitles in player"
            else -> "Subtitles depend on provider; checked after Play"
        }
    }
}
