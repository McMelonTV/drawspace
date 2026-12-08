package space.owork.draw

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import space.owork.draw.engine.PdfSourceInfo
import space.owork.draw.renderer.PdfFileTools
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal data class StagedPdf(
    val title: String,
    val stagedFile: File,
    val sourceInfo: PdfSourceInfo,
)

/**
 * Copies a user-selected `content://` PDF into a temporary local file and inspects its page geometry
 * with Android's native [android.graphics.pdf.PdfRenderer].
 */
internal object PdfImportHelper {

    fun stagePdfFromUri(
        context: Context,
        uri: Uri,
        stagingDir: File,
    ): StagedPdf {
        stagingDir.mkdirs()
        val displayName = resolveDisplayName(context, uri)
        val title = displayName
            .replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { "Imported PDF" }

        val stagedFile = File.createTempFile("import_", ".pdf", stagingDir)
        try {
            val bytesCopied = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(stagedFile).use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024).also {
                        output.flush()
                    }
                }
            } ?: throw IOException("Could not read selected PDF")

            if (bytesCopied <= 0L) {
                throw IOException("Selected PDF file is empty")
            }

            val pageSizesPt = PdfFileTools.inspectPageSizesPt(stagedFile)
            val sourceInfo = PdfSourceInfo.buildVerticalLayout(
                originalFileName = displayName,
                pageSizesPt = pageSizesPt,
            )
            return StagedPdf(
                title = title,
                stagedFile = stagedFile,
                sourceInfo = sourceInfo,
            )
        } catch (t: Throwable) {
            stagedFile.delete()
            throw t
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)?.trim()
                        if (!name.isNullOrEmpty()) return name
                    }
                }
            }
        }
        val segment = uri.lastPathSegment?.substringAfterLast('/')?.trim()
        return if (!segment.isNullOrEmpty()) segment else "document.pdf"
    }
}
