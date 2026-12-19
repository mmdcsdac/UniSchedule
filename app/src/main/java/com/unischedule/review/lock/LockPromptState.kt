package com.unischedule.review.lock

/**
 * 「现在能不能出一道锁屏题」的三种结果。
 *
 * 之前只返回 `LockPrompt?`，导致设置页把「题库是空的」和「今天没有到期的题」
 * 说成了同一句「没有可用的题库」—— 用户明明刚导入完，看到这句就会以为导入失败。
 * 真机上踩到过，所以把原因显式建模。
 */
sealed class LockPromptState {

    /** 题库里一道可出题的都没有（空库 / 全是知识卡） */
    object EmptyBank : LockPromptState()

    /** 有题，但今天都还没到期（SM-2 把它们排到了以后） */
    object NoneDue : LockPromptState()

    /** 可以出题 */
    data class Ready(val prompt: LockPrompt) : LockPromptState()
}
