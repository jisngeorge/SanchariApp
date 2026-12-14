package com.sanchari.bus.data.local

import kotlinx.coroutines.sync.Mutex

/** Shared by foreground editors and background alarm receivers. */
object RecordsAccess {
    val mutex = Mutex()
}
