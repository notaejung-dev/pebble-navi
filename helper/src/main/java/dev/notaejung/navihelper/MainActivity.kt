package dev.notaejung.navihelper

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 첫 화면 (1단계 시험판).
 * 1) 알림 접근 권한  2) 지금 안내 상태  3) 시계로 시험 안내 보내기  4) 네이버지도 알림 기록(공유)
 */
class MainActivity : Activity() {

    private lateinit var root: LinearLayout
    private val redraw: () -> Unit = { render() }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var idInput: EditText       // 다시 그려도 입력 중인 글이 지워지지 않게 한 번만 만듦
    private lateinit var secretInput: EditText
    private lateinit var sIdInput: EditText      // 검색 키 (developers.naver.com, 넣지 않아도 됨)
    private lateinit var sSecretInput: EditText
    private lateinit var sonioxInput: EditText   // 장소 검색 음성용 Soniox 키
    private lateinit var preview: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        idInput = EditText(this).apply { hint = "Client ID"; setSingleLine(); setText(MapUpdater.clientId(this@MainActivity)) }
        secretInput = EditText(this).apply {
            hint = "Client Secret"; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(MapUpdater.clientSecret(this@MainActivity))
        }
        preview = ImageView(this).apply { adjustViewBounds = true }
        sIdInput = EditText(this).apply { hint = "검색 Client ID (NAVER API HUB)"; setSingleLine(); setText(SearchKeys.id(this@MainActivity)) }
        sSecretInput = EditText(this).apply {
            hint = "검색 Client Secret"; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(SearchKeys.secret(this@MainActivity))
        }
        sonioxInput = EditText(this).apply {
            hint = "Soniox API 키"; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(SonioxKey.get(this@MainActivity))
        }
        render()
        autoTest(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        autoTest(intent)
    }

    // 자동 시험용(빌드 컴퓨터): 가짜 지도 그림을 64색으로 바꾸고 묶었다가 풀어서 똑같이 돌아오는지 확인
    private fun autoTest(i: Intent?) {
        if (i?.getStringExtra("auto") == "searchtest") { searchTest(); return }
        if (i?.getStringExtra("auto") != "maptest") return
        val bmp = Bitmap.createBitmap(MapUpdater.W, MapUpdater.H, Bitmap.Config.ARGB_8888)
        for (y in 0 until MapUpdater.H) for (x in 0 until MapUpdater.W) {
            // 베이지 바탕 + 흰 도로 격자 + 초록 공원 + 파란 물 + 잡음 조금
            val c = when {
                x % 50 < 8 || y % 60 < 8 -> Color.WHITE
                x > 120 && y > 140 -> Color.rgb(200, 230, 190)
                x < 40 && y < 50 -> Color.rgb(170, 210, 240)
                (x * 7 + y * 13) % 97 == 0 -> Color.DKGRAY
                else -> Color.rgb(244, 241, 234)
            }
            bmp.setPixel(x, y, c)
        }
        val px = MapUpdater.toPebble64(bmp)
        val enc = MapUpdater.rleEncode(px)
        val back = MapUpdater.rleDecode(enc)
        val same = back.contentEquals(px)
        MapUpdater.lastPreview = MapUpdater.previewOf(px)
        MapUpdater.lastStatus = "자동 시험 그림 (시계용 ${enc.size}바이트)"
        Log.i(NaviStore.TAG, "MAPTEST ${if (same) "ok" else "BAD"} raw=${px.size} enc=${enc.size} even=${enc.size % 2 == 0}")
        render()
    }

    // 자동 시험용: 네이버 지역 검색 답(예시) 풀기 + 네이버지도 도보 길찾기 주소 만들기
    private fun searchTest() {
        val sample = """{"items":[
            {"title":"<b>금오산</b>케이블카","roadAddress":"경상북도 구미시 금오산로 419","address":"경상북도 구미시 남통동 1","mapx":"1283131234","mapy":"361087654"},
            {"title":"구미역 &amp; 광장","roadAddress":"","address":"경상북도 구미시 원평동 1","mapx":"128.3307","mapy":"36.1283"}]}"""
        val list = Browse.parseLocal(sample)
        val a = list.getOrNull(0); val b = list.getOrNull(1)
        val ok1 = a != null && a.name == "금오산케이블카" && a.addr == "구미시 금오산로 419" &&
            Math.abs(a.lng - 128.3131234) < 1e-6 && Math.abs(a.lat - 36.1087654) < 1e-6
        val ok2 = b != null && b.name == "구미역 & 광장" && b.addr == "구미시 원평동 1" && Math.abs(b.lat - 36.1283) < 1e-9
        val uri = if (a != null) Browse.walkRouteUri(this, null, a).toString() else ""
        val ok3 = uri.startsWith("nmap://route/walk?dlat=36.1087654&dlng=128.3131234&dname=") &&
            uri.endsWith("&appname=dev.notaejung.navihelper")
        Log.i(NaviStore.TAG, "SEARCHTEST ${if (ok1 && ok2 && ok3) "ok" else "BAD"} n=${list.size} a=$a b=$b uri=$uri")
    }

    // 위치 권한 결과가 오면 화면 다시 그림
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    // 지도 시험: 지금 위치를 새로 받아(가능하면) 지도를 받고 시계로도 보냄
    @SuppressLint("MissingPermission")
    private fun testMap() {
        MapUpdater.saveKey(this, idInput.text.toString(), secretInput.text.toString())
        if (!MapUpdater.hasKey(this)) { MapUpdater.lastStatus = "키를 먼저 넣어 주세요"; render(); return }
        if (!MapUpdater.hasLocationPermission(this)) { MapUpdater.lastStatus = "위치 권한을 먼저 허용해 주세요"; render(); return }
        MapUpdater.lastStatus = "위치 찾는 중…"; render()
        val lm = getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 30 && lm != null) {
            val provider = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER
                           else LocationManager.NETWORK_PROVIDER
            var done = false
            val fallback = Runnable { if (!done) { done = true; MapUpdater.update(this, null, sendToWatch = true) } }
            handler.postDelayed(fallback, 15000)   // 15초 안에 못 찾으면 최근 위치로
            try {
                lm.getCurrentLocation(provider, null, mainExecutor) { loc ->
                    if (!done) { done = true; handler.removeCallbacks(fallback); MapUpdater.update(this, loc, sendToWatch = true) }
                }
            } catch (_: Exception) { fallback.run() }
        } else {
            MapUpdater.update(this, null, sendToWatch = true)
        }
    }

    override fun onResume() {
        super.onResume()
        NaviStore.addWatcher(redraw)
        render()
    }

    override fun onPause() {
        NaviStore.removeWatcher(redraw)
        super.onPause()
    }

    // 알림 접근 권한이 켜져 있는지
    private fun hasListenerAccess(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(this, NaviListener::class.java)
        return flat.split(":").any { ComponentName.unflattenFromString(it) == me }
    }

    // 시험 안내: 실제 길을 걷지 않고 시계 화면·진동을 확인 (4초 간격으로 바뀜)
    private fun runTest() {
        val steps = listOf(
            listOf("200m 앞 좌회전", "구미역 방면"),
            listOf("120m 앞 좌회전", "구미역 방면"),
            listOf("60m 앞 우회전", "원평동 방면"),
            listOf("30m 앞 횡단보도", ""),
            listOf("목적지에 도착했습니다", ""),
        )
        steps.forEachIndexed { i, texts ->
            handler.postDelayed({ NaviStore.onGuide(this, "test", texts) }, i * 4000L)
        }
        handler.postDelayed({ NaviStore.onGuideRemoved(this, "test") }, steps.size * 4000L)
    }

    // 알림 기록을 다른 앱(카카오톡·메일·드라이브 등)으로 보내기
    private fun shareLog() {
        val text = NaviStore.readLog(this).takeLast(60_000).ifEmpty { "(기록 없음)" }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "네이버지도 알림 기록")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "알림 기록 보내기"))
    }

    // 화면 전체를 현재 상태로 다시 그림
    private fun render() {
        root.removeAllViews()
        title("길안내 도우미")

        // 1) 알림 접근 권한
        section("1. 알림 접근 권한")
        if (hasListenerAccess()) {
            line(if (NaviStore.listenerConnected) "켜짐 · 알림 읽는 중" else "켜짐 · 연결 기다리는 중", ok = true)
        } else {
            line("꺼짐 — 아래 버튼을 눌러 '길안내 도우미'를 허용해 주세요", ok = false)
            button("알림 접근 설정 열기") {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        // 2) 지금 안내
        section("2. 지금 안내")
        val g = NaviStore.lastGuide
        if (NaviStore.active && g != null) {
            line("거리: ${g.dist.ifEmpty { "-" }}\n안내: ${g.main}\n보조: ${g.sub.ifEmpty { "-" }}\n방향 번호: ${g.dir}", ok = true)
        } else {
            line("안내 없음 — 네이버지도에서 도보 길안내를 시작하면 여기에 나타나요", ok = null)
        }
        if (NaviStore.lastWatchResult.isNotEmpty()) line("시계 전송: ${NaviStore.lastWatchResult}", ok = null)
        line("시계에서 받은 마지막 신호: ${NaviStore.lastFromWatch.ifEmpty { "아직 없음" }}", ok = null)

        // 3) 지도 설정
        section("3. 지도 설정")
        line("네이버 클라우드 Maps의 Client ID·Secret (이 폰 안에만 저장돼요)", ok = null)
        for (v in listOf(idInput, secretInput)) { (v.parent as? LinearLayout)?.removeView(v); root.addView(v) }
        button("키 저장") {
            MapUpdater.saveKey(this, idInput.text.toString(), secretInput.text.toString())
            MapUpdater.lastStatus = if (MapUpdater.hasKey(this)) "키 저장됨" else "키가 비어 있어요"
            render()
        }
        // 위치 권한: 먼저 '앱 사용 중 허용' → 그다음 '항상 허용'
        when {
            !MapUpdater.hasLocationPermission(this) -> {
                line("위치 권한: 꺼짐", ok = false)
                button("위치 권한 허용") {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
                }
            }
            !MapUpdater.hasBackgroundLocation(this) -> {
                line("위치 권한: 앱 사용 중에만 — 길안내 중엔 '항상 허용'이 필요해요", ok = false)
                button("'항상 허용'으로 바꾸기") {
                    if (Build.VERSION.SDK_INT >= 30) {
                        // 안드로이드 11 이상은 설정 화면에서 직접 '항상 허용'을 골라야 함
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    } else {
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
                    }
                }
            }
            else -> line("위치 권한: 항상 허용", ok = true)
        }
        // 확대 단계: 숫자가 클수록 좁은 곳을 크게
        val lv = MapUpdater.level(this)
        line("지도 확대 단계: $lv  (${MapUpdater.LEVEL_MIN} 넓게 ~ ${MapUpdater.LEVEL_MAX} 자세히, 시계 위·아래 버튼으로는 ${MapUpdater.ZOOM_MIN}~${MapUpdater.ZOOM_MAX})", ok = null)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (n in MapUpdater.LEVEL_MIN..MapUpdater.LEVEL_MAX) row.addView(Button(this).apply {
            text = if (n == lv) "[$n]" else "$n"
            setOnClickListener { MapUpdater.saveLevel(this@MainActivity, n); render() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)
        button("지도 시험 (지금 위치 → 시계)") { testMap() }
        if (MapUpdater.lastStatus.isNotEmpty())
            line(MapUpdater.lastStatus, ok = !MapUpdater.lastStatus.contains("실패") && !MapUpdater.lastStatus.contains("못"))
        MapUpdater.lastPreview?.let { bmp ->
            preview.setImageBitmap(bmp)
            (preview.parent as? LinearLayout)?.removeView(preview)
            root.addView(preview, LinearLayout.LayoutParams(dp(200), dp(228)))
        }

        // 3-2) 검색·길찾기 (시계 메뉴에서 쓰는 기능)
        section("3-2. 장소 검색·길찾기")
        line("시계 메뉴의 '장소 검색'은 네이버 지역 검색을 써요. 네이버 클라우드 콘솔의 NAVER API HUB에서 '지역' 검색을 넣은 Application의 Client ID·Secret을 여기에 넣어 주세요. (예전 개발자센터 검색 키도 2027년 6월까지는 돼요)", ok = null)
        for (v in listOf(sIdInput, sSecretInput)) { (v.parent as? LinearLayout)?.removeView(v); root.addView(v) }
        button("검색 키 저장") {
            SearchKeys.save(this, sIdInput.text.toString(), sSecretInput.text.toString())
            Browse.lastSearchStatus = if (SearchKeys.id(this).isNotBlank()) "검색 키 저장됨" else "검색 키 비움 (지도 키로 검색)"
            render()
        }
        if (Browse.lastSearchStatus.isNotEmpty())
            line(Browse.lastSearchStatus, ok = !Browse.lastSearchStatus.contains("실패"))
        Browse.selected?.let { line("고른 장소: ${it.name} (${it.addr})", ok = null) }
        // 장소 검색 음성: Soniox (키가 없으면 시계가 Pebble 기본 받아쓰기를 씀)
        line("음성 검색(Soniox): 키를 넣으면 시계 마이크 소리를 Soniox가 알아들어요. 비워 두면 Pebble 기본 받아쓰기.", ok = null)
        (sonioxInput.parent as? LinearLayout)?.removeView(sonioxInput); root.addView(sonioxInput)
        button("Soniox 키 저장 (시계로 보내기)") {
            SonioxKey.save(this, sonioxInput.text.toString())
            WatchBridge.sendSonioxKey(this)
            Browse.lastSearchStatus = if (SonioxKey.get(this).isNotBlank()) "Soniox 키 저장됨 — 시계 길안내 앱이 열려 있으면 바로, 아니면 다음에 열 때 전달" else "Soniox 키 비움 (Pebble 받아쓰기)"
            render()
        }
        val sk = SonioxKey.get(this)   // 잘못 붙여 넣었는지 볼 수 있게 끝 4자리와 길이만 보여 줌
        line(if (sk.isNotBlank()) "Soniox 키: 있음 (…${sk.takeLast(4)}, ${sk.length}자)" else "Soniox 키: 없음", ok = sk.isNotBlank())
        if (sk.isNotBlank()) button("Soniox 키 시험 (도우미가 직접 확인)") {
            SonioxKey.lastTest = "시험 중…"; render()
            SonioxKey.test(this) { runOnUiThread { render() } }
        }
        if (SonioxKey.lastTest.isNotEmpty()) line(SonioxKey.lastTest, ok = SonioxKey.lastTest.contains("성공"))
        // 시계에서 누른 길찾기로 폰에 네이버지도를 띄우려면 '다른 앱 위에 표시'가 필요
        if (Settings.canDrawOverlays(this)) {
            line("다른 앱 위에 표시: 허용됨 — 시계에서 길찾기를 누르면 네이버지도가 바로 열려요", ok = true)
        } else {
            line("다른 앱 위에 표시: 꺼짐 — 이대로면 시계 길찾기 때 폰 알림을 눌러야 열려요", ok = false)
            button("'다른 앱 위에 표시' 허용하기") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }

        // 4) 시험
        section("4. 시계 시험")
        line("시계에 '길안내' 앱이 깔려 있어야 해요. 누르면 시계 앱이 열리고 4초마다 안내가 바뀌며 진동해요.", ok = null)
        button("시험 안내 보내기 (약 20초)") { runTest() }

        // 5) 네이버지도 알림 기록 (최신이 위)
        section("5. 네이버지도 알림 기록")
        line("길안내를 한 번 해 본 뒤 '기록 보내기'로 Claude에게 전해 주세요.", ok = null)
        button("기록 보내기") { shareLog() }
        button("기록 지우기") { NaviStore.clearLog(this) }
        val log = NaviStore.readLog(this)
        if (log.isEmpty()) line("아직 없음", ok = null)
        else {
            val entries = log.trim().split("\n\n").takeLast(30).reversed()
            entries.forEach { line(it, ok = null, small = true) }
        }
    }

    // ---- 화면 조각 만드는 도우미들 ----
    private fun title(s: String) = root.addView(TextView(this).apply {
        text = s; textSize = 22f; setTypeface(typeface, Typeface.BOLD); setPadding(0, 0, 0, dp(8))
    })

    private fun section(s: String) = root.addView(TextView(this).apply {
        text = s; textSize = 17f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(18), 0, dp(4))
    })

    private fun line(s: String, ok: Boolean?, small: Boolean = false) = root.addView(TextView(this).apply {
        text = s; textSize = if (small) 12f else 15f
        setTextColor(when (ok) { true -> Color.rgb(20, 120, 50); false -> Color.rgb(190, 60, 40); null -> Color.DKGRAY })
        setPadding(0, dp(2), 0, dp(if (small) 6 else 2))
        setTextIsSelectable(small)
    })

    private fun button(s: String, onClick: () -> Unit) = root.addView(Button(this).apply {
        text = s; gravity = Gravity.CENTER; setOnClickListener(View.OnClickListener { onClick() })
    })

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
