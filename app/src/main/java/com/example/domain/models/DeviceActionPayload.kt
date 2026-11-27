package com.example.domain.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DeviceActionPayload(
    val action: String,
    val x: Int? = null,
    val y: Int? = null,
    val x1: Int? = null,
    val y1: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val ms: Long? = null,
    @SerialName("duration_ms")
    val durationMs: Int? = null,
    val text: String? = null,
    val command: String? = null,
    @SerialName("package")
    val packageName: String? = null,
    @SerialName("package_name")
    val altPackageName: String? = null,
    @SerialName("opens_new_screen")
    val opensNewScreen: Boolean? = null
)
