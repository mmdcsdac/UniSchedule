package com.unischedule.review.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.review.ReviewRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 锁屏通知里点了 A / B 之后：写回记录，再换下一题。
 *
 * ## 为什么用 goAsync
 *
 * 写库是 IO，而广播接收器返回后进程随时可能被回收（进程可能刚被通知栏唤醒）。
 * `goAsync()` 让系统在 `finish()` 前保留进程。
 *
 * ## 不解锁、不弹解析
 *
 * 需求：点选即答，直接写回，不展示解析。这里只更新通知内容（换下一题），
 * 用户想看解析得自己打开 App。
 */
class LockAnswerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val questionId = intent.getStringExtra(ReviewLockNotifier.EXTRA_QUESTION_ID) ?: return
        val choice = intent.getIntExtra(ReviewLockNotifier.EXTRA_CHOICE, -1)
        val correctIndex = intent.getIntExtra(ReviewLockNotifier.EXTRA_CORRECT_INDEX, -1)
        val selectedText = intent.getStringExtra(ReviewLockNotifier.EXTRA_SELECTED_TEXT)
        val seed = intent.getLongExtra(ReviewLockNotifier.EXTRA_SEED, 0L)
        if (choice < 0 || correctIndex < 0) return

        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val correct = choice == correctIndex
                ReviewRepository.of(appContext).submitAnswer(
                    questionId = questionId,
                    userAnswer = listOfNotNull(selectedText),
                    correct = correct,
                    seed = seed,
                    source = ReviewAnswerRecord.SOURCE_LOCK_BASIC
                )
                // 答完立刻换下一题：同一道题连着问两遍没有意义。
                // 若已经没有到期的题，就把通知撤掉 —— 否则锁屏/通知栏里会留一道已经答过的题，
                // 用户再点一次会重复写一条记录。
                if (ReviewLockNotifier.post(appContext) != ReviewLockNotifier.PostResult.POSTED) {
                    ReviewLockNotifier.cancel(appContext)
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "锁屏答题写库失败", e)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    private companion object {
        const val TAG = "LockAnswerReceiver"
    }
}
