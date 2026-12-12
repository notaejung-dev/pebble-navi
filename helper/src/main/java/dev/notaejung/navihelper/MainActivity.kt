package dev.notaejung.navihelper

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        render()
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
        title("길안내 도우미 (1단계 시험판)")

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

        // 3) 시험
        section("3. 시계 시험")
        line("시계에 '길안내' 앱이 깔려 있어야 해요. 누르면 시계 앱이 열리고 4초마다 안내가 바뀌며 진동해요.", ok = null)
        button("시험 안내 보내기 (약 20초)") { runTest() }

        // 4) 네이버지도 알림 기록 (최신이 위)
        section("4. 네이버지도 알림 기록")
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
