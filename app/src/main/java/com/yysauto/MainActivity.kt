package com.yysauto

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.yysauto.databinding.ActivityMainBinding
import com.yysauto.service.AutoAccessibilityService
import com.yysauto.service.Capture
import com.yysauto.service.CaptureService
import com.yysauto.ui.Overlay
import com.yysauto.util.Logs
import com.yysauto.util.Prefs.light

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var pendingAction: (() -> Unit)? = null

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            CaptureService.start(this, result.resultCode, data)
            val next = pendingAction
            pendingAction = null
            // 授权完继续干原来要干的事，不用再点一次
            binding.root.postDelayed({ next?.invoke() ?: prepareOverlay() }, 900)
        } else {
            pendingAction = null
            toast("没给录屏权限，识别不了画面")
        }
    }

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 白天 / 黑夜：进页面之前先把主题定下来
        setTheme(if (applicationContext.light) R.style.Theme_OASXM_Light else R.style.Theme_OASXM)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnTheme.text = if (applicationContext.light) "🌙 黑夜" else "☀ 白天"
        binding.btnTheme.setOnClickListener {
            applicationContext.light = !applicationContext.light
            recreate()
        }

        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)

        binding.btnOverlay.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
        binding.btnAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.btnCapture.setOnClickListener { askProjection() }

        binding.btnStart.setOnClickListener {
            begin {
                prepareOverlay()
                binding.root.postDelayed({
                    val ok = Launch.openGame(this)
                    if (!ok) toast("没找到阴阳师，请手动切回游戏再点悬浮窗上的“开始”")
                }, 300)
            }
        }

        binding.btnSim.setOnClickListener {
            begin {
                prepareOverlay()
                startActivity(Intent(this, SimActivity::class.java))
            }
        }

        binding.btnProbe.setOnClickListener {
            val open = { startActivity(Intent(this, ProbeActivity::class.java)) }
            if (!Capture.running) {
                pendingAction = open
                askProjection()
            } else open()
        }

        binding.btnStopAll.setOnClickListener { stopAll() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (Capture.running && canOverlay() && AutoAccessibilityService.ready) prepareOverlay()
    }

    private fun refresh() {
        binding.stOverlay.text = mark(canOverlay())
        binding.stAccess.text = mark(AutoAccessibilityService.ready)
        binding.stCapture.text = mark(Capture.running)
    }

    private fun mark(ok: Boolean) = if (ok) "✅ 已完成" else "❌ 未完成"

    private fun canOverlay() = Settings.canDrawOverlays(this)

    /** 权限齐了就直接跑，缺录屏就先去要授权，回来再接着跑 */
    private fun begin(action: () -> Unit) {
        if (!canOverlay()) return toast("先给悬浮窗权限")
        if (!AutoAccessibilityService.ready) return toast("先在“无障碍”里打开本应用的点击服务")
        if (!Capture.running) {
            pendingAction = action
            askProjection()
            return
        }
        action()
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun prepareOverlay() {
        if (!Overlay.exists() && !Overlay.show(this)) {
            toast("悬浮窗没起来，检查悬浮窗权限")
        }
    }

    private fun stopAll() {
        Overlay.hide()
        CaptureService.stop(this)
        toast("已全部停止")
        refresh()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/** 启动阴阳师（官服/渠道包名都试一遍，渠道后缀很多所以先按前缀扫一遍已装的包） */
object Launch {
    private const val PREFIX = "com.netease.onmyoji"

    private val PACKAGES = listOf(
        "com.netease.onmyoji",
        "com.netease.onmyoji.nearme.gamecenter",
        "com.netease.onmyoji.mi",
        "com.netease.onmyoji.huawei",
        "com.netease.onmyoji.bilibili",
        "com.netease.onmyoji.uc"
    )

    fun openGame(ctx: android.content.Context): Boolean {
        val pm = ctx.packageManager
        val candidates = PACKAGES.toMutableList()
        runCatching {
            pm.getInstalledPackages(0)
                .map { it.packageName }
                .filter { it.startsWith(PREFIX) && it !in candidates }
                .forEach { candidates.add(it) }
        }
        for (p in candidates) {
            val i = pm.getLaunchIntentForPackage(p) ?: continue
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(i) }.isSuccess) {
                Logs.add("打开游戏 $p")
                return true
            }
        }
        return false
    }
}
