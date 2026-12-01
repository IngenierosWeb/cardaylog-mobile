package com.ingenierosweb.jumper.application

data class FaultScanProgress(val completed: Int, val total: Int, val current: String) {
    val fraction: Float get() = if (total <= 0) 0f else (completed.toFloat() / total).coerceIn(0f, 1f)
}
