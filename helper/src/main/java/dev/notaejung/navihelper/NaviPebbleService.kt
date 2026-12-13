package dev.notaejung.navihelper

import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import java.util.UUID

/**
 * 시계 길안내 앱에서 오는 메시지를 받는 서비스.
 * 시계 앱이 열리면 인사(CMD 1)를 보내므로, 그때 지금 안내 상태를 보내 줌.
 * CMD 3~9 는 지도 둘러보기·검색·길찾기 (Browse.kt).
 */
class NaviPebbleService : BasePebbleListenerService() {

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        if (watchappUUID != WatchBridge.APP_UUID) return ReceiveResult.Nack
        WatchBridge.watchAppOpen = true
        val cmd = intOf(data[1u])
        NaviStore.noteFromWatch("명령 $cmd")   // 화면 표시용: 시계 → 폰 신호가 오는지 확인
        if (cmd == 1) WatchBridge.sendCurrentSoon(applicationContext)   // 시계 앱이 막 열림
        if (cmd != null && cmd in 3..9) {                             // 지도 둘러보기·검색·길찾기 (Browse.kt)
            val query = (data[12u] as? PebbleDictionaryItem.Text)?.value
            val index = intOf(data[13u])
            val ctx = applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).post { Browse.onCommand(ctx, cmd, query, index) }
        }
        return ReceiveResult.Ack
    }

    // 시계에서 길안내 앱이 열림: 인사(CMD 1)가 안 닿아도 지금 상태를 먼저 보내 줌
    /**
     * 시계가 보낸 숫자 꺼내기. PebbleKit 2는 시계에서 온 숫자를 크기와 상관없이
     * UInt32·Int32로 바꿔 주므로(UInt 는 Number 가 아님) 종류마다 따로 꺼냄.
     */
    private fun intOf(item: PebbleDictionaryItem?): Int? = when (item) {
        is PebbleDictionaryItem.UInt32 -> item.value.toInt()
        is PebbleDictionaryItem.Int32 -> item.value
        is PebbleDictionaryItem.UInt16 -> item.value.toInt()
        is PebbleDictionaryItem.Int16 -> item.value.toInt()
        is PebbleDictionaryItem.UInt8 -> item.value.toInt()
        is PebbleDictionaryItem.Int8 -> item.value.toInt()
        else -> null
    }

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID != WatchBridge.APP_UUID) return
        WatchBridge.watchAppOpen = true
        NaviStore.noteFromWatch("앱 열림")
        WatchBridge.sendCurrentSoon(applicationContext)
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID == WatchBridge.APP_UUID) WatchBridge.watchAppOpen = false
    }
}
