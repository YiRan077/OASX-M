package com.yysauto

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.yysauto.databinding.ActivityProbeBinding
import com.yysauto.service.Capture
import com.yysauto.util.Mode
import com.yysauto.util.Prefs.mode
import com.yysauto.vision.Keywords
import com.yysauto.vision.Ocr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 识图探针：把当前画面上的文字连同坐标全部列出来，并标出被当成“挑战/结算”的命中。
 * 游戏文案变了、按钮挪了，用它抓一次就能核对。
 */
class ProbeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProbeBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ui = Handler(Looper.getMainLooper())
    private var live = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProbeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnShot.setOnClickListener { shoot() }
        binding.btnCopy.setOnClickListener { copyAll() }
        binding.btnLive.setOnClickListener {
            live = !live
            binding.btnLive.text = if (live) "停止实时" else "实时"
            if (live) pump()
        }
        binding.btnClose.setOnClickListener { finish() }
    }

    private fun pump() {
        if (!live) return
        shoot()
        ui.postDelayed({ pump() }, 2000)
    }

    private fun shoot() {
        val bmp = Capture.grabber.grab()
        if (bmp == null) {
            binding.txtOut.text = "还没有画面，回首页授权录屏再来"
            return
        }
        binding.img.setImageBitmap(bmp)
        val scale = Capture.grabber.scale
        val mode = applicationContext.mode
        scope.launch {
            val hits = withContext(Dispatchers.Default) { Ocr.scan(bmp, scale) }
            val sb = StringBuilder()
            sb.appendLine("屏幕 ${Capture.grabber.width}x${Capture.grabber.height} · scale=$scale · 模式=${Mode.label(mode)}")
            sb.appendLine("共 ${hits.size} 段文字：")
            for (h in hits) {
                val t = Keywords.classify(h.text, mode)
                val mark = when (t) {
                    null -> "  "
                    com.yysauto.vision.Target.CHALLENGE -> "开战→"
                    com.yysauto.vision.Target.SETTLE -> "结算→"
                    com.yysauto.vision.Target.FATAL -> "异常→"
                }
                sb.appendLine("$mark ${h.text}  [${h.rect.left},${h.rect.top},${h.rect.right},${h.rect.bottom}]")
            }
            binding.txtOut.text = sb.toString()
        }
    }

    private fun copyAll() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("ocr", binding.txtOut.text))
        Toast.makeText(this, "已复制，可直接粘贴发给开发", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        live = false
        ui.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }
}
