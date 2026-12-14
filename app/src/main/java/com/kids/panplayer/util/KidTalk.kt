package com.kids.panplayer.util

import java.util.Calendar

/**
 * 小恐龙的说话方式。
 *
 * 停止播放的"理由"永远归到小恐龙自己身上：它要出去玩了 / 要回家了 / 要睡了，
 * 不是"你时间到了不许看"，孩子更容易接受。
 * 同一个意思按当前时段换说法，避免早上八点说"睡个午觉"这种穿帮。
 */
object KidTalk {

    /** 6-11 早上 / 12-17 白天 / 18-21 傍晚 / 22-5 夜里 */
    fun slot(): Int = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 6..11 -> SLOT_MORNING
        in 12..17 -> SLOT_DAY
        in 18..21 -> SLOT_EVENING
        else -> SLOT_NIGHT
    }

    const val SLOT_MORNING = 0
    const val SLOT_DAY = 1
    const val SLOT_EVENING = 2
    const val SLOT_NIGHT = 3

    /** 天黑了（要换成睡觉的小恐龙） */
    fun isNight(): Boolean = slot() == SLOT_EVENING || slot() == SLOT_NIGHT

    /** 结束面板的大标题：小恐龙为什么走了 */
    fun headline(): String = when (slot()) {
        SLOT_MORNING -> "小恐龙要去外面玩啦"
        SLOT_DAY -> "小恐龙要出去玩啦"
        SLOT_EVENING -> "天黑了，小恐龙要回家啦"
        else -> "小恐龙早就睡着啦"
    }

    /** 结束面板的副标题：先说清这一轮看完了没，再说多久回来 */
    fun restLine(minutes: Int, why: String = ""): String {
        val back = if (minutes > 0) "$minutes 分钟后回来找你" else "今天就到这里吧"
        return if (why.isEmpty()) back else "$why · $back"
    }

    /** 首页锁定卡：小恐龙这会儿在外面干什么 */
    fun waitLine(minutes: Int): String = when (slot()) {
        SLOT_MORNING -> "小恐龙在外面玩，还要等 $minutes 分钟哦"
        SLOT_DAY -> "小恐龙出去玩啦，还要等 $minutes 分钟哦"
        SLOT_EVENING -> "小恐龙回家吃饭了，还要等 $minutes 分钟哦"
        else -> "小恐龙已经睡着了，还要等 $minutes 分钟哦"
    }
}
