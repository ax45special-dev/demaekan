package com.example.offerjudge

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class CaptureService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val PREFS = "offer"
        const val KEY_LAST_OFFER = "last_offer_text"
        private const val CHANNEL = "capture"
        private const val INTERVAL_MS = 1000L

        // 判定基準・終了時刻などはメイン画面で設定（JudgeSettings）
        private const val PENDING_MS = 60_000L // オファーが消えてから「受けた」をタップできる時間
        private const val DEBUG = false        // trueにすると読み取った文字も表示
        private const val ROAD_FACTOR = 1.3    // 直線距離 → 道のりの概算倍率
        private const val HANDOFF_MIN = 5      // 推定時：受け取り・受け渡しにかかる分
        private const val MAX_GEO_M = 20_000f  // 現在地からこれ以上離れた住所検索結果は読み間違いとみなす
    }

    private val main = Handler(Looper.getMainLooper())
    private val recognizer =
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlay: TextView? = null
    private var busy = false
    private var speaker: Speaker? = null
    private val deduper = SpeechDeduper()
    private val settings by lazy { JudgeSettings(this) }

    // 現在地
    private var here: Location? = null
    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) { here = location }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    // 表示中のオファー（ちらつき防止のため、一度読めた値を保持する）
    private var offerKey: String? = null
    private var deliveryAt: Int? = null // お届け時刻（0時からの分）
    private var pickupAt: Int? = null   // 受取時刻（0時からの分）
    private var missFrames = 0

    // 記録：表示中のオファーと、消えた直後のオファー（タップで「受けた」にできる）
    private var current: OfferRecord? = null
    private var pending: OfferRecord? = null
    private var pendingAt = 0L
    private var line1 = ""
    private var line2 = ""

    // 住所 → 緯度経度（null = 見つからない）
    private val geoCache = HashMap<String, Location?>()
    private val geoPending = HashSet<String>()
    private val geoThread = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null || projection != null) return START_NOT_STICKY

        settings.markWorkStart()
        speaker = Speaker(this)
        showOverlay()
        startLocation()

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data).also {
            it.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, main)
        }
        startCapture()
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "画面読み取り", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("案件判断 実行中")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (hasLocationPermission()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            startForeground(1, n, type)
        } else {
            startForeground(1, n)
        }
    }

    private fun showOverlay() {
        val tv = TextView(this).apply {
            text = "待機中…"
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(200, 0, 0, 0))
            setPadding(16, 6, 16, 6)
            maxLines = 2
            maxWidth = (resources.displayMetrics.widthPixels * 0.95).toInt()
            setOnClickListener { toggleAccepted() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // タップで「受けた」を記録する（オーバーレイの外のタッチは下のアプリに届く）
            // 端末のスクショにも写るよう FLAG_SECURE は付けない。
            // 自分の文字をOCRが読まないよう、キャプチャ画像のこの部分は黒く塗ってから読む（maskOverlay）
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 0
        }
        getSystemService(WindowManager::class.java).addView(tv, params)
        overlay = tv
    }

    private fun startCapture() {
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection?.createVirtualDisplay(
            "offer-capture", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, null
        )
        main.postDelayed(loop, INTERVAL_MS)
    }

    private val loop = object : Runnable {
        override fun run() {
            if (pending != null && System.currentTimeMillis() - pendingAt > PENDING_MS) {
                flushPending()
                if (current == null) showWaiting()
            }
            captureOnce()
            main.postDelayed(this, INTERVAL_MS)
        }
    }

    private fun captureOnce() {
        if (busy) return
        val image = imageReader?.acquireLatestImage() ?: return // 画面に変化がなければスキップ
        val bmp: Bitmap
        try {
            val plane = image.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * image.width
            val padded = Bitmap.createBitmap(
                image.width + rowPadding / plane.pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            padded.copyPixelsFromBuffer(plane.buffer)
            maskOverlay(padded, image.width, image.height)
            bmp = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        } finally {
            image.close()
        }

        if (isMostlyBlack(bmp)) {
            overlay?.text = "⚫ 画面が真っ黒です\n（このアプリはキャプチャ禁止の可能性）"
            return
        }

        busy = true
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { showResult(it) }
            .addOnFailureListener { overlay?.text = "OCRエラー: ${it.message}" }
            .addOnCompleteListener { busy = false }
    }

    private val maskPaint = Paint().apply { color = Color.BLACK }

    // キャプチャ画像のうち、オーバーレイが表示されている部分を黒く塗る
    private fun maskOverlay(bmp: Bitmap, w: Int, h: Int) {
        val tv = overlay ?: return
        if (tv.width == 0 || tv.height == 0) return
        val loc = IntArray(2)
        tv.getLocationOnScreen(loc)
        val real = realScreenSize()
        if (real.x <= 0 || real.y <= 0) return
        // 画面全体が縦横比を保ったまま縮小されてキャプチャされる前提で座標を合わせる
        val s = minOf(w.toFloat() / real.x, h.toFloat() / real.y)
        val ox = (w - real.x * s) / 2
        val oy = (h - real.y * s) / 2
        val m = 24 // 表示が少し大きくなっても隠れるように余白をとる
        Canvas(bmp).drawRect(
            ox + (loc[0] - m) * s, oy + (loc[1] - m) * s,
            ox + (loc[0] + tv.width + m) * s, oy + (loc[1] + tv.height + m) * s,
            maskPaint
        )
    }

    private fun realScreenSize(): Point {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            Point().also {
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealSize(it)
            }
        }
    }

    private fun isMostlyBlack(bmp: Bitmap): Boolean {
        var dark = 0
        var total = 0
        val stepX = maxOf(1, bmp.width / 20)
        val stepY = maxOf(1, bmp.height / 20)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val p = bmp.getPixel(x, y)
                if (Color.red(p) + Color.green(p) + Color.blue(p) < 30) dark++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && dark.toDouble() / total > 0.95
    }

    private fun showResult(result: Text) {
        val tv = overlay ?: return
        val text = result.text
        val flat = text.replace('\n', ' ')

        // オファー画面かどうか
        val isOffer = flat.contains("自動拒否") || flat.contains("シングル") || flat.contains("ダブル")
        if (!isOffer) {
            // 一瞬読めなかっただけなら表示を保つ
            if (offerKey != null && ++missFrames < 3) return
            if (offerKey != null) endOffer()
            offerKey = null
            deliveryAt = null
            pickupAt = null
            showWaiting(if (DEBUG) flat.take(80) else null)
            return
        }
        missFrames = 0
        // 最後に読んだオファー画面の文字を保存（メイン画面の「共有」ボタンで送れる）
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_OFFER, text).apply()

        // 「506円 / 1.5km」を読む
        val m = Regex("""([0-9][0-9,]*)\s*円\s*[/／]?\s*([0-9]+(?:\.[0-9]+)?)\s*(?:km|KM|Km|ｋｍ)""").find(flat)
        if (m == null) {
            if (offerKey != null) return // 前の表示を保つ
            tv.setBackgroundColor(Color.argb(220, 90, 90, 90))
            tv.text = "オファー検出：金額・距離が読めません"
            return
        }
        val yen = m.groupValues[1].replace(",", "").toIntOrNull() ?: 0
        val km = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val key = "$yen/$km"
        if (key != offerKey) {
            endOffer()
            offerKey = key
            deliveryAt = null
            pickupAt = null
            // 一瞬の読み間違いで別オファー扱いになったときは、元の記録を続けて使う
            val p = pending
            current = if (p != null && p.yen == yen && p.km == km &&
                System.currentTimeMillis() - pendingAt < 10_000L
            ) {
                pending = null
                p
            } else {
                OfferRecord(System.currentTimeMillis(), yen, km)
            }
        }
        val rec = current ?: return
        rec.frames++
        if (deliveryAt == null) deliveryAt = deliveryTime(result)
        val readMinutes = deliveryAt?.let { minutesUntil(it) }?.takeIf { it in 1..180 }

        // お店・お届け先
        val lines = ocrLines(result)
        val storeLine = findStoreAddress(lines)
        val storeAddr = storeLine?.text
        val destAddr = findDestAddress(lines, storeLine)
        val storeName = storeLine?.let { findStoreName(lines, it) }

        // 回送（現在地 → お店）と戻り（お届け先 → 待機場所）
        val storeLoc = storeAddr?.let { geocode(it) }
        val deadKm = here?.let { h -> storeLoc?.let { roadKm(h, it) } }
        val baseLoc = settings.base?.let { (lat, lng) -> Location("base").apply { latitude = lat; longitude = lng } }
        val returnKm = baseLoc?.let { b -> destAddr?.let { geocode(it) }?.let { roadKm(it, b) } }
        val returnMin = returnKm?.let { (it / settings.speedKmh * 60).toInt() }

        // お届け時刻が画面で隠れて読めないときは、受取時刻・回送距離・配達距離から推定する
        val speed = settings.speedKmh.toDouble()
        val estimated = readMinutes == null && (pickupAt != null || deadKm != null)
        val minutes = readMinutes ?: if (estimated) {
            val toStore = maxOf(
                pickupAt?.let { minutesUntil(it) } ?: 0,
                deadKm?.let { (it / speed * 60).toInt() } ?: 0
            )
            toStore + (km / speed * 60).toInt() + HANDOFF_MIN
        } else null
        val perHour = minutes?.let { yen * 60 / it }
        val realPerHour = if (minutes != null && returnMin != null) yen * 60 / (minutes + returnMin) else null

        // 判定（時間帯で基準を切り替え、終了時刻を超えるなら警告）
        val now = JudgeSettings.nowMinute()
        val (good, ok) = settings.thresholds(now)
        val rate = realPerHour ?: perHour
        val end = settings.endMinute
        val overEnd = end != null && minutes != null &&
            minutesUntil(end).let { toEnd -> toEnd < 0 || minutes > toEnd } // マイナス = 終了時刻を過ぎている
        // 回送込みの1kmあたりの金額が下限未満なら一段階下げる（回送が不明なら配達距離だけで計算）
        val totalKm = (deadKm ?: 0.0) + km
        val perKmTotal = if (totalKm > 0) (yen / totalKm).toInt() else null
        val verdict = Judge.verdict(rate, good, ok, perKmTotal, settings.minPerKm, overEnd)
        val kmLow = (verdict == Verdict.OK || verdict == Verdict.SKIP) && Judge.isKmLow(perKmTotal, settings.minPerKm)
        val (label, color) = when (verdict) {
            Verdict.OVER_END -> "⚠${JudgeSettings.hm(end!!)}超え" to Color.argb(230, 200, 80, 0)
            Verdict.UNKNOWN -> "⚪時間不明" to Color.argb(220, 90, 90, 90)
            Verdict.GOOD -> "🟢受ける" to Color.argb(230, 20, 140, 60)
            Verdict.OK -> "🟡微妙" to Color.argb(230, 190, 140, 0)
            Verdict.SKIP -> "🔴見送り" to Color.argb(230, 190, 30, 30)
        }

        rec.minutes = minutes
        rec.perHour = perHour
        rec.realPerHour = realPerHour
        rec.deadKm = deadKm
        rec.returnKm = returnKm
        rec.storeAddr = storeAddr.orEmpty()
        rec.storeName = storeName.orEmpty()
        rec.destAddr = destAddr.orEmpty()
        rec.label = if (estimated) "$label(推定)" else label

        val town = storeAddr?.substringAfter("市", "")?.take(4).orEmpty()
        line1 = buildString {
            append(label)
            if (realPerHour != null) append(" 実質${realPerHour}")
            if (perHour != null) append(" 時給${perHour}")
            if (estimated) append(" 推定")
            if (kmLow) append(" ↓円/km")
            if (settings.isPeak(now)) append(" ピーク")
            if (town.isNotEmpty()) append(" ").append(town)
        }
        line2 = buildString {
            append("${yen}円/${km}km")
            if (minutes != null) append(if (estimated) " 約${minutes}分" else " ${minutes}分")
            append(" 回送").append(kmText(deadKm, storeAddr))
            if (baseLoc != null) append(" 戻り").append(kmText(returnKm, destAddr))
            if (deadKm != null) {
                append(" ").append(((yen / (deadKm + km)).toInt())).append("円/km")
            }
        }
        tv.setBackgroundColor(color)
        renderOffer()

        // 読み上げ：住所検索の結果がそろうか、オファーが出て2.5秒たったら、1つの案件につき1回だけ
        val settled = (storeAddr == null || !geoPending.contains(storeAddr)) &&
            (baseLoc == null || destAddr == null || !geoPending.contains(destAddr))
        if (settings.voiceOn && rec.frames >= 2 &&
            (settled || System.currentTimeMillis() - rec.time >= 2500L) &&
            deduper.shouldSpeak("${rec.time}/$yen/$km")
        ) {
            speaker?.speak(
                Speech.text(settings.tone, verdict, rate, yen, km),
                if (settings.useRecordedVoice) Clips.list(settings.tone, verdict, rate, yen, km) else null
            )
        }
    }

    private fun renderOffer() {
        val rec = current ?: return
        overlay?.text = (if (rec.accepted) "✅" else "") + line1 + "\n" + line2
    }

    private fun showWaiting(debug: String? = null) {
        val tv = overlay ?: return
        val p = pending
        tv.setBackgroundColor(Color.argb(150, 0, 0, 0))
        tv.text = when {
            p == null -> "待機中"
            p.accepted -> "✅ 直前の${p.yen}円を「受けた」で記録（タップで取消）"
            else -> "待機中｜受けたらタップ（直前の${p.yen}円）"
        } + if (debug != null) "\n$debug" else ""
    }

    private fun toggleAccepted() {
        val c = current
        if (c != null) {
            c.accepted = !c.accepted
            renderOffer()
            return
        }
        val p = pending ?: return
        p.accepted = !p.accepted
        showWaiting()
    }

    // オファーが画面から消えたら、しばらく「受けた」をタップできるように保留してから記録する
    private fun endOffer() {
        val c = current ?: return
        current = null
        if (c.frames < 2) return // 1回だけの読み間違いは記録しない
        flushPending()
        pending = c
        pendingAt = System.currentTimeMillis()
    }

    private fun flushPending() {
        val p = pending ?: return
        pending = null
        try {
            OfferLog.append(this, p)
        } catch (e: Exception) {
        }
    }

    private fun kmText(km: Double?, addr: String?) = when {
        km != null -> String.format(Locale.JAPAN, "%.1f", km)
        addr != null && geoPending.contains(addr) -> "…"
        else -> "-"
    }

    private fun roadKm(a: Location, b: Location) = a.distanceTo(b) / 1000.0 * ROAD_FACTOR

    private fun hasLocationPermission() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startLocation() {
        if (!hasLocationPermission()) return
        val lm = getSystemService(LocationManager::class.java)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (!lm.isProviderEnabled(p)) continue
                lm.getLastKnownLocation(p)?.let { last ->
                    val cur = here
                    if (cur == null || last.time > cur.time) here = last
                }
                lm.requestLocationUpdates(p, 5000L, 10f, locListener, Looper.getMainLooper())
            } catch (e: SecurityException) {
            } catch (e: IllegalArgumentException) {
            }
        }
    }

    private class OcrLine(val text: String, val x: Int, val y: Int)

    private fun ocrLines(result: Text) = result.textBlocks.flatMap { it.lines }.map {
        OcrLine(it.text.replace(" ", "").replace("　", ""), it.boundingBox?.centerX() ?: 0, it.boundingBox?.centerY() ?: 0)
    }

    private val addressRe = Regex("""\S{1,5}[市区郡]\S*[0-9０-９]""")
    private val prefRe = Regex("""[都道府県]\S*[市区郡]""")

    // お店の住所：都道府県から書かれている方（お届け先は市から始まる）。なければ「受取」に近い方
    private fun findStoreAddress(lines: List<OcrLine>): OcrLine? {
        val addrs = lines.filter { addressRe.containsMatchIn(it.text) }
        if (addrs.isEmpty()) return null
        addrs.firstOrNull { prefRe.containsMatchIn(it.text) }?.let { return it }
        val pickup = lines.firstOrNull { it.text.contains("受取") } ?: return addrs.minByOrNull { it.y }
        return addrs.minByOrNull { abs(it.y - pickup.y) }
    }

    // お届け先の住所：お店以外の住所
    private fun findDestAddress(lines: List<OcrLine>, store: OcrLine?): String? =
        lines.firstOrNull { it !== store && addressRe.containsMatchIn(it.text) && !prefRe.containsMatchIn(it.text) }?.text

    // 店名：お店の住所のすぐ上にある「〜店」の行
    private fun findStoreName(lines: List<OcrLine>, store: OcrLine): String? =
        lines.filter { it.y < store.y && it.text.endsWith("店") && !addressRe.containsMatchIn(it.text) }
            .maxByOrNull { it.y }?.text

    private fun geocode(addr: String): Location? {
        if (geoCache.containsKey(addr)) return geoCache[addr]
        if (geoPending.add(addr)) {
            geoThread.execute {
                try {
                    @Suppress("DEPRECATION")
                    val a = Geocoder(this, Locale.JAPAN).getFromLocationName(addr, 1)?.firstOrNull()
                    val loc = a?.let { Location("geo").apply { latitude = it.latitude; longitude = it.longitude } }
                    main.post {
                        // 読み間違いで遠くの別の場所になったものは使わない
                        val cur = here
                        geoCache[addr] = if (loc != null && cur != null && cur.distanceTo(loc) > MAX_GEO_M) null else loc
                        geoPending.remove(addr)
                    }
                } catch (e: Exception) {
                    main.post { geoPending.remove(addr) } // 通信エラーなどは次回やり直す
                }
            }
        }
        return null
    }

    private val timeRe = Regex("""(?<![0-9])([0-2]?[0-9]):([0-5][0-9])""")

    // 今から時刻 t までの分数（過ぎた時刻はマイナス。-720〜719 の範囲）
    private fun minutesUntil(t: Int) = ((t - JudgeSettings.nowMinute() + 720) % 1440 + 1440) % 1440 - 720

    // 地図上の「お届け」の近くにある時刻 = お届け予定（0時からの分）。
    // 見つからなければ、2時間以内で一番遅い時刻を使う
    private fun deliveryTime(result: Text): Int? {
        val lines = result.textBlocks.flatMap { it.lines }
        val allTimes = lines.flatMap { line ->
            val box = line.boundingBox
            timeRe.findAll(line.text).mapNotNull { mm ->
                val h = mm.groupValues[1].toInt()
                val mi = mm.groupValues[2].toInt()
                if (h > 23) null else Triple(h * 60 + mi, box?.centerX() ?: 0, box?.centerY() ?: 0)
            }.toList()
        }
        val times = allTimes.filter { minutesUntil(it.first) in 1..120 } // ステータスバーの時計などは除外
        fun nearest(list: List<Triple<Int, Int, Int>>, box: android.graphics.Rect) = list.minByOrNull {
            val dx = (it.second - box.centerX()).toDouble()
            val dy = (it.third - box.centerY()).toDouble()
            dx * dx + dy * dy
        }
        // 「受取」の時刻より後のものだけをお届け候補にする（受取時刻を誤って使わないように）
        // 受取時刻はもう過ぎていることもある（その場合はマイナスになる）
        val pickup = lines.firstOrNull { it.text.contains("受取") }?.boundingBox?.let { nearest(allTimes, it) }
        if (pickup != null && minutesUntil(pickup.first) in -60..120) pickupAt = pickup.first
        val cands = if (pickup == null) times
            else times.filter { minutesUntil(it.first) > minutesUntil(pickup.first) }
        if (cands.isEmpty()) return null
        val label = lines.firstOrNull { it.text.contains("お届け") }?.boundingBox
        if (label != null) return nearest(cands, label)?.first
        return cands.maxByOrNull { minutesUntil(it.first) }?.first
    }

    override fun onDestroy() {
        main.removeCallbacks(loop)
        endOffer()
        flushPending()
        getSystemService(LocationManager::class.java).removeUpdates(locListener)
        geoThread.shutdown()
        virtualDisplay?.release()
        imageReader?.close()
        val p = projection
        projection = null
        p?.stop()
        overlay?.let { getSystemService(WindowManager::class.java).removeView(it) }
        overlay = null
        recognizer.close()
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }
}
