package com.sudhanshu.gallery

import android.content.ContentResolver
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
    val size: Long
)

object MediaRepo {

    /** Loads every image on the device (all folders, SD card, WhatsApp, Downloads...). */
    fun load(ctx: Context, trashed: Boolean): List<Img> {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.SIZE
        )
        val args = Bundle().apply {
            putInt(
                MediaStore.QUERY_ARG_MATCH_TRASHED,
                if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE
            )
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Images.Media.DATE_ADDED)
            )
            putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            )
        }
        val out = ArrayList<Img>()
        ctx.contentResolver.query(collection, projection, args, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val iBucket = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val taken = c.getLong(iTaken).takeIf { it > 0 } ?: (c.getLong(iAdded) * 1000)
                out += Img(
                    id = id,
                    uri = android.content.ContentUris.withAppendedId(collection, id),
                    name = c.getString(iName) ?: "image",
                    album = c.getString(iBucket) ?: "Other",
                    taken = taken,
                    size = c.getLong(iSize)
                )
            }
        }
        return out
    }

    /** Temporary delete: moves to the system Recycle bin (kept ~30 days) or restores. */
    fun trash(ctx: Context, uris: List<Uri>, toTrash: Boolean): IntentSender =
        MediaStore.createTrashRequest(ctx.contentResolver, uris, toTrash).intentSender

    /** Permanent delete: removes the file from storage for good. */
    fun deleteForever(ctx: Context, uris: List<Uri>): IntentSender =
        MediaStore.createDeleteRequest(ctx.contentResolver, uris).intentSender
}
