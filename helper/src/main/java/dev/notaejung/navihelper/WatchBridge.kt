package dev.notaejung.navihelper

import android.content.Context
import android.util.Log
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * 시계 길안내 앱으로 보내는 쪽.
 * 시계 앱(watch/src/c/main.c)·watch/package.json 과 같은 약속(키 번호)을 씀.
 */
object WatchBridge {
    val APP_UUID: UUID = UUID.fromString("b84ad66b-72dc-4542-8d0a-6ab2ae65c82f")

    // 키 번호 (watch/package.json 의 messageKeys 와 같음)
    private const val K_STATE = 2u   // 0=기다림, 1=안내 중, 2=안내 끝
    private const val K_DIST = 3u    // "200m"
    private const val K_MAIN = 4u    // "좌회전"
    private const val K_SUB = 5u     // 보조 줄
    private const val K_DIR = 6u     // 방향 번호 (GuideParser.DIR_)
    private const val K_VIBE = 7u    // 1이면 시계가 진동
    private const val K_IMG = 8u     // 지도 그림 조각 (RLE 바이트)
    private const val K_IMGOFF = 9u  // 이 조각이 전체에서 시작하는 위치 (0이면 새 그림)
    private const val K_IMGTOTAL = 10u  // 그림 전체 바이트 수
    private const val K_MAPME = 11u  // 1이면 지도 가운데가 내 위치 (시계가 빨간 점을 그림)
    // (12=QUERY, 13=INDEX 는 시계 → 폰)
    private const val K_COUNT = 14u  // 검색 결과 개수
    private const val K_RIDX = 15u   // 결과 번호
    private const val K_RNAME = 16u  // 결과 이름
    private const val K_RADDR = 17u  // 결과 보조 줄 ("350m · 주소")
    private const val K_TOAST = 18u  // 시계 아래쪽에 잠깐 보이는 안내 글
    private const val K_SKEY = 19u   // Soniox 키 (시계가 저장해 두고 음성 검색 때 씀, 빈 글이면 지움)
    private const val IMG_CHUNK = 2000  // 한 번에 보내는 그림 크기 (짝수, 시계 받는 칸보다 작게)

    @Volatile var watchAppOpen = false   // 시계에서 길안내 앱이 열려 있는지

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()           // 메시지가 섞이지 않게 하나씩 차례로 보냄
    private val imgLock = Mutex()        // 그림은 한 번에 하나만 (조각 사이사이에 안내가 끼어들 수 있음)
    private var sender: DefaultPebbleSender? = null
    private var lastSentAt = 0L
    private var lastSentDist = ""

    private fun sender(ctx: Context): DefaultPebbleSender =
        sender ?: DefaultPebbleSender(ctx.applicationContext).also { sender = it }

    // 시계로 사전(키→값) 하나 보내고 결과를 화면용으로 남김
    private suspend fun push(ctx: Context, what: String, data: Map<UInt, PebbleDictionaryItem>): Boolean {
        val result = try { sender(ctx).sendDataToPebble(APP_UUID, data) } catch (e: Exception) { null }
        val txt = when {
            result == null -> "Pebble 앱에 연결 안 됨"
            result.isEmpty() -> "연결된 시계 없음"
            else -> result.values.joinToString { it.toString().substringBefore('(') }
        }
        Log.i(NaviStore.TAG, "watch $what -> $result")
        NaviStore.lastWatchResult = "$what → $txt"
        NaviStore.changed()
        return result != null && result.isNotEmpty() && result.values.all { it is TransmissionResult.Success }
    }

    // 안내 시작: 시계 길안내 앱을 자동으로 열기 (열리면 시계가 인사(CMD 1)를 보내 현재 안내를 받아 감)
    fun startWatchApp(ctx: Context) {
        scope.launch {
            val r = try { sender(ctx).startAppOnTheWatch(APP_UUID) } catch (e: Exception) { null }
            Log.i(NaviStore.TAG, "start watch app -> $r")
        }
    }

    // 안내 끝난 뒤: 시계 앱 닫기
    fun stopWatchApp(ctx: Context) {
        scope.launch {
            try { sender(ctx).stopAppOnTheWatch(APP_UUID) } catch (_: Exception) { }
        }
    }

    /**
     * 안내 하나 보내기.
     * - vibrate: 새 회전 안내면 시계가 진동
     * - reopen: 시계 앱이 닫혀 있으면 다시 열기 (안내 도중 앱을 나갔어도 새 회전 때 다시 뜨게)
     * - 거리만 바뀌는 잦은 갱신은 1.5초에 한 번까지만 보냄 (배터리 아끼기)
     */
    fun sendGuide(ctx: Context, g: Guide, vibrate: Boolean, reopen: Boolean, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!vibrate && !force && (g.dist == lastSentDist || now - lastSentAt < 1500)) return
        lastSentAt = now
        lastSentDist = g.dist
        scope.launch {
            if (reopen && !watchAppOpen) {
                try { sender(ctx).startAppOnTheWatch(APP_UUID) } catch (_: Exception) { }
                delay(1500)   // 앱이 열릴 시간
            }
            lock.withLock {
                push(ctx, "안내", mapOf(
                    K_STATE to PebbleDictionaryItem.UInt8(1u),
                    K_DIST to PebbleDictionaryItem.Text(g.dist.take(12)),
                    K_MAIN to PebbleDictionaryItem.Text(trimUtf8(g.main, 120)),
                    K_SUB to PebbleDictionaryItem.Text(trimUtf8(g.sub, 120)),
                    K_DIR to PebbleDictionaryItem.UInt8(g.dir.toUByte()),
                    K_VIBE to PebbleDictionaryItem.UInt8(if (vibrate) 1u else 0u),
                ))
            }
        }
    }

    // 안내 끝 알림
    fun sendEnd(ctx: Context) {
        lastSentDist = ""
        scope.launch {
            lock.withLock { push(ctx, "안내 끝", mapOf(K_STATE to PebbleDictionaryItem.UInt8(2u))) }
        }
    }

    private var lastCurrentAt = 0L

    // 앱 열림 신호와 인사가 거의 동시에 오면 한 번만 보냄 (2초 안의 두 번째는 건너뜀)
    @Synchronized
    fun sendCurrentSoon(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastCurrentAt < 2000) return
        lastCurrentAt = now
        sendCurrent(ctx)
    }

    // Soniox 키를 시계로 (시계가 저장해 두고, 장소 검색 때 시계 앱의 폰 쪽 프로그램에 넘김)
    fun sendSonioxKey(ctx: Context) {
        val key = SonioxKey.get(ctx)
        scope.launch { lock.withLock { push(ctx, "Soniox 키", mapOf(K_SKEY to PebbleDictionaryItem.Text(key.take(200)))) } }
    }

    // 시계 앱이 막 열렸을 때: 지금 상태를 바로 보냄 (진동 없이)
    fun sendCurrent(ctx: Context) {
        sendSonioxKey(ctx)
        val g = NaviStore.lastGuide
        if (NaviStore.active && g != null) {
            sendGuide(ctx, g, vibrate = false, reopen = false, force = true)
            MapUpdater.lastEncoded?.let { sendImage(ctx, it, MapUpdater.lastMeAtCenter) }   // 마지막 지도도 다시
        } else {
            // 길안내 중이 아니면 둘러보기: 위쪽 막대 글 + 지금 보기의 지도 (키가 없으면 글만)
            if (MapUpdater.hasKey(ctx)) Browse.showMap(ctx, freshLocation = true)
            else sendBrowse(ctx, "지도 키 없음", "폰 도우미에서 키를 넣어 주세요")
        }
    }

    /**
     * 지도 그림 보내기: 2000바이트씩 조각내어 차례로. 한 조각이라도 실패하면 그 그림은 그만둠
     * (시계는 위치(IMGOFF)가 안 맞는 조각을 버리고 다음 그림을 기다림).
     */
    fun sendImage(ctx: Context, enc: ByteArray, meAtCenter: Boolean = true) {
        scope.launch {
            imgLock.withLock {
                var off = 0
                while (off < enc.size) {
                    val end = minOf(off + IMG_CHUNK, enc.size)
                    val ok = lock.withLock {
                        push(ctx, "지도 ${end * 100 / enc.size}%", mapOf(
                            K_MAPME to PebbleDictionaryItem.UInt8(if (meAtCenter) 1u else 0u),
                            K_IMGOFF to PebbleDictionaryItem.UInt32(off.toUInt()),
                            K_IMGTOTAL to PebbleDictionaryItem.UInt32(enc.size.toUInt()),
                            K_IMG to PebbleDictionaryItem.Bytes(enc.copyOfRange(off, end)),
                        ))
                    }
                    if (!ok) break
                    off = end
                }
            }
        }
    }

    // 둘러보기(길안내 아님) 위쪽 막대 글: 제목·보조 줄
    fun sendBrowse(ctx: Context, title: String, sub: String) {
        scope.launch {
            lock.withLock {
                push(ctx, "둘러보기", mapOf(
                    K_STATE to PebbleDictionaryItem.UInt8(0u),
                    K_DIST to PebbleDictionaryItem.Text(""),
                    K_MAIN to PebbleDictionaryItem.Text(trimUtf8(title, 120)),
                    K_SUB to PebbleDictionaryItem.Text(trimUtf8(sub, 120)),
                    K_DIR to PebbleDictionaryItem.UInt8(0u),
                    K_VIBE to PebbleDictionaryItem.UInt8(0u),
                ))
            }
        }
    }

    // 시계 아래쪽에 3초쯤 보이는 짧은 안내 ("검색 중…", "확대 14" 등)
    fun sendToast(ctx: Context, text: String) {
        scope.launch { lock.withLock { push(ctx, "알림", mapOf(K_TOAST to PebbleDictionaryItem.Text(trimUtf8(text, 120)))) } }
    }

    // 검색 결과 목록: 하나씩 차례로 보냄 (개수 0이면 '결과 없음')
    fun sendResults(ctx: Context, items: List<Pair<String, String>>) {
        scope.launch {
            lock.withLock {
                if (items.isEmpty()) {
                    push(ctx, "결과", mapOf(K_COUNT to PebbleDictionaryItem.UInt8(0u)))
                    return@withLock
                }
                for ((i, it) in items.withIndex()) {
                    val ok = push(ctx, "결과 ${i + 1}/${items.size}", mapOf(
                        K_COUNT to PebbleDictionaryItem.UInt8(items.size.toUByte()),
                        K_RIDX to PebbleDictionaryItem.UInt8(i.toUByte()),
                        K_RNAME to PebbleDictionaryItem.Text(trimUtf8(it.first, 90)),
                        K_RADDR to PebbleDictionaryItem.Text(trimUtf8(it.second, 120)),
                    ))
                    if (!ok) break
                }
            }
        }
    }

    // UTF-8 바이트 기준으로 자르기 (한글이 중간에 깨지지 않게 글자 단위로)
    private fun trimUtf8(s: String, maxBytes: Int): String {
        if (s.toByteArray(Charsets.UTF_8).size <= maxBytes) return s
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val b = ch.toByteArray(Charsets.UTF_8).size
            if (used + b > maxBytes - 3) break
            sb.append(ch); used += b; i += Character.charCount(cp)
        }
        return sb.append("…").toString()
    }
}
