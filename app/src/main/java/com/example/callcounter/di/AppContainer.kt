package com.example.callcounter.di

import android.content.Context
import com.example.callcounter.data.prefs.PrefsSettingsStore
import com.example.callcounter.data.prefs.SettingsStore
import com.example.callcounter.data.repo.DefaultStatsRepository
import com.example.callcounter.data.repo.StatsRepository
import com.example.callcounter.data.source.ContentResolverCallLogSource
import com.example.callcounter.util.PrefsHelper

/** 极简手写依赖容器：构造依赖一次，供 ViewModel 工厂使用。 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val settingsStore: SettingsStore = PrefsSettingsStore(PrefsHelper(appContext))

    val statsRepository: StatsRepository = DefaultStatsRepository(
        source = ContentResolverCallLogSource(appContext)
    )
}
