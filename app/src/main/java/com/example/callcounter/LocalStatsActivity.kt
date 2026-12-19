package com.example.callcounter

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.callcounter.databinding.ActivityLocalStatsBinding
import com.example.callcounter.databinding.ItemPeriodDetailRowBinding
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import kotlinx.coroutines.launch

/**
 * 二级「本机统计」页面：只在本机查看周/月汇总与按天明细，与后台上报无关。
 */
class LocalStatsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLocalStatsBinding

    private val container: AppContainer by lazy { (application as CallPulseApp).container }

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(
            repository = container.statsRepository,
            settingsStore = container.settingsStore,
            overviewRepository = container.scopeOverviewRepository
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLocalStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.localModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            viewModel.selectMode(
                if (checkedId == binding.btnLocalMonth.id) {
                    StatsViewMode.MONTH
                } else {
                    StatsViewMode.WEEK
                }
            )
        }
        binding.localModeGroup.check(binding.btnLocalWeek.id)
        viewModel.selectMode(StatsViewMode.WEEK)
        observeState()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
            }
        }
    }

    private fun render(state: MainUiState) {
        val isWeek = state.mode != StatsViewMode.MONTH
        binding.tvLocalTitle.setText(if (isWeek) R.string.week_total else R.string.month_total)
        binding.tvLocalTotal.text = state.summary.total.toString()
        binding.tvLocalIncoming.text = getString(R.string.incoming_value, state.summary.incoming)
        binding.tvLocalOutgoing.text = getString(R.string.outgoing_value, state.summary.outgoing)
        renderRows(state)
    }

    private fun renderRows(state: MainUiState) {
        val rows = binding.localDetailRows
        rows.removeAllViews()
        state.daily.forEachIndexed { index, day ->
            val row = ItemPeriodDetailRowBinding.inflate(layoutInflater, rows, false)
            row.tvDate.text = day.date
            row.tvTotal.text = day.total.toString()
            row.tvIncoming.text = day.incoming.toString()
            row.tvOutgoing.text = day.outgoing.toString()
            rows.addView(row.root)
            if (index < state.daily.lastIndex) {
                val divider = View(this).apply {
                    setBackgroundColor(getColor(R.color.detail_divider))
                }
                rows.addView(divider, LinearLayout.LayoutParams(-1, 1))
            }
        }
    }
}
