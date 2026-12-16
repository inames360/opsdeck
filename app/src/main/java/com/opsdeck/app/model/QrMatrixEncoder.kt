package com.opsdeck.app.model

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

object QrMatrixEncoder {

    internal const val MAX_PAYLOAD_BYTES = 2953

    /**
     * Encodes [data] as a standards-compliant QR code and returns its module grid (row-major, true = dark),
     * without the quiet zone. Returns null when the payload is empty or exceeds QR capacity.
     */
    fun encode(data: String, errorCorrection: ErrorCorrectionLevel = ErrorCorrectionLevel.M): Array<BooleanArray>? {
        if (data.isEmpty() || data.toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES) return null
        return try {
            val qr = Encoder.encode(data, errorCorrection, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
            val matrix = qr.matrix
            Array(matrix.height) { y -> BooleanArray(matrix.width) { x -> matrix.get(x, y).toInt() == 1 } }
        } catch (e: Exception) {
            SafeLog.d("QrMatrixEncoder", "L19: ${e.javaClass.simpleName}")
            null
        }
    }
}
