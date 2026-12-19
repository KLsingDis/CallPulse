package com.example.callcounter.di

import android.content.Context
import com.example.callcounter.data.prefs.PrefsSettingsStore
import com.example.callcounter.data.prefs.SettingsStore
import com.example.callcounter.data.repo.DefaultScopeOverviewRepository
import com.example.callcounter.data.repo.DefaultStatsRepository
import com.example.callcounter.data.repo.ScopeOverviewRepository
import com.example.callcounter.data.repo.StatsRepository
import com.example.callcounter.data.source.ContentResolverCallLogSource
import com.example.callcounter.util.PrefsHelper

/** 极简手写依赖容器：构造依赖一次，供 ViewModel 工厂使用。 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext
    private val prefsHelper = PrefsHelper(appContext)

    val settingsStore: SettingsStore = PrefsSettingsStore(prefsHelper)

    val statsRepository: StatsRepository = DefaultStatsRepository(
        source = ContentResolverCallLogSource(appContext)
    )

    val scopeOverviewRepository: ScopeOverviewRepository =
        DefaultScopeOverviewRepository(prefsHelper)
}
