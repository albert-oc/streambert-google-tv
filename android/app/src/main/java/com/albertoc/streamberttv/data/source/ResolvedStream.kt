package com.albertoc.streamberttv.data.source

data class ResolvedStream(
    val url: String,
    val referer: String? = null,
    val origin: String? = null,
    val userAgent: String? = null,
    val subtitleUrl: String? = null,
)
