package com.vankhanh.iptv.model

data class Channel(
    val id: String,
    val name: String,
    val url: String,
    val chno: String = "",
    val tvgId: String = "",
    val logo: String = "",
    val group: String = "Chưa phân loại",
    val streamType: String = "unknown",
    val licenseType: String = "",
    val clearKeys: Map<String, String> = emptyMap(),
    val licenseUrl: String = "",
    val headers: Map<String, String> = emptyMap()
)
