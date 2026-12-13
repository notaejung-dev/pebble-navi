package dev.notaejung.navihelper

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 길안내가 아닐 때 시계에서 지도를 둘러보는 기능 (GMap과 같은 사용법).
 * - 내 위치 지도, 확대·축소
 * - 장소 검색(네이버 지역 검색) → 결과 목록 → 고른 장소를 지도에 핀으로
 * - 길찾기: 폰에서 네이버지도 도보 길찾기(내 위치 → 고른 장소)를 열어 줌.
 *   폰에서 '안내 시작'을 누르면 그다음은 기존 길안내(알림 읽기) 그대로.
 */
object Browse {
    // 시계 → 폰 명령 번호 (watch/src/c/main.c 의 CMD_ 와 같음)
    const val CMD_MY_LOCATION = 3
    const val CMD_ZOOM_IN = 4
    const val CMD_ZOOM_OUT = 5
    const val CMD_SEARCH = 6
    const val CMD_PICK = 7
    const val CMD_ROUTE = 8
    const val CMD_CLEAR = 9

    /** 검색으로 찾은 장소 하나 */
    data class Place(val name: String, val addr: String, val lat: Double, val lng: Double, var distM: Float = -1f)

    @Volatile var me: Location? = null              // 마지막으로 얻은 내 위치
    @Volatile var results: List<Place> = emptyList() // 마지막 검색 결과
    @Volatile var selected: Place? = null           // 고른 장소 (지도 핀·길찾기 목적지)
    @Volatile var centerOnPlace = false             // 지도 가운데가 고른 장소인지 (아니면 내 위치)
    @Volatile var lastSearchStatus = ""             // 폰 화면 표시용

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private const val NAVER_MAP = "com.nhn.android.nmap"

    // ---- 시계 명령 처리 ----
    fun onCommand(ctx: Context, cmd: Int, query: String?, index: Int?) {
        Log.i(NaviStore.TAG, "BROWSE cmd=$cmd q=$query i=$index")
        when (cmd) {
            CMD_MY_LOCATION -> { centerOnPlace = false; showMap(ctx, freshLocation = true) }
            CMD_ZOOM_IN, CMD_ZOOM_OUT -> {
                val lv = MapUpdater.zoomBy(ctx, if (cmd == CMD_ZOOM_IN) 1 else -1)
                WatchBridge.sendToast(ctx, "확대 $lv")
                showMap(ctx, freshLocation = false)
            }
            CMD_SEARCH -> search(ctx, query.orEmpty())
            CMD_PICK -> {
                val p = results.getOrNull(index ?: -1) ?: return
                selected = p
                centerOnPlace = true
                showMap(ctx, freshLocation = false)
            }
            CMD_ROUTE -> openWalkRoute(ctx)
            CMD_CLEAR -> {
                selected = null
                centerOnPlace = false
                WatchBridge.sendToast(ctx, "선택을 지웠어요")
                showMap(ctx, freshLocation = false)
            }
        }
        NaviStore.changed()
    }

    /**
     * 지금 보기에 맞는 지도를 받아 시계로 보냄.
     * - 길안내 중: 내 위치 가운데 (목적지 핀 포함)
     * - 장소를 골라 둔 보기: 그 장소 가운데
     * - 그 밖: 내 위치 가운데
     * 길안내 중이 아니면 위쪽 막대에 보일 글(제목·보조)도 함께 보냄.
     */
    fun showMap(ctx: Context, freshLocation: Boolean) {
        val place = selected
        if (!NaviStore.active) sendBrowseStrip(ctx)
        if (!NaviStore.active && centerOnPlace && place != null) {
            MapUpdater.render(ctx, place.lat, place.lng, meAtCenter = false, sendToWatch = true)
            return
        }
        withLocation(ctx, fresh = freshLocation) { loc ->
            if (loc == null) { WatchBridge.sendToast(ctx, "위치를 못 찾았어요"); return@withLocation }
            MapUpdater.render(ctx, loc.latitude, loc.longitude, meAtCenter = true, sendToWatch = true)
        }
    }

    // 둘러보기 위쪽 막대 글: 고른 장소가 있으면 그 이름·거리, 없으면 "내 위치"
    fun sendBrowseStrip(ctx: Context) {
        val p = selected
        val lv = MapUpdater.level(ctx)
        if (p != null && centerOnPlace) {
            val d = me?.let { distanceText(it, p) }
            WatchBridge.sendBrowse(ctx, p.name, listOfNotNull(d, "확대 $lv").joinToString(" · "))
        } else {
            WatchBridge.sendBrowse(ctx, "내 위치", if (p != null) "확대 $lv · 핀: ${p.name}" else "확대 $lv")
        }
    }

    // ---- 위치 ----

    /**
     * 내 위치 얻기. 최근(1분 안) 위치가 있으면 그것, 아니면 새로 한 번 받아 봄(최대 10초).
     * 안드로이드 11 이상에서만 '새로 받기'를 쓰고, 그 아래는 최근 위치만.
     */
    @SuppressLint("MissingPermission")
    fun withLocation(ctx: Context, fresh: Boolean, cb: (Location?) -> Unit) {
        val last = MapUpdater.freshestLocation(ctx)
        val recent = last != null && System.currentTimeMillis() - last.time < 60_000
        if (!fresh && last != null || recent || !MapUpdater.hasLocationPermission(ctx) || Build.VERSION.SDK_INT < 30) {
            if (last != null) me = last
            cb(last); return
        }
        val lm = ctx.getSystemService(LocationManager::class.java)
        if (lm == null) { cb(last); return }
        var done = false
        val fallback = Runnable { if (!done) { done = true; cb(last) } }
        main.post {
            main.postDelayed(fallback, 10_000)
            try {
                val provider = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER
                               else LocationManager.NETWORK_PROVIDER
                lm.getCurrentLocation(provider, null, ctx.mainExecutor) { loc ->
                    if (!done) {
                        done = true
                        main.removeCallbacks(fallback)
                        if (loc != null) me = loc
                        cb(loc ?: last)
                    }
                }
            } catch (e: Exception) {
                Log.i(NaviStore.TAG, "location fail $e")
                main.removeCallbacks(fallback); fallback.run()
            }
        }
    }

    fun distanceText(from: Location, p: Place): String {
        val r = FloatArray(1)
        Location.distanceBetween(from.latitude, from.longitude, p.lat, p.lng, r)
        p.distM = r[0]
        return if (r[0] >= 1000) String.format(java.util.Locale.US, "%.1fkm", r[0] / 1000) else "${r[0].toInt()}m"
    }

    // ---- 장소 검색 ----

    /**
     * 네이버 지역 검색 (한 번에 최대 5개).
     * 1) 검색용 키(developers.naver.com)를 넣었으면 openapi.naver.com
     * 2) 아니면 지도 키(네이버 클라우드)로 NAVER API HUB 지역 검색
     * 결과가 멀리 있는 곳만 나오지 않게, 내 동네 이름(시·구)을 붙인 검색도 한 번 더 해서 합친 뒤 가까운 순으로 정렬.
     */
    fun search(ctx: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        WatchBridge.sendToast(ctx, "'$q' 검색 중…")
        lastSearchStatus = "'$q' 검색 중…"
        NaviStore.changed()
        withLocation(ctx, fresh = false) { loc ->
            scope.launch {
                try {
                    val found = LinkedHashMap<String, Place>()
                    for (p in localSearch(ctx, q)) found[p.name + p.addr] = p
                    // 내 동네 이름을 붙여서 한 번 더 (동네 이름을 못 얻으면 생략)
                    val area = loc?.let { regionName(ctx, it) }
                    if (!area.isNullOrEmpty() && !q.contains(area)) {
                        try { for (p in localSearch(ctx, "$area $q")) found.putIfAbsent(p.name + p.addr, p) }
                        catch (e: Exception) { Log.i(NaviStore.TAG, "area search fail $e") }
                    }
                    val list = found.values.toList()
                    if (loc != null) list.forEach { distanceText(loc, it) }
                    results = list.sortedBy { if (it.distM < 0) Float.MAX_VALUE else it.distM }.take(8)
                    lastSearchStatus = "'$q' 결과 ${results.size}개" + (if (area != null) " (동네: $area)" else "")
                    Log.i(NaviStore.TAG, "SEARCH ok n=${results.size} area=$area")
                    WatchBridge.sendResults(ctx, results.map { p ->
                        p.name to listOf(if (p.distM >= 0) fmtDist(p.distM) else null, p.addr).filterNotNull().joinToString(" · ")
                    })
                } catch (e: Exception) {
                    lastSearchStatus = "검색 실패: ${e.message}"
                    Log.i(NaviStore.TAG, "SEARCH fail $e")
                    WatchBridge.sendToast(ctx, "검색 실패: ${e.message ?: ""}".take(60))
                } finally {
                    NaviStore.changed()
                }
            }
        }
    }

    private fun fmtDist(m: Float) = if (m >= 1000) String.format(java.util.Locale.US, "%.1fkm", m / 1000) else "${m.toInt()}m"

    // 검색 한 번.
    // 검색 칸에 키가 있으면: ① NAVER API HUB(2026-07-31 이후 새 검색 키는 여기서만 발급) → 거절(401·403)되면
    // ② 예전 네이버 개발자센터 주소(기존 키는 2027-06-30까지 동작). 검색 칸이 비었으면 지도 키로 API HUB 시도.
    private fun localSearch(ctx: Context, q: String): List<Place> {
        val enc = URLEncoder.encode(q, "UTF-8")
        val hubUrl = "https://naverapihub.apigw.ntruss.com/search/v1/local?query=$enc&display=5&start=1&sort=random&format=json"
        val devUrl = "https://openapi.naver.com/v1/search/local.json?query=$enc&display=5&start=1&sort=random"
        val id = SearchKeys.id(ctx)
        if (id.isBlank()) {
            return parseLocal(httpGet(hubUrl, mapOf("X-NCP-APIGW-API-KEY-ID" to MapUpdater.clientId(ctx), "X-NCP-APIGW-API-KEY" to MapUpdater.clientSecret(ctx))))
        }
        val secret = SearchKeys.secret(ctx)
        return try {
            parseLocal(httpGet(hubUrl, mapOf("X-NCP-APIGW-API-KEY-ID" to id, "X-NCP-APIGW-API-KEY" to secret)))
        } catch (hubErr: IllegalStateException) {
            if (!(hubErr.message.orEmpty().startsWith("HTTP 401") || hubErr.message.orEmpty().startsWith("HTTP 403"))) throw hubErr
            Log.i(NaviStore.TAG, "API HUB 거절 → 개발자센터 주소로 다시: ${hubErr.message}")
            try {
                parseLocal(httpGet(devUrl, mapOf("X-Naver-Client-Id" to id, "X-Naver-Client-Secret" to secret)))
            } catch (devErr: IllegalStateException) {
                // 둘 다 거절: 키가 틀렸거나 검색(지역) API를 신청하지 않음 — API HUB 쪽 오류를 보여 줌
                throw IllegalStateException("검색 키 거절 (API HUB: ${hubErr.message.orEmpty().take(60)})")
            }
        }
    }

    /**
     * 지역 검색 답(JSON) 풀기.
     * 이름의 <b> 같은 꾸밈 글자와 &amp; 같은 표기를 지우고, 좌표(mapx=경도, mapy=위도)는
     * 1270298634 처럼 10,000,000배 된 정수로 오면 나눠서 도 단위로 맞춤.
     */
    fun parseLocal(json: String): List<Place> {
        val items = JSONObject(json).optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<Place>()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val name = cleanText(it.optString("title"))
            val addr = it.optString("roadAddress").ifBlank { it.optString("address") }
            var x = it.optString("mapx").toDoubleOrNull() ?: continue
            var y = it.optString("mapy").toDoubleOrNull() ?: continue
            if (Math.abs(x) > 1000) x /= 1e7
            if (Math.abs(y) > 1000) y /= 1e7
            out.add(Place(name, shortAddr(addr), y, x))
        }
        return out
    }

    fun cleanText(s: String) = s.replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .trim()

    // 주소에서 맨 앞 '시·도' 이름을 빼서 짧게 (시계 화면이 좁아서)
    private fun shortAddr(a: String): String {
        val parts = a.trim().split(" ")
        return if (parts.size > 2) parts.drop(1).joinToString(" ") else a.trim()
    }

    /**
     * 내 위치의 시·군·구 이름 (예: "구미시"). 네이버 클라우드 Reverse Geocoding 을 씀.
     * 그 API를 신청하지 않았으면 실패 → null (검색은 동네 이름 없이 진행)
     */
    private fun regionName(ctx: Context, loc: Location): String? = try {
        val json = httpGet(
            "https://maps.apigw.ntruss.com/map-reversegeocode/v2/gc?coords=${loc.longitude},${loc.latitude}&output=json&orders=admcode",
            mapOf("x-ncp-apigw-api-key-id" to MapUpdater.clientId(ctx), "x-ncp-apigw-api-key" to MapUpdater.clientSecret(ctx))
        )
        val r = JSONObject(json).optJSONArray("results")?.optJSONObject(0)?.optJSONObject("region")
        r?.optJSONObject("area2")?.optString("name")?.takeIf { it.isNotBlank() }?.split(" ")?.first()
    } catch (e: Exception) {
        Log.i(NaviStore.TAG, "region fail $e"); null
    }

    private fun httpGet(url: String, headers: Map<String, String>): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            val code = c.responseCode
            if (code != 200) {
                val err = try { c.errorStream?.readBytes()?.toString(Charsets.UTF_8) } catch (_: Exception) { null }
                throw IllegalStateException("HTTP $code ${err.orEmpty().take(120)}")
            }
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    // ---- 길찾기: 네이버지도 도보 길찾기 열기 ----

    /** 네이버지도 도보 길찾기 주소 (내 위치 → 장소). appname 은 이 앱의 패키지 이름 */
    fun walkRouteUri(ctx: Context, from: Location?, p: Place): Uri {
        fun f(v: Double) = String.format(java.util.Locale.US, "%.7f", v)   // 좌표는 소수 7자리로
        val sb = StringBuilder("nmap://route/walk?")
        if (from != null) sb.append("slat=${f(from.latitude)}&slng=${f(from.longitude)}&sname=${URLEncoder.encode("내 위치", "UTF-8")}&")
        sb.append("dlat=${f(p.lat)}&dlng=${f(p.lng)}&dname=${URLEncoder.encode(p.name, "UTF-8")}")
        sb.append("&appname=${ctx.packageName}")
        return Uri.parse(sb.toString())
    }

    /**
     * 폰에서 네이버지도 도보 길찾기를 엶.
     * 화면 뒤에 있는 앱이 다른 앱을 띄우려면 '다른 앱 위에 표시' 권한이 필요함.
     * 권한이 없으면 폰에 알림을 띄워, 알림을 누르면 열리게 함.
     */
    fun openWalkRoute(ctx: Context) {
        val p = selected ?: run { WatchBridge.sendToast(ctx, "먼저 장소를 고르세요"); return }
        withLocation(ctx, fresh = false) { loc ->
            val intent = Intent(Intent.ACTION_VIEW, walkRouteUri(ctx, loc, p)).apply {
                setPackage(NAVER_MAP)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            Log.i(NaviStore.TAG, "ROUTE ${intent.data}")
            val canOverlay = Settings.canDrawOverlays(ctx)
            var opened = false
            if (canOverlay) {
                try { ctx.startActivity(intent); opened = true } catch (e: Exception) { Log.i(NaviStore.TAG, "route open fail $e") }
            }
            if (opened) {
                WatchBridge.sendToast(ctx, "폰에서 네이버지도가 열렸어요. '안내 시작'을 누르세요")
            } else {
                postRouteNotification(ctx, intent, p)
                WatchBridge.sendToast(ctx, "폰 알림을 눌러 길찾기를 여세요")
            }
        }
    }

    // '다른 앱 위에 표시' 권한이 없을 때: 눌러서 길찾기를 여는 알림
    private fun postRouteNotification(ctx: Context, intent: Intent, p: Place) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel("route", "길찾기 열기", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, "route")
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("${p.name} 도보 길찾기")
            .setContentText("눌러서 네이버지도 열기")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try { nm.notify(77, n) } catch (e: Exception) { Log.i(NaviStore.TAG, "notify fail $e") }
    }
}

/** 검색용 키 (developers.naver.com 의 검색 API 키, 넣지 않으면 지도 키로 시도). 폰 안에만 저장 */
/** 장소 검색 음성용 Soniox 키 (이 폰에만 저장, 시계 앱이 열릴 때 시계로 넘겨 둠) */
object SonioxKey {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("soniox", Context.MODE_PRIVATE)
    fun get(ctx: Context) = prefs(ctx).getString("key", "").orEmpty()
    // 붙여 넣을 때 섞이기 쉬운 공백·줄바꿈·보이지 않는 글자를 빼고 저장 (키는 영문·숫자·기호만)
    fun save(ctx: Context, key: String) =
        prefs(ctx).edit().putString("key", key.filter { it.code in 33..126 }).apply()

    var lastTest = ""   // 마지막 '키 시험' 결과 (화면 표시용)

    /** 도우미 앱이 Soniox에 직접 키를 시험 (파일 목록 1개 요청). 다른 스레드에서 돌리고 결과를 done으로 */
    fun test(ctx: Context, done: (String) -> Unit) {
        val key = get(ctx)
        Thread {
            val msg = try {
                val c = java.net.URL("https://api.soniox.com/v1/files?limit=1").openConnection() as java.net.HttpURLConnection
                c.setRequestProperty("Authorization", "Bearer $key")
                c.connectTimeout = 10000; c.readTimeout = 10000
                val code = c.responseCode
                val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
                val why = Regex("\"(?:error_message|message)\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1).orEmpty()
                if (code in 200..299) "키 시험 성공 (Soniox $code) — 키는 정상"
                else "키 시험 실패: Soniox $code ${why.take(80)}"
            } catch (e: Exception) { "키 시험 실패: 인터넷 연결 안 됨 (${e.javaClass.simpleName})" }
            lastTest = msg
            done(msg)
        }.start()
    }
}

object SearchKeys {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("search", Context.MODE_PRIVATE)
    fun id(ctx: Context) = prefs(ctx).getString("id", "").orEmpty()
    fun secret(ctx: Context) = prefs(ctx).getString("secret", "").orEmpty()
    fun save(ctx: Context, id: String, secret: String) =
        prefs(ctx).edit().putString("id", id.filter { it.code in 33..126 }).putString("secret", secret.filter { it.code in 33..126 }).apply()
}
