package dev.notaejung.navihelper

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.Log
import java.io.File

/**
 * 도우미의 상태를 모아 두는 곳 (모두 폰의 주 스레드에서 씀).
 * - 지금 안내 중인지, 마지막 안내 내용
 * - 네이버지도 알림 기록 (1단계: 알림 모양을 알아내려고 전부 남김)
 * - 화면(MainActivity)에 '바뀌었음'을 알리는 감시자 목록
 */
object NaviStore {
    const val TAG = "NAVI"
    const val NAVER_MAP = "com.nhn.android.nmap"   // 네이버지도 앱 패키지 이름

    @Volatile var listenerConnected = false

    var active = false                 // 길안내 중인지
    var guideKey: String? = null       // 안내 알림의 고유 키 (지워지면 안내 끝)
    var lastGuide: Guide? = null       // 마지막으로 읽은 안내
    var lastTexts: List<String> = emptyList()
    var lastWatchResult = ""           // 마지막 시계 전송 결과 (화면 표시용)
    var lastFromWatch = ""             // 시계에서 받은 마지막 신호 (화면 표시용)

    // 시계 → 폰 신호를 받았다고 기록 (시각과 함께)
    fun noteFromWatch(what: String) {
        lastFromWatch = "$what (${DateFormat.format("HH:mm:ss", System.currentTimeMillis())})"
        changed()
    }

    private val main = Handler(Looper.getMainLooper())
    private val watchers = mutableListOf<() -> Unit>()
    private var endRunnable: Runnable? = null

    // ---- 화면 감시자 ----
    fun addWatcher(w: () -> Unit) { watchers.add(w) }
    fun removeWatcher(w: () -> Unit) { watchers.remove(w) }
    fun changed() = main.post { watchers.toList().forEach { it() } }

    // ---- 안내 처리 ----

    // 새 안내 글이 들어옴 (진짜 알림이든 시험이든 같은 길로)
    fun onGuide(ctx: Context, key: String, texts: List<String>) = onGuide(ctx, key, texts, GuideParser.parse(texts))

    // 이미 해석한 안내로 처리 (네이버 전용 해석에서 씀)
    fun onGuide(ctx: Context, key: String, texts: List<String>, g: Guide) {
        endRunnable?.let { main.removeCallbacks(it) }; endRunnable = null
        val wasActive = active
        val newTurn = lastGuide?.key != g.key   // 안내 글(숫자 뺀 것)이 바뀌면 새 회전
        active = true
        guideKey = key
        lastGuide = g
        lastTexts = texts
        Log.i(TAG, "GUIDE dist=${g.dist} main=${g.main} sub=${g.sub} dir=${g.dir} new=$newTurn")
        if (!wasActive) WatchBridge.startWatchApp(ctx)       // 안내 시작: 시계 앱 자동으로 열기
        WatchBridge.sendGuide(ctx, g, vibrate = newTurn, reopen = newTurn)
        if (key != "test") MapUpdater.onGuide(ctx, newTurn)   // 조건이 맞으면 지도도 갱신 (시험 안내 제외)
        changed()
    }

    // 안내 알림이 사라짐 → 시계에 '안내 끝' 표시, 잠시 뒤 시계 앱 닫기
    fun onGuideRemoved(ctx: Context, key: String) {
        if (key != guideKey) return
        active = false
        guideKey = null
        lastGuide = null
        Log.i(TAG, "GUIDE END")
        WatchBridge.sendEnd(ctx)
        endRunnable = Runnable { if (!active) WatchBridge.stopWatchApp(ctx) }.also { main.postDelayed(it, 8000) }
        changed()
    }

    // ---- 알림 기록 (파일) ----

    private fun logFile(ctx: Context) = File(ctx.filesDir, "navi_log.txt")
    private var lastLogBody = ""

    // 네이버지도 알림 하나를 기록 (바로 앞 기록과 내용이 같으면 생략)
    fun addLog(ctx: Context, head: String, body: String) {
        if (body == lastLogBody) return
        lastLogBody = body
        val time = DateFormat.format("M/d HH:mm:ss", System.currentTimeMillis())
        val entry = "[$time] $head\n$body\n\n"
        Log.i(TAG, "LOG $head | ${body.replace('\n', ' ')}")
        try {
            val f = logFile(ctx)
            f.appendText(entry)
            // 너무 커지면 뒤쪽 절반만 남김
            if (f.length() > 400_000) f.writeText(f.readText().takeLast(200_000))
        } catch (_: Exception) { }
        changed()
    }

    fun readLog(ctx: Context): String = try { logFile(ctx).readText() } catch (_: Exception) { "" }

    fun clearLog(ctx: Context) {
        try { logFile(ctx).delete() } catch (_: Exception) { }
        lastLogBody = ""
        changed()
    }
}
