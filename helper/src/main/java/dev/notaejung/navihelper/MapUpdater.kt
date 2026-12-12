package dev.notaejung.navihelper

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.LocationManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 네이버 지도 그림(Static Map)을 받아 시계용으로 바꿔 보내는 곳.
 * - 키(Client ID·Secret)와 확대 단계는 폰 안에만 저장 (공개 저장소에 넣지 않음)
 * - 위치는 네이버지도가 길안내 중에 이미 받아 둔 최근 위치를 꺼내 씀 (GPS를 따로 켜지 않아 배터리 절약)
 * - 시계 화면 200×228에 맞춰 받고, 시계 64색으로 줄인 뒤 같은 색이 이어지는 부분을 묶어(RLE) 크기를 줄임
 */
object MapUpdater {
    const val W = 200            // 시계 화면 가로
    const val H = 228            // 시계 화면 세로
    private const val PREFS = "map"
    private const val MIN_GAP_MS = 12_000L     // 평소 지도 갱신 간격
    private const val TURN_GAP_MS = 4_000L     // 새 회전일 때 최소 간격
    private const val MOVE_M = 30f             // 이만큼 움직이면 간격이 덜 지나도 갱신

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var busy = false
    private var lastAt = 0L
    private var lastLoc: Location? = null

    @Volatile var lastStatus = ""              // 화면 표시용: 마지막 지도 결과
    @Volatile var lastPreview: Bitmap? = null  // 화면 표시용: 시계로 보낸 그림(64색)
    @Volatile var lastEncoded: ByteArray? = null  // 시계 앱이 다시 열릴 때 다시 보내려고 보관

    // ---- 설정 (폰 안에만 저장) ----
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun clientId(ctx: Context) = prefs(ctx).getString("id", "").orEmpty()
    fun clientSecret(ctx: Context) = prefs(ctx).getString("secret", "").orEmpty()
    const val LEVEL_MIN = 12     // 확대 단계 범위: 12(넓게) ~ 15(자세히)
    const val LEVEL_MAX = 15
    // 저장된 확대 단계 (범위 밖이면 가장 가까운 값으로 맞춤, 처음엔 14)
    fun level(ctx: Context) = prefs(ctx).getInt("level", 14).coerceIn(LEVEL_MIN, LEVEL_MAX)
    fun hasKey(ctx: Context) = clientId(ctx).isNotBlank() && clientSecret(ctx).isNotBlank()
    fun saveKey(ctx: Context, id: String, secret: String) =
        prefs(ctx).edit().putString("id", id.trim()).putString("secret", secret.trim()).apply()
    fun saveLevel(ctx: Context, lv: Int) = prefs(ctx).edit().putInt("level", lv).apply()

    // ---- 위치 ----

    fun hasLocationPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundLocation(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    // 폰이 가진 최근 위치 중 가장 새 것 (GPS·네트워크·통합 위치 중)
    @SuppressLint("MissingPermission")
    fun freshestLocation(ctx: Context): Location? {
        if (!hasLocationPermission(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        return lm.allProviders.mapNotNull { p ->
            try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
        }.maxByOrNull { it.time }
    }

    // ---- 갱신 판단 ----

    /**
     * 안내가 들어올 때마다 불림. 시간·거리 조건이 맞으면 새 지도를 받아 시계로 보냄.
     * newTurn: 새 회전 안내면 더 빨리 갱신
     */
    fun onGuide(ctx: Context, newTurn: Boolean) {
        if (busy || !hasKey(ctx)) return
        val loc = freshestLocation(ctx) ?: run { lastStatus = "위치를 못 얻음 (위치 권한 확인)"; return }
        val now = System.currentTimeMillis()
        val since = now - lastAt
        val moved = lastLoc?.distanceTo(loc) ?: Float.MAX_VALUE
        val due = since >= MIN_GAP_MS || (newTurn && since >= TURN_GAP_MS) || (moved >= MOVE_M && since >= TURN_GAP_MS)
        if (!due) return
        update(ctx, loc, sendToWatch = true)
    }

    // 지도 하나 받아서 바꾸고 (sendToWatch면) 시계로 보냄. 결과는 lastStatus 에
    fun update(ctx: Context, loc: Location?, sendToWatch: Boolean) {
        if (busy) return
        val l = loc ?: freshestLocation(ctx)
        if (l == null) { lastStatus = "위치를 못 얻음 (위치 권한·위치 켜짐 확인)"; NaviStore.changed(); return }
        busy = true
        lastAt = System.currentTimeMillis()
        lastLoc = l
        scope.launch {
            try {
                val png = fetch(ctx, l.longitude, l.latitude)
                val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
                    ?: throw IllegalStateException("그림을 읽을 수 없음")
                val px = toPebble64(bmp)
                val enc = rleEncode(px)
                lastPreview = previewOf(px)
                lastEncoded = enc
                lastStatus = "지도 받음 (${png.size / 1024}KB → 시계용 ${enc.size / 1024}KB, 위치 오차 약 ${l.accuracy.toInt()}m)"
                Log.i(NaviStore.TAG, "MAP ok png=${png.size} enc=${enc.size}")
                if (sendToWatch) WatchBridge.sendImage(ctx, enc)
            } catch (e: Exception) {
                lastStatus = "지도 실패: ${e.message ?: e.javaClass.simpleName}"
                Log.i(NaviStore.TAG, "MAP fail $e")
            } finally {
                busy = false
                NaviStore.changed()
            }
        }
    }

    // ---- 네이버 Static Map 받기 ----

    /**
     * 확대 단계 level(12~15), 해상도 2배(scale=2)로 100×114 를 요청 → 실제 그림은 200×228.
     * 같은 넓이를 글자 크게 받으려고 2배 해상도를 씀. png8(8비트)로 받아 크기를 줄임.
     */
    private fun fetch(ctx: Context, lng: Double, lat: Double): ByteArray {
        val url = URL(
            "https://maps.apigw.ntruss.com/map-static/v2/raster" +
                "?w=${W / 2}&h=${H / 2}&scale=2&format=png8&lang=ko" +
                "&center=$lng,$lat&level=${level(ctx)}"
        )
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.setRequestProperty("x-ncp-apigw-api-key-id", clientId(ctx))
        c.setRequestProperty("x-ncp-apigw-api-key", clientSecret(ctx))
        try {
            val code = c.responseCode
            if (code != 200) {
                val err = try { c.errorStream?.readBytes()?.toString(Charsets.UTF_8) } catch (_: Exception) { null }
                throw IllegalStateException("HTTP $code ${err.orEmpty().take(160)}")
            }
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    // ---- 시계용으로 바꾸기 ----

    /**
     * 그림을 200×228 시계 64색 바이트로 바꿈.
     * 시계 8비트 색 = 0b11RRGGBB (앞 2비트는 불투명), 각 색을 4단계(0·85·170·255) 중 가까운 것으로.
     */
    fun toPebble64(src: Bitmap): ByteArray {
        val bmp = if (src.width == W && src.height == H) src else Bitmap.createScaledBitmap(src, W, H, true)
        val pixels = IntArray(W * H)
        bmp.getPixels(pixels, 0, W, 0, 0, W, H)
        val out = ByteArray(W * H)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (((p shr 16) and 0xFF) + 42) / 85
            val g = (((p shr 8) and 0xFF) + 42) / 85
            val b = ((p and 0xFF) + 42) / 85
            out[i] = (0xC0 or (r shl 4) or (g shl 2) or b).toByte()
        }
        return out
    }

    /**
     * 같은 색이 이어지는 부분을 (개수 1~255, 색) 두 바이트로 묶음.
     * 항상 짝수 길이 → 시계로 나눠 보낼 때 짝이 갈라지지 않음.
     */
    fun rleEncode(px: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(px.size / 3)
        var i = 0
        while (i < px.size) {
            val v = px[i]
            var n = 1
            while (i + n < px.size && px[i + n] == v && n < 255) n++
            out.write(n); out.write(v.toInt() and 0xFF)
            i += n
        }
        return out.toByteArray()
    }

    // 묶은 것 풀기 (자동 시험에서 되돌려 보기용, 시계 main.c 의 풀기와 같은 규칙)
    fun rleDecode(enc: ByteArray): ByteArray {
        val out = ByteArray(W * H)
        var pos = 0
        var i = 0
        while (i + 1 < enc.size && pos < out.size) {
            val n = enc[i].toInt() and 0xFF
            val v = enc[i + 1]
            for (k in 0 until n) if (pos < out.size) out[pos++] = v
            i += 2
        }
        return out
    }

    // 시계 64색 바이트 → 폰 화면에 보여 줄 그림
    fun previewOf(px: ByteArray): Bitmap {
        val colors = IntArray(px.size) { i ->
            val v = px[i].toInt()
            val r = ((v shr 4) and 3) * 85
            val g = ((v shr 2) and 3) * 85
            val b = (v and 3) * 85
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(colors, W, H, Bitmap.Config.ARGB_8888)
    }
}
