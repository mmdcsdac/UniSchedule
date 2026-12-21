package com.unischedule.review.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.unischedule.review.model.ResourcePresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 本包本地图片的后台采样加载。
 *
 * 旧实现直接在 UI 线程 `BitmapFactory.decodeFile`，几 MB 的课件扫描件会卡住界面甚至 OOM。
 * 这里先在 IO 线程只解析图片头拿尺寸，按显示区域算 2 的幂采样倍率，再真正解码。
 * 调用方只传应用私有目录里、导入时已校验过的本包文件，不接受外部路径或远程地址。
 */
object LocalImageLoader {

    suspend fun load(file: File, reqWidth: Int, reqHeight: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            if (!file.isFile) return@withContext null
            val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.absolutePath, probe) }
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return@withContext null
            val sample = ResourcePresentation.sampleSize(
                probe.outWidth, probe.outHeight, reqWidth, reqHeight
            )
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
        }
}
