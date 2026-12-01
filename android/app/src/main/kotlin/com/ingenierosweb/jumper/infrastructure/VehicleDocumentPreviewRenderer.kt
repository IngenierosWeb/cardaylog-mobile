package com.ingenierosweb.jumper.infrastructure

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File

internal data class VehicleDocumentPreview(val file: File, val name: String, val mimeType: String)
internal data class DocumentPreviewPage(val bitmap: Bitmap, val pages: Int)

internal fun renderDocumentPreview(document: VehicleDocumentPreview, page: Int): DocumentPreviewPage {
    if (document.mimeType == "application/pdf" || document.name.endsWith(".pdf", true)) {
        ParcelFileDescriptor.open(document.file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { pdf ->
                pdf.openPage(page.coerceIn(0, pdf.pageCount - 1)).use { source ->
                    val (width, height) = documentPreviewDimensions(source.width, source.height)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return DocumentPreviewPage(bitmap, pdf.pageCount)
                }
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(document.file.path, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 2400 || bounds.outHeight / sample > 2400) sample *= 2
    val bitmap = BitmapFactory.decodeFile(document.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: error("Imagen ilegible")
    val orientation = runCatching { ExifInterface(document.file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
        }
    }
    val oriented = if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { bitmap.recycle() }
    return DocumentPreviewPage(oriented, 1)
}

internal fun documentPreviewDimensions(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val areaScale = kotlin.math.sqrt(4_000_000.0 / (width.toDouble() * height))
    val scale = minOf(2.0, 1800.0 / width, 2400.0 / height, areaScale)
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}
