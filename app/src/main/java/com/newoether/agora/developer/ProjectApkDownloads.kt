package com.newoether.agora.developer

import android.content.ContentResolver
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import org.json.JSONObject

@RequiresApi(29)
internal object ProjectApkDownloads {
    fun publish(resolver: ContentResolver, source: File, sha: String, checkActive: () -> Unit): String {
        val directory = "${Environment.DIRECTORY_DOWNLOADS}/Agora Developer"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "agora-${sha.take(16)}.apk")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        checkActive()
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "Cannot create APK in Downloads" }
        var published = false
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output ->
                source.inputStream().use { input ->
                    check(ProjectApkArtifact.copyBounded(input, output, source.length()) == source.length())
                }
            }
            val hash = checkNotNull(resolver.openInputStream(uri)).use { ProjectApkArtifact.sha256(it) }
            check(hash == sha) { "Exported APK checksum mismatch" }
            checkActive()
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1) { "Downloads did not publish APK" }
            published = true
            return JSONObject().put("uri", uri.toString()).put("directory", directory)
                .put("size", source.length()).put("sha256", hash).put("signature_verified", false).toString()
        } finally {
            if (!published) resolver.delete(uri, null, null)
        }
    }
}
