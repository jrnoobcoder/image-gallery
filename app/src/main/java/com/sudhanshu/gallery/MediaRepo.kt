package com.sudhanshu.gallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

data class Img(
    val id: Long,
    val uri: Uri,
    val name: String,
    val album: String,
    val taken: Long,
    val added: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val isVideo: Boolean,
    val duration: Long
) {
    /** Unique across images and videos. */
    val key: String get() = (if (isVideo) "v" else "i") + id
}

object MediaRepo {

    /** Every image AND video on the device (all folders / SD card), newest first. */
    fun load(ctx: Context, trashed: Boolean): List<Img> =
        (query(ctx, false, trashed) + query(ctx, true, trashed)).sortedByDescending { it.added }

    private fun query(ctx: Context, video: Boolean, trashed: Boolean): List<Img> {
        val collection = if (video)
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

        val cols = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT
        )
        if (video) cols += MediaStore.MediaColumns.DURATION

        val args = Bundle().apply {
            putInt(
                MediaStore.QUERY_ARG_MATCH_TRASHED,
                if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE
            )
        }
        val out = ArrayList<Img>()
        ctx.contentResolver.query(collection, cols.toTypedArray(), args, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val iDur = if (video) c.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION) else -1
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val added = c.getLong(iAdded)
                val taken = c.getLong(iTaken).takeIf { it > 0 } ?: (added * 1000)
                out += Img(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    name = c.getString(iName) ?: if (video) "video" else "image",
                    album = c.getString(iBucket) ?: "Other",
                    taken = taken,
                    added = added,
                    size = c.getLong(iSize),
                    width = c.getInt(iW),
                    height = c.getInt(iH),
                    isVideo = video,
                    duration = if (iDur >= 0) c.getLong(iDur) else 0L
                )
            }
        }
        return out
    }

    /** Temporary delete: system Recycle bin (~30 days) / restore. */
    fun trash(ctx: Context, uris: List<Uri>, toTrash: Boolean): IntentSender =
        MediaStore.createTrashRequest(ctx.contentResolver, uris, toTrash).intentSender

    /** Permanent delete. */
    fun deleteForever(ctx: Context, uris: List<Uri>): IntentSender =
        MediaStore.createDeleteRequest(ctx.contentResolver, uris).intentSender
}
