package app.assistente

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diary.start(this)
    }
}
