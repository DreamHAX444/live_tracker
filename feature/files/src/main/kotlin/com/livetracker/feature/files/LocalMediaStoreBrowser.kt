package com.livetracker.feature.files

import android.content.ContentResolver
import android.provider.MediaStore
import com.livetracker.core.domain.files.FileTransferPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Recent-first paginated MediaStore browser (50/page, DATE_MODIFIED DESC) running strictly
 * off the main thread (`Dispatchers.IO`).
 */
class LocalMediaStoreBrowser(
    private val contentResolver: ContentResolver,
) {
    suspend fun queryPage(
        offset: Int,
        limit: Int = FileTransferPolicy.PAGE_SIZE,
    ): PagedFilesResult =
        withContext(Dispatchers.IO) {
            val safeLimit = limit.coerceIn(1, FileTransferPolicy.PAGE_SIZE)
            val safeOffset = offset.coerceAtLeast(0)
            val projection =
                arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.MIME_TYPE,
                    MediaStore.Files.FileColumns.DATE_MODIFIED,
                )
            val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            val items = mutableListOf<RemoteFileItem>()
            var hasMore = false

            contentResolver
                .query(
                    MediaStore.Files.getContentUri("external"),
                    projection,
                    null,
                    null,
                    sortOrder,
                )?.use { cursor ->
                    if (cursor.moveToPosition(safeOffset)) {
                        val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                        val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                        val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                        val modIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)

                        while (items.size < safeLimit) {
                            val size = cursor.getLong(sizeIdx)
                            if (size > 0L) {
                                items.add(
                                    RemoteFileItem(
                                        id = cursor.getLong(idIdx).toString(),
                                        name = cursor.getString(nameIdx) ?: "file",
                                        sizeBytes = size,
                                        mimeType = cursor.getString(mimeIdx) ?: "application/octet-stream",
                                        modifiedAtEpochSeconds = cursor.getLong(modIdx),
                                    ),
                                )
                            }
                            if (!cursor.moveToNext()) break
                        }
                        hasMore = !cursor.isAfterLast
                    }
                }

            PagedFilesResult(
                items = items,
                offset = safeOffset,
                hasMore = hasMore,
            )
        }
}
