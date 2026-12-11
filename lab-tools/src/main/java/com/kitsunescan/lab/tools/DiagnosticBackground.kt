package com.kitsunescan.lab.tools

import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONObject
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes the recorded tile grid at a readable size. Magenta marks excluded tiles. */
fun writeBackgroundAnalysis(metadata: JSONObject, zip: ZipOutputStream) {
    val analysis = metadata.optJSONObject("image_state_analysis") ?: return
    val tiles = analysis.optJSONArray("background_tile_luma") ?: return
    val grid = analysis.getInt("background_grid_size")
    val tileSize = 16
    val edge = grid * tileSize
    val colors = IntArray(edge * edge) { i ->
        val tile = i / edge / tileSize * grid + i % edge / tileSize
        if (tiles.isNull(tile)) Color.MAGENTA else tiles.getInt(tile).let { Color.rgb(it, it, it) }
    }
    val bitmap = Bitmap.createBitmap(colors, edge, edge, Bitmap.Config.ARGB_8888)
    try {
        val name = analysis.getString("background_analysis_file")
        zip.putNextEntry(ZipEntry(name))
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) { "PNG 编码失败: $name" }
        zip.closeEntry()
    } finally {
        bitmap.recycle()
    }
}
