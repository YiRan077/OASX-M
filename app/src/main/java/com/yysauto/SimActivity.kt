package com.yysauto

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.yysauto.databinding.ActivitySimBinding

/**
 * 自测用假战斗页：验证“识别按钮 → 随机点 → 循环”这条链路，不需要装游戏。
 */
class SimActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySimBinding
    private val ui = Handler(Looper.getMainLooper())
    private var round = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySimBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnChallenge.setOnClickListener { startFight() }
        binding.btnSettle.setOnClickListener { settle() }
        showChallenge()
    }

    private fun startFight() {
        round++
        binding.txtRound.text = "第 $round 次"
        binding.btnChallenge.visibility = View.GONE
        binding.btnSettle.visibility = View.GONE
        binding.txtTip.text = "战斗中..."
        ui.postDelayed({
            if (isFinishing) return@postDelayed
            binding.txtTip.text = "战斗结束，点结算"
            binding.btnSettle.visibility = View.VISIBLE
        }, 2200)
    }

    private fun settle() {
        binding.txtTip.text = "已结算，等待下一场"
        binding.btnSettle.visibility = View.GONE
        ui.postDelayed({ if (!isFinishing) showChallenge() }, 900)
    }

    private fun showChallenge() {
        binding.txtTip.text = "准备就绪"
        binding.btnChallenge.visibility = View.VISIBLE
        binding.btnSettle.visibility = View.GONE
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
