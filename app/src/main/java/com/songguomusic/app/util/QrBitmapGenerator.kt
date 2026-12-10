package com.songguomusic.app.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

object QrBitmapGenerator {
    fun writePng(content: String, output: java.io.OutputStream, size: Int = 512) {
        val bitmap = generate(content, size)
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "二维码图片保存失败" }
        } finally { bitmap.recycle() }
    }

    fun generate(content: String, size: Int = 512): Bitmap {
        require(size in 64..2048)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix[i % matrix.width, i / matrix.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }
}
