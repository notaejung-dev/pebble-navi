package dev.notaejung.fakenmap

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews

// 빌드 컴퓨터가 adb로 부르는 화면: 가짜 길안내 알림을 띄우거나 지우고 바로 닫힘
class FakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        run(intent); finish()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); run(intent); finish() }

    private fun run(i: Intent?) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("nav", "길안내", NotificationManager.IMPORTANCE_LOW))
        when (i?.getStringExtra("cmd")) {
            // 1) 일반 글 알림 (제목에 거리+회전)
            "plain" -> nm.notify(1, Notification.Builder(this, "nav")
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle(i.getStringExtra("title") ?: "200m 앞 좌회전")
                .setContentText("구미역 방면")
                .setOngoing(true)
                .build())
            // 2) 직접 그린 알림 (글자가 RemoteViews 안에만 있음)
            "custom" -> {
                val rv = RemoteViews(packageName, R.layout.nav).apply {
                    setTextViewText(R.id.dist, "120m")
                    setTextViewText(R.id.turn, "우회전")
                }
                nm.notify(1, Notification.Builder(this, "nav")
                    .setSmallIcon(android.R.drawable.ic_dialog_map)
                    .setCustomContentView(rv)
                    .setStyle(Notification.DecoratedCustomViewStyle())
                    .setOngoing(true)
                    .build())
            }
            // 3) 실제 네이버지도 도보 길안내 알림과 같은 모양 (채널 350_WALK_NAVIGATION, 분류 service)
            "naver" -> {
                nm.createNotificationChannel(NotificationChannel("350_WALK_NAVIGATION", "도보 길안내", NotificationManager.IMPORTANCE_LOW))
                nm.notify(501, Notification.Builder(this, "350_WALK_NAVIGATION")
                    .setSmallIcon(android.R.drawable.ic_dialog_map)
                    .setContentTitle(i.getStringExtra("title") ?: "")
                    .setContentText(i.getStringExtra("text") ?: "")
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .setOngoing(true)
                    .build())
            }
            "cancel" -> { nm.cancel(1); nm.cancel(501) }
        }
    }
}
