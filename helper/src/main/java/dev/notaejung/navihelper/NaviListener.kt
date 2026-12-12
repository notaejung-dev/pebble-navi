package dev.notaejung.navihelper

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView

/**
 * 알림 읽기 서비스.
 * 네이버지도 알림이 올라오거나 바뀔 때마다 그 안의 글자를 모두 꺼내서
 *  1) 기록에 남기고 (1단계: 알림 모양 확인용)
 *  2) 길안내로 보이면 시계로 보냄.
 */
class NaviListener : NotificationListenerService() {

    // 서비스가 연결되면: 이미 떠 있는 네이버지도 알림도 한 번 읽음 (안내 도중에 도우미가 켜진 경우)
    override fun onListenerConnected() {
        NaviStore.listenerConnected = true
        try {
            activeNotifications?.filter { it.packageName == NaviStore.NAVER_MAP }
                ?.sortedBy { it.postTime }?.forEach { handle(it) }
        } catch (_: Exception) { }
        NaviStore.changed()
    }

    override fun onListenerDisconnected() {
        NaviStore.listenerConnected = false
        NaviStore.changed()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == NaviStore.NAVER_MAP) handle(sbn)
    }

    // 네이버지도 알림이 사라지면: 그게 안내 알림이었으면 안내 끝
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != NaviStore.NAVER_MAP) return
        NaviStore.addLog(this, "알림 사라짐 id=${sbn.id}", "(key=${sbn.key})")
        NaviStore.onGuideRemoved(this, sbn.key)
    }

    // 알림 하나 처리: 글자 꺼내기 → 기록 → 안내면 시계로
    private fun handle(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        val parts = extractTexts(n)
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val head = "id=${sbn.id} 고정=${if (ongoing) "예" else "아니오"} 분류=${n.category} " +
            "채널=${n.channelId} 직접그림=${n.contentView != null}/${n.bigContentView != null}"
        NaviStore.addLog(this, head, parts.joinToString("\n") { "  ${it.first}: ${it.second}" })

        val texts = parts.map { it.second }

        // 네이버지도 도보 길안내 채널이면 전용 해석 (제목 = 회전 안내, 본문 = 거리)
        if (n.channelId?.contains("NAVIGATION", ignoreCase = true) == true) {
            val ex = n.extras
            val title = ex?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val body = ex?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (title.isNotBlank() || body.isNotBlank()) {
                NaviStore.onGuide(this, sbn.key, texts, GuideParser.parseNaver(title, body))
                return
            }
        }

        // 그 밖의 알림: (고정 알림이고 거리나 방향이 있음) 또는 (거리와 방향이 둘 다 있음)이면 안내로 봄
        val g = GuideParser.parse(texts)
        val hasDist = g.dist.isNotEmpty()
        val hasDir = g.dir != GuideParser.DIR_NONE
        val isGuide = (ongoing && (hasDist || hasDir)) || (hasDist && hasDir)
        if (isGuide) NaviStore.onGuide(this, sbn.key, texts)
    }

    // 알림 안의 글자를 출처 이름과 함께 모두 꺼냄
    private fun extractTexts(n: Notification): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        fun add(label: String, v: CharSequence?) {
            val s = v?.toString()?.trim()
            if (!s.isNullOrEmpty() && out.none { it.second == s }) out.add(label to s)
        }
        // 1) 직접 그린 알림 화면(RemoteViews)의 글자 — 내비 앱은 보통 이쪽에 안내를 넣음
        readRemote("화면", n.contentView, ::add)
        readRemote("큰화면", n.bigContentView, ::add)
        readRemote("팝업화면", n.headsUpContentView, ::add)
        // 2) 일반 알림 글
        val ex = n.extras
        add("제목", ex?.getCharSequence(Notification.EXTRA_TITLE))
        add("큰제목", ex?.getCharSequence(Notification.EXTRA_TITLE_BIG))
        add("본문", ex?.getCharSequence(Notification.EXTRA_TEXT))
        add("긴본문", ex?.getCharSequence(Notification.EXTRA_BIG_TEXT))
        add("작은글", ex?.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add("정보", ex?.getCharSequence(Notification.EXTRA_INFO_TEXT))
        add("요약", ex?.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        ex?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add("줄", it) }
        add("티커", n.tickerText)
        // 그림 설명은 맨 뒤로 (안내 글자가 있으면 그것을 먼저 쓰도록)
        val (desc, rest) = out.partition { it.first.endsWith("-설명") }
        return rest + desc
    }

    // 직접 그린 알림 화면을 이 앱 안에서 펼쳐서 글자·그림 설명을 읽음
    private fun readRemote(label: String, rv: RemoteViews?, add: (String, CharSequence?) -> Unit) {
        if (rv == null) return
        try {
            val v = rv.apply(applicationContext, FrameLayout(applicationContext))
            walk(v) { view ->
                if (view is TextView) add(label, view.text)
                add("$label-설명", view.contentDescription)   // 화살표 그림에 '좌회전' 같은 설명이 있을 수 있음
            }
        } catch (e: Exception) {
            add("$label-읽기실패", e.javaClass.simpleName)
        }
    }

    // 화면 조각 안을 모두 훑기
    private fun walk(v: View, f: (View) -> Unit) {
        if (v.visibility != View.VISIBLE) return
        f(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), f)
    }
}
