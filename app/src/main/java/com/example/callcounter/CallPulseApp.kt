package com.example.callcounter

import android.app.Application
import com.example.callcounter.di.AppContainer

class CallPulseApp : Application() {

    val container: AppContainer by lazy { AppContainer(this) }
}
