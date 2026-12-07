package com.yingce.gallery.data

import java.util.Calendar

/**
 * 从文件名里猜拍摄时间。
 *
 * 为什么要这个：大量照片经微信/修图软件/拷贝后 EXIF 已被抹掉，
 * 但文件名往往仍带日期（`IMG_20230616_151734`、`2025.7.2延时2.mov`、`20240506_china.png` 等）。
 * 排序要"最新的在最上面"，这些文件如果都退回"导入时间"，顺序就全乱了。
 */
object DateHeuristics {

    private const val MIN_YEAR = 1990

    /** 返回毫秒时间戳；无法识别返回 null。 */
    fun parseFromName(name: String): Long? {
        val text = name.substringBeforeLast('.')

        // 1) yyyyMMdd_HHmmss / yyyyMMdd-HHmmss / yyyyMMdd HHmmss
        Regex("""((?:19|20)\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[_\-\s]?(\d{2})(\d{2})(\d{2})""")
            .find(text)?.let { m ->
                return build(
                    m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
                    m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
                )
            }

        // 2) yyyy-MM-dd / yyyy.MM.dd / yyyy年MM月dd日 / yyyy_MM_dd
        Regex("""((?:19|20)\d{2})\s*[\.\-_年]\s*(1[0-2]|0?[1-9])\s*[\.\-_月]\s*(3[01]|[12]\d|0?[1-9])""")
            .find(text)?.let { m ->
                return build(
                    m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
                    12, 0, 0,
                )
            }

        // 3) 纯 8 位：yyyyMMdd（如 20240506_china.png）
        Regex("""((?:19|20)\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])""").find(text)?.let { m ->
            return build(
                m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
                12, 0, 0,
            )
        }
        return null
    }

    /** 拼成毫秒时间戳，并过滤明显不合理的年份/未来时间。 */
    private fun build(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long? {
        if (year < MIN_YEAR) return null
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            clear()
            set(
                year, (month - 1).coerceIn(0, 11), day.coerceIn(1, 31),
                hour.coerceIn(0, 23), minute.coerceIn(0, 59), second.coerceIn(0, 59),
            )
        }
        val ts = cal.timeInMillis
        // 拒绝未来时间（超过 1 天，避免时钟误差误判）
        if (ts > now + 24L * 3600 * 1000) return null
        return ts
    }
}
