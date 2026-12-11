package com.riya.assistant

import android.app.Application
import android.util.Log

class RiyaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.riya.assistant.ai.AssistantMemory.init(this)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("MeghanaCrashGuard", "Uncaught exception on ${thread.name}", throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
