package com.eggbot.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import kotlin.math.abs

object Store {
    private fun p(c: Context) = c.getSharedPreferences("eggbot", Context.MODE_PRIVATE)
    fun getF(c: Context, k: String, d: Float) = p(c).getFloat(k, d)
    fun putF(c: Context, k: String, v: Float) = p(c).edit().putFloat(k, v).apply()
    fun getI(c: Context, k: String, d: Int) = p(c).getInt(k, d)
    fun putI(c: Context, k: String, v: Int) = p(c).edit().putInt(k, v).apply()

    fun samples(c: Context, kind: String): List<IntArray> {
        val s = p(c).getString("s_$kind", "") ?: ""
        return s.split(";").filter { it.isNotEmpty() }
            .map { r -> r.split(",").map { it.toInt() }.toIntArray() }
    }

    fun addSample(c: Context, kind: String, a: IntArray) {
        val l = samples(c, kind).toMutableList()
        l.add(a)
        while (l.size > 20) l.removeAt(0)
        p(c).edit().putString("s_$kind", l.joinToString(";") { it.joinToString(",") }).apply()
    }

    fun clear(c: Context) = p(c).edit().remove("s_sig").remove("s_idle").apply()

    fun crop(c: Context, b: Bitmap): Bitmap {
        val w = b.width
        val h = b.height
        val l = (getF(c, "rl", 0.4f) * w).toInt().coerceIn(0, w - 2)
        val t = (getF(c, "rt", 0.4f) * h).toInt().coerceIn(0, h - 2)
        val r = (getF(c, "rr", 0.6f) * w).toInt().coerceIn(l + 1, w)
        val bt = (getF(c, "rb", 0.6f) * h).toInt().coerceIn(t + 1, h)
        return Bitmap.createBitmap(b, l, t, r - l, bt - t)
    }

    fun sig(b: Bitmap): IntArray {
        val s = Bitmap.createScaledBitmap(b, 12, 12, true)
        val px = IntArray(144)
        s.getPixels(px, 0, 12, 0, 0, 12, 12)
        val out = IntArray(432)
        for (i in 0 until 144) {
            out[i * 3] = (px[i] shr 16) and 255
            out[i * 3 + 1] = (px[i] shr 8) and 255
            out[i * 3 + 2] = px[i] and 255
        }
        return out
    }

    fun dist(a: IntArray, b: IntArray): Float {
        var t = 0L
        for (i in a.indices) t += abs(a[i] - b[i])
        return t / (a.size * 255f)
    }
}

class TapService : AccessibilityService() {
    companion object {
        @Volatile var inst: TapService? = null
    }

    override fun onServiceConnected() { inst = this }
    override fun onUnbind(intent: Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun tap(x: Float, y: Float, ms: Long) {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceAtLeast(1)))
            .build()
        dispatchGesture(g, null, null)
    }
}

class MainActivity : Activity() {
    private var pendingKind = "sig"
    private lateinit var info: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 9)
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        val sv = ScrollView(this)
        sv.addView(root)
        setContentView(sv)

        fun tv(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, 16, 0, 4) }
        fun btn(t: String, a: () -> Unit) = Button(this).apply { text = t; setOnClickListener { a() } }
        fun seek(label: String, key: String, max: Int, def: Int, fmt: (Int) -> String) {
            val t = tv("")
            val s = SeekBar(this)
            s.max = max
            s.progress = Store.getI(this, key, def)
            t.text = label + fmt(s.progress)
            s.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) {
                    Store.putI(this@MainActivity, key, p)
                    t.text = label + fmt(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            root.addView(t)
            root.addView(s)
        }

        root.addView(tv("EggBot - 계란훔치기 자동 낚시 / 사냥").apply { textSize = 20f })
        info = tv("")
        root.addView(info)

        root.addView(btn("1) 접근성 켜기 (EggBot 선택 → 사용)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(btn("2) 다른 앱 위에 표시 허용") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(btn("3) 시작: 화면 캡처 허용(전체 화면) + 로블록스 열기") {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "먼저 2번을 허용하세요", Toast.LENGTH_LONG).show()
            } else {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                startActivityForResult(mpm.createScreenCaptureIntent(), 1)
            }
        })

        root.addView(tv("모드"))
        val rg = RadioGroup(this)
        rg.orientation = RadioGroup.HORIZONTAL
        rg.addView(RadioButton(this).apply { text = "자동 낚시"; id = 100 })
        rg.addView(RadioButton(this).apply { text = "자동 사냥(연타)"; id = 101 })
        rg.check(if (Store.getI(this, "mode", 0) == 0) 100 else 101)
        rg.setOnCheckedChangeListener { _, id -> Store.putI(this, "mode", if (id == 100) 0 else 1) }
        root.addView(rg)

        seek("감도(낮을수록 엄격): ", "thr", 28, 10) { "${(it + 2) / 100f}" }
        seek("던지기 누름(ms): ", "hold", 30, 5) { "${it * 100 + 500}" }
        seek("사냥 탭 간격(ms): ", "interval", 18, 3) { "${it * 50 + 100}" }

        root.addView(tv("사진으로 학습 (직접 찍은 스크린샷, 감시 영역 부분만 사용됨)"))
        root.addView(btn("신호 사진 추가 (찌가 움직일 때 등)") { pick("sig") })
        root.addView(btn("대기 사진 추가 (평소 화면)") { pick("idle") })
        root.addView(btn("학습 초기화") { Store.clear(this); refresh() })
        root.addView(btn("EggBot 종료") { stopService(Intent(this, CaptureService::class.java)) })
    }

    private fun pick(kind: String) {
        pendingKind = kind
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.type = "image/*"
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(i, 2)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        val acc = if (TapService.inst != null) "켜짐" else "꺼짐"
        info.text = "접근성: $acc | 신호 ${Store.samples(this, "sig").size}개 | 대기 ${Store.samples(this, "idle").size}개"
    }

    override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
        super.onActivityResult(rc, res, d)
        if (res != RESULT_OK || d == null) return
        if (rc == 1) {
            val i = Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", d)
            startForegroundService(i)
            val rb = packageManager.getLaunchIntentForPackage("com.roblox.client")
            if (rb != null) startActivity(rb)
            else Toast.makeText(this, "로블록스를 직접 여세요", Toast.LENGTH_LONG).show()
        } else if (rc == 2) {
            val uris = ArrayList<Uri>()
            d.clipData?.let { cd -> for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri) }
            d.data?.let { uris.add(it) }
            var n = 0
            for (u in uris) {
                try {
                    contentResolver.openInputStream(u)?.use { s ->
                        val bm = BitmapFactory.decodeStream(s)
                        if (bm != null) {
                            Store.addSample(this, pendingKind, Store.sig(Store.crop(this, bm)))
                            n++
                        }
                    }
                } catch (e: Exception) { }
            }
            Toast.makeText(this, "${n}장 학습됨", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }
}

class CaptureService : Service() {
    private lateinit var wm: WindowManager
    private var proj: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vd: VirtualDisplay? = null
    private var w = 0
    private var h = 0
    private var dpi = 0
    private var ht: HandlerThread? = null
    private var bg: Handler? = null
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var stage = 0
    private var t0 = 0L
    private var hits = 0
    private var last: Bitmap? = null
    private var sigS: List<IntArray> = emptyList()
    private var idleS: List<IntArray> = emptyList()
    private var panel: View? = null
    private var picker: View? = null
    private var runBtn: TextView? = null
    private var status: TextView? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    @Suppress("DEPRECATION")
    private fun tokenOf(i: Intent?): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i?.getParcelableExtra("data", Intent::class.java)
        else i?.getParcelableExtra<Intent>("data")

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        startFg()
        if (proj == null) {
            val data = tokenOf(i)
            if (data == null) { stopSelf(); return START_NOT_STICKY }
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = mpm.getMediaProjection(i?.getIntExtra("code", 0) ?: 0, data)
            proj = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { ui.post { stopSelf() } }
            }, ui)
            ht = HandlerThread("eggbot").also { it.start() }
            bg = Handler(ht!!.looper)
            setupDisplay()
            showPanel()
        }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("eb", "EggBot", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "eb")
            .setContentTitle("EggBot 실행 중")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    @Suppress("DEPRECATION")
    private fun metrics(): DisplayMetrics {
        val d = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(d)
        return d
    }

    private fun setupDisplay() {
        val m = metrics()
        w = m.widthPixels; h = m.heightPixels; dpi = m.densityDpi
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        vd = proj!!.createVirtualDisplay("eggbot", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null)
    }

    private fun ensureSize() {
        val m = metrics()
        if (m.widthPixels != w || m.heightPixels != h) {
            w = m.widthPixels; h = m.heightPixels
            reader?.close()
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            vd?.resize(w, h, dpi)
            vd?.surface = reader!!.surface
            last = null
        }
    }

    private fun grab(): Bitmap? {
        val img = try { reader?.acquireLatestImage() } catch (e: Exception) { null }
        if (img != null) {
            try {
                val pl = img.planes[0]
                val bmp = Bitmap.createBitmap(pl.rowStride / pl.pixelStride, img.height, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(pl.buffer)
                last = Bitmap.createBitmap(bmp, 0, 0, img.width, img.height)
            } finally { img.close() }
        }
        return last
    }

    private fun say(t: String) { ui.post { status?.text = t } }

    private fun reload() {
        sigS = Store.samples(this, "sig")
        idleS = Store.samples(this, "idle")
    }

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            var d = 200L
            try { d = step() } catch (e: Exception) { say("오류: ${e.message}") }
            if (running) bg?.postDelayed(this, d)
        }
    }

    private fun step(): Long {
        ensureSize()
        val svc = TapService.inst
        if (svc == null) { say("접근성을 켜세요"); return 1000 }
        val tx = Store.getF(this, "tx", 0.5f) * w
        val ty = Store.getF(this, "ty", 0.5f) * h
        if (Store.getI(this, "mode", 0) == 1) {
            say("사냥 중")
            svc.tap(tx, ty, 40)
            return Store.getI(this, "interval", 3) * 50L + 100
        }
        val thr = (Store.getI(this, "thr", 10) + 2) / 100f
        when (stage) {
            0 -> {
                val hold = Store.getI(this, "hold", 5) * 100L + 500
                say("던지는 중")
                svc.tap(tx, ty, hold)
                stage = 1; t0 = System.currentTimeMillis(); hits = 0
                return hold + 700
            }
            else -> {
                if (System.currentTimeMillis() - t0 > 40000) { stage = 0; return 200 }
                if (sigS.isEmpty()) { say("신호 학습 필요"); return 500 }
                val f = grab() ?: return 150
                val s = Store.sig(Store.crop(this, f))
                val ds = sigS.minOf { Store.dist(s, it) }
                val di = if (idleS.isEmpty()) 9f else idleS.minOf { Store.dist(s, it) }
                say("대기 중 (차이 ${"%.2f".format(ds)} / 기준 $thr)")
                if (ds < thr && ds < di) hits++ else hits = 0
                if (hits >= 2) {
                    say("입질! 당기기")
                    svc.tap(tx, ty, 60)
                    stage = 0
                    return 2500
                }
                return 120
            }
        }
    }

    private fun toggle() {
        running = !running
        runBtn?.text = if (running) "■ 정지" else "▶ 시작"
        bg?.removeCallbacks(loop)
        if (running) { reload(); stage = 0; bg?.post(loop) } else say("정지됨")
    }

    private fun learn(kind: String) {
        bg?.post {
            ensureSize()
            val f = grab()
            if (f == null) { say("화면을 못 읽음. 다시 시도"); return@post }
            Store.addSample(this, kind, Store.sig(Store.crop(this, f)))
            reload()
            say("학습됨: 신호 ${sigS.size} / 대기 ${idleS.size}")
        }
    }

    private fun btn(t: String, a: () -> Unit) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 13f
        setBackgroundColor(0xCC222222.toInt()); setPadding(24, 14, 24, 14)
        setOnClickListener { a() }
    }

    private fun showPanel() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        fun add(v: View) = box.addView(v, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 4 })
        status = TextView(this).apply {
            text = "준비됨"; setTextColor(Color.YELLOW); textSize = 11f
            setBackgroundColor(0xAA000000.toInt()); setPadding(12, 6, 12, 6)
        }
        add(status!!)
        runBtn = btn("▶ 시작") { toggle() }
        add(runBtn!!)
        add(btn("▭ 영역") { pick(true) })
        add(btn("◎ 탭") { pick(false) })
        add(btn("대기학습") { learn("idle") })
        add(btn("신호학습") { learn("sig") })
        add(btn("✕ 종료") { stopSelf() })
        val lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 0; lp.y = 120
        wm.addView(box, lp)
        panel = box
        reload()
    }

    private fun pick(region: Boolean) {
        if (picker != null) return
        if (running) toggle()
        val svc = this
        val m = metrics()
        val v = object : View(svc) {
            var x0 = 0f; var y0 = 0f; var x1 = 0f; var y1 = 0f; var drag = false
            val p = Paint().apply { color = Color.RED; strokeWidth = 5f; textSize = 44f }
            override fun onDraw(c: Canvas) {
                c.drawColor(0x55000000)
                p.style = Paint.Style.FILL
                c.drawText(if (region) "감시할 영역을 드래그하세요" else "누를 위치를 터치하세요", 60f, 90f, p)
                p.style = Paint.Style.STROKE
                if (drag && region) c.drawRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), p)
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; x1 = x0; y1 = y0; drag = true }
                    MotionEvent.ACTION_MOVE -> { x1 = e.rawX; y1 = e.rawY }
                    MotionEvent.ACTION_UP -> {
                        x1 = e.rawX; y1 = e.rawY
                        val fw = m.widthPixels.toFloat(); val fh = m.heightPixels.toFloat()
                        if (region) {
                            if (Math.abs(x1 - x0) < 30 || Math.abs(y1 - y0) < 30) say("너무 작아요. 다시 ▭")
                            else {
                                Store.putF(svc, "rl", minOf(x0, x1) / fw); Store.putF(svc, "rr", maxOf(x0, x1) / fw)
                                Store.putF(svc, "rt", minOf(y0, y1) / fh); Store.putF(svc, "rb", maxOf(y0, y1) / fh)
                                say("영역 저장됨 (기존 학습은 초기화 권장)")
                            }
                        } else {
                            Store.putF(svc, "tx", x1 / fw); Store.putF(svc, "ty", y1 / fh)
                            say("탭 위치 저장됨")
                        }
                        val me = this
                        ui.post { try { wm.removeView(me) } catch (ex: Exception) { }; picker = null }
                    }
                }
                invalidate()
                return true
            }
        }
        val lp = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        wm.addView(v, lp)
        picker = v
    }

    override fun onDestroy() {
        running = false
        bg?.removeCallbacksAndMessages(null)
        try { panel?.let { wm.removeView(it) } } catch (e: Exception) { }
        try { picker?.let { wm.removeView(it) } } catch (e: Exception) { }
        try { vd?.release() } catch (e: Exception) { }
        try { reader?.close() } catch (e: Exception) { }
        try { proj?.stop() } catch (e: Exception) { }
        ht?.quitSafely()
        super.onDestroy()
    }
}
