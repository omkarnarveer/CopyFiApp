package com.example.copyfi

import android.app.Application
import com.example.copyfi.engine.CopyFiEngine

class CopyFiApp : Application() {
    val engine: CopyFiEngine by lazy { CopyFiEngine(this) }
}
