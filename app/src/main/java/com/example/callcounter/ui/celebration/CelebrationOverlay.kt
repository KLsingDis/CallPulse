package com.example.callcounter.ui.celebration

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import com.example.callcounter.R
import com.example.callcounter.databinding.ViewCelebrationOverlayBinding

/**
 * 目标达成庆祝浮层：半透明遮罩 + 居中庆祝卡 + 礼花粒子层。
 * 点遮罩/按钮/4 秒自动淡出；系统移除动画或省电模式只展示静态卡片。
 */
class CelebrationOverlay(private val context: Context) {

    private var dialog: Dialog? = null
    private var confetti: ConfettiView? = null
    private var autoDismiss: Runnable? = null
    private var onDismissCallback: (() -> Unit)? = null

    fun show(total: Int, onDismiss: (() -> Unit)? = null) {
        dismissActive()
        val binding = ViewCelebrationOverlayBinding.inflate(LayoutInflater.from(context))
        binding.tvCelebrationMessage.text =
            context.getString(R.string.celebration_message, total)
        binding.celebrationMask.contentDescription = context.getString(R.string.celebration_close)

        val d = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(binding.root)
            setTitle(R.string.celebration_title)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
        }
        d.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        onDismissCallback = onDismiss
        d.setOnDismissListener {
            stopAnimations()
            autoDismiss = null
            if (dialog === d) dialog = null
            confetti = null
            val callback = onDismissCallback
            onDismissCallback = null
            callback?.invoke()
        }
        binding.celebrationMask.setOnClickListener { d.dismiss() }
        binding.btnCelebrationContinue.setOnClickListener { d.dismiss() }

        val animate = shouldAnimateParticles()
        binding.celebrationMask.alpha = 0f
        binding.celebrationCard.alpha = 0f
        if (animate) {
            binding.celebrationCard.scaleX = 0.92f
            binding.celebrationCard.scaleY = 0.92f
            binding.celebrationCard.translationY = 12f * context.resources.displayMetrics.density
        }

        dialog = d
        confetti = binding.confettiView
        d.setOnShowListener {
            d.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        d.show()

        val maskDuration = if (animate) 150L else 80L
        binding.celebrationMask.animate().alpha(1f).setDuration(maskDuration).start()
        if (animate) {
            binding.celebrationCard.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(300L)
                .setInterpolator(OvershootInterpolator(1.15f))
                .start()
            binding.confettiView.startFireworks()
        } else {
            binding.celebrationCard.animate().alpha(1f).setDuration(maskDuration).start()
        }

        val auto = Runnable {
            if (dialog === d && d.isShowing) d.dismiss()
        }
        autoDismiss = auto
        binding.root.postDelayed(auto, AUTO_DISMISS_MS)
    }

    fun destroy() {
        onDismissCallback = null
        dismissActive()
    }

    private fun dismissActive() {
        stopAnimations()
        val d = dialog
        dialog = null
        if (d != null && d.isShowing) d.dismiss()
    }

    private fun stopAnimations() {
        confetti?.stop()
        val root = dialog?.window?.decorView
        val auto = autoDismiss
        if (root != null && auto != null) root.removeCallbacks(auto)
        autoDismiss = null
    }

    private fun shouldAnimateParticles(): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager?.isPowerSaveMode == true) return false
        val resolver = context.contentResolver
        val animatorScale = Settings.Global.getFloat(
            resolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        if (animatorScale == 0f) return false
        val transitionScale = Settings.Global.getFloat(
            resolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        )
        val windowScale = Settings.Global.getFloat(
            resolver,
            Settings.Global.WINDOW_ANIMATION_SCALE,
            1f
        )
        return transitionScale != 0f && windowScale != 0f
    }

    private companion object {
        const val AUTO_DISMISS_MS = 4000L
    }
}
