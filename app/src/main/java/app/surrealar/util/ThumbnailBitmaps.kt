package app.surrealar.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Thumbnail decoding at roughly the size it is shown, never the full image. */
object ThumbnailBitmaps {

    /** Largest power of two that keeps both sides at or above [reqPx]. */
    fun sampleSize(width: Int, height: Int, reqPx: Int): Int {
        require(reqPx>0)
        var s = 1
        while (s<=Int.MAX_VALUE/2 && width / (s * 2) >= reqPx && height / (s * 2) >= reqPx) s *= 2
        return s
    }

    /** Bound the longest decoded dimension, including extreme aspect ratios. */
    fun boundedSampleSize(width:Int,height:Int,maxPx:Int):Int {
        require(maxPx>0)
        var sample=1
        val longest=maxOf(width,height).toLong()
        while((longest+sample-1)/sample>maxPx && sample<=Int.MAX_VALUE/2)sample*=2
        return sample
    }

    /** Decodes [path] down-sampled to about [reqPx]; null when unreadable or out of memory. */
    fun decodeSampled(path: String, reqPx: Int = 256): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null
        else BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = maxOf(sampleSize(bounds.outWidth, bounds.outHeight, reqPx),
                boundedSampleSize(bounds.outWidth,bounds.outHeight,512))
        })
    } catch (_: OutOfMemoryError) {
        null
    }
}