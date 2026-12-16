package com.opsdeck.app.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

/**
 * Lightweight ZXing-powered QR code decoder for camera captures and gallery screenshots.
 * Downscales large camera photos safely (max 1280px edge) and supports both light and inverted QR codes.
 */
object QrCodeDecoder {

    private const val MAX_DECODE_DIM = 1600
    internal const val MAX_DECODE_PIXELS = 4096L * 4096L

    fun decodeFromUri(context: Context, uri: Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val maxEdge = maxOf(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (maxEdge / sampleSize > MAX_DECODE_DIM) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null
            try {
                decodeBitmap(bitmap) ?: decodeCenterCrop(bitmap)
            } finally {
                bitmap.recycle()
            }
        } catch (t: Throwable) {
            SafeLog.w("QrDecoder", "decodeFromUri", t)
            null
        }
    }

    private fun decodeCenterCrop(bitmap: Bitmap): String? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 120 || h < 120) return null
        val cropW = (w * 0.65f).toInt().coerceAtLeast(64)
        val cropH = (h * 0.65f).toInt().coerceAtLeast(64)
        val left = ((w - cropW) / 2).coerceAtLeast(0)
        val top = ((h - cropH) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
        return try {
            decodeBitmap(cropped)
        } finally {
            if (cropped !== bitmap) cropped.recycle()
        }
    }

    fun decodeBitmap(bitmap: Bitmap): String? {
        val w = bitmap.width
        val h = bitmap.height
        val totalPixels = w.toLong() * h.toLong()
        if (w <= 0 || h <= 0 || totalPixels > MAX_DECODE_PIXELS) return null
        val pixels = IntArray(totalPixels.toInt())
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return decodePixels(pixels, w, h)
    }

    /** Pure JVM-testable ZXing QR decoder operating on ARGB pixel array. */
    fun decodePixels(pixels: IntArray, width: Int, height: Int): String? {
        val totalPixels = width.toLong() * height.toLong()
        if (width <= 0 || height <= 0 || totalPixels > MAX_DECODE_PIXELS || pixels.size.toLong() < totalPixels) return null
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.CHARACTER_SET to "UTF-8"
        )
        val reader = MultiFormatReader().apply { setHints(hints) }
        val source = RGBLuminanceSource(width, height, pixels)

        return try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } catch (e: Exception) {
            SafeLog.d("QrCodeDecoder", "L88: ${e.javaClass.simpleName}")
            try {
                reader.reset()
                reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
            } catch (e: Exception) {
                SafeLog.d("QrCodeDecoder", "L92: ${e.javaClass.simpleName}")
                try {
                    reader.reset()
                    reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert()))).text
                } catch (e: Exception) {
                    SafeLog.d("QrCodeDecoder", "L96: ${e.javaClass.simpleName}")
                    null
                }
            }
        }
    }
}
