package dev.send.matrix

import android.app.Application

/** Send's application without the Matrix SDK's native library, which tests on the JVM can't load. */
class PlainApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppText.context = this
    }
}
