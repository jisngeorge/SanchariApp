package com.sanchari.bus.service

import com.sanchari.bus.data.model.StopAlertStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object StopAlertRuntime {
    internal val mutableStatus = MutableStateFlow<StopAlertStatus?>(null)
    val status = mutableStatus.asStateFlow()
    @Volatile internal var running = false
}
