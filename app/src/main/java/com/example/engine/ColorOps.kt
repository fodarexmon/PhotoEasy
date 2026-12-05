package com.example.engine

import android.graphics.Bitmap

object ColorOps {
    /** [src] with R, G and B inverted (Photoshop's Invert, Ctrl+I); alpha is kept. */
    fun inverted(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            src.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) row[x] = row[x] xor 0x00FFFFFF
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        return out
    }
}
