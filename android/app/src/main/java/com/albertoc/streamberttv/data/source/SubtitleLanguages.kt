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
}
