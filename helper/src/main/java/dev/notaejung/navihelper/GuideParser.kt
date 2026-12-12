package dev.notaejung.navihelper

/**
 * 네이버지도 알림에서 읽은 글자들을 "거리 / 회전 안내 / 보조 줄 / 방향"으로 나누는 곳.
 * 네이버지도 알림의 정확한 모양은 아직 모르므로(1단계 실기 기록으로 확인 예정),
 * 숫자+m/km 를 거리로, 좌회전·우회전 같은 낱말을 방향으로 찾는 넓은 규칙을 씀.
 */
data class Guide(
    val dist: String,   // 예: "200m", "1.2km" (없으면 "")
    val main: String,   // 예: "좌회전" (없으면 알림 글 첫 줄)
    val sub: String,    // 보조 줄 (도로 이름·남은 거리 등)
    val dir: Int,       // 방향 번호 (아래 DIR_ 상수)
    val key: String,    // 진동 판단용: 숫자를 뺀 안내 글 (바뀌면 새 회전으로 봄)
)

object GuideParser {
    // 방향 번호 (시계 앱 main.c 와 같은 번호)
    const val DIR_NONE = 0
    const val DIR_LEFT = 1
    const val DIR_RIGHT = 2
    const val DIR_STRAIGHT = 3
    const val DIR_UTURN = 4
    const val DIR_GOAL = 5
    const val DIR_CROSS = 6
    const val DIR_DEST = 7      // 다음 안내 지점이 목적지 (목적지까지 남은 거리)

    // 거리: "200m", "200 m", "1.2km", "1,2 km", "200미터"
    private val distRe = Regex("""(\d+(?:[.,]\d+)?)\s*(km|㎞|m|㎙|킬로미터|미터)(?![a-zA-Z])""", RegexOption.IGNORE_CASE)

    // 시계 방향 표현: "1시 방향"은 오른쪽, "11시 방향"은 왼쪽
    private val rightClockRe = Regex("""(?<!\d)([1-5])시""")
    private val leftClockRe = Regex("""(?<!\d)(7|8|9|10|11)시""")

    // 알림 글 목록 → 안내 하나
    fun parse(texts: List<String>): Guide {
        val lines = texts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        // 1) 방향 낱말이 들어간 줄을 '회전 안내 줄'로 고름
        val mainLine = lines.firstOrNull { dirOf(it) != DIR_NONE && dirOf(it) != DIR_GOAL }
            ?: lines.firstOrNull { dirOf(it) == DIR_GOAL }
            ?: lines.firstOrNull { !isDistanceOnly(it) }
            ?: ""

        // 2) 거리: 회전 안내 줄에 있으면 그것, 없으면 거리만 있는 줄
        val dist = findDist(mainLine)
            ?: lines.firstOrNull { isDistanceOnly(it) }?.let { findDist(it) }
            ?: ""

        // 3) 회전 안내 글: 거리와 '앞'을 떼어 냄 ("200m 앞 좌회전" → "좌회전")
        var main = mainLine.replace(distRe, " ")
            .replace(Regex("""^\s*(앞에서|앞)\s*"""), "")
            .replace(Regex("""\s+"""), " ").trim()
        if (main.isEmpty()) main = mainLine

        // 4) 보조 줄: 나머지 줄 중 첫 번째
        val sub = lines.firstOrNull { it != mainLine && !isDistanceOnly(it) } ?: ""

        val dir = dirOf(mainLine).takeIf { it != DIR_NONE } ?: dirOf(lines.joinToString(" "))
        val key = (main + "|" + dir).replace(Regex("""[\d.,]"""), "")
        return Guide(dist, main, sub, dir, key)
    }

    // 글에서 방향 찾기 (먼저 걸리는 것 우선: 유턴 → 좌/우 → 횡단보도 → 직진 → 도착)
    fun dirOf(s: String): Int = when {
        s.contains("유턴") || s.contains("U턴", true) -> DIR_UTURN
        s.contains("좌회전") || s.contains("왼쪽") || s.contains("좌측") || leftClockRe.containsMatchIn(s) -> DIR_LEFT
        s.contains("우회전") || s.contains("오른쪽") || s.contains("우측") || rightClockRe.containsMatchIn(s) -> DIR_RIGHT
        s.contains("횡단보도") -> DIR_CROSS
        s.contains("직진") || s.contains("12시") -> DIR_STRAIGHT
        s.contains("도착") -> DIR_GOAL
        else -> DIR_NONE
    }

    // 거리 글을 "200m" / "1.2km" 꼴로 맞춰 꺼내기
    private fun findDist(s: String): String? {
        val m = distRe.find(s) ?: return null
        val num = m.groupValues[1].replace(',', '.')
        val unit = m.groupValues[2].lowercase()
        val u = if (unit == "km" || unit == "㎞" || unit == "킬로미터") "km" else "m"
        return num + u
    }

    // 줄 전체가 거리뿐인지 ("200m", "200 m 앞")
    private fun isDistanceOnly(s: String): Boolean =
        s.replace(distRe, "").replace("앞", "").replace("남음", "").isBlank() && distRe.containsMatchIn(s)

    /**
     * 네이버지도 도보 길안내 알림 전용 해석 (2026-12-12 실기 기록 기준).
     * 알림 모양: 제목 = 다음 회전("오른쪽 방향") 또는 목적지 이름, 본문 = "8m 남음"
     * 시작: 제목 "길안내를 시작합니다." / 본문 "○○까지 이동"
     * 끝:   제목 "길안내를 종료합니다." / 본문 "○○ 주변 도착"
     */
    fun parseNaver(title: String, body: String): Guide {
        val t = title.trim()
        val b = body.trim()
        return when {
            t.contains("길안내를 시작") ->
                Guide("", "길안내 시작", b, DIR_NONE, "start")
            t.contains("길안내를 종료") ->
                Guide("", "도착", b.removeSuffix("주변 도착").trim().ifEmpty { b }, DIR_GOAL, "goal")
            else -> {
                val dist = findDist(b) ?: findDist(t) ?: ""
                val dir = dirOf(t)
                if (dir == DIR_NONE) {
                    // 방향 낱말이 없으면 제목은 목적지 이름 → 목적지까지 남은 거리
                    Guide(dist, t.ifEmpty { "목적지" }, "목적지까지", DIR_DEST, "dest|$t")
                } else {
                    val main = t.replace(distRe, " ").replace(Regex("""\s+"""), " ").trim()
                    Guide(dist, main, "", dir, (main + "|" + dir).replace(Regex("""[\d.,]"""), ""))
                }
            }
        }
    }
}
