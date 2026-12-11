package com.newoether.agora.sandbox

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Absolute offsets count UTF-8 bytes from the beginning of the merged stream, including evicted bytes. */
internal fun projectOutputPage(total: Long, retained: Int, offset: Long, limit: Int,
    read: (Int, Int) -> ByteArray): String {
    require(total >= retained && retained >= 0 && offset in 0..total && limit in 4..32768)
    val first = total - retained
    val start = maxOf(first, offset)
    val bytes = read((start - first).toInt(), minOf(total - start, limit + 1L).toInt())
    fun continuation(index: Int) = bytes[index].toInt() and 0xc0 == 0x80
    var from = 0
    while (from < bytes.size && continuation(from)) from++
    var end = minOf(limit, bytes.size)
    while (end > from && end < bytes.size && continuation(end)) end--
    return buildJsonObject {
        put("stream", "stdout+stderr")
        put("offset", start + from)
        put("next_offset", start + end)
        put("dropped_bytes", start + from - offset)
        put("total_bytes", total)
        put("has_more", start + end < total)
        put("text", String(bytes, from, end - from, Charsets.UTF_8))
    }.toString()
}
