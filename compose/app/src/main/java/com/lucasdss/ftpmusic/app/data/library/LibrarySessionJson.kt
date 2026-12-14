package com.lucasdss.ftpmusic.app.data.library

import org.json.JSONArray
import org.json.JSONObject

data class LibraryPairStart(
    val id: String,
    val code: String,
    val expiresIn: Int,
    val pageUrl: String,
)

data class LibraryPairSession(
    val id: String,
    val status: String,
    val label: String,
    val lastSeen: String,
    val current: Boolean,
)

object LibrarySessionJson {
    fun parseStart(raw: String): LibraryPairStart {
        val o = JSONObject(raw)
        return LibraryPairStart(
            id = o.getString("id"),
            code = formatPairCode(o.getString("code")),
            expiresIn = o.optInt("expiresIn", 180),
            pageUrl = o.getString("pageUrl"),
        )
    }

    fun parseList(raw: String): List<LibraryPairSession> {
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(
                    LibraryPairSession(
                        id = o.getString("id"),
                        status = o.optString("status"),
                        label = o.optString("label"),
                        lastSeen = o.optString("lastSeen"),
                        current = o.optBoolean("current"),
                    ),
                )
            }
        }
    }

    fun parseError(raw: String): String {
        return try {
            JSONObject(raw).optString("error").ifBlank { raw }
        } catch (_: Exception) {
            raw
        }
    }

    fun formatPairCode(raw: String): String {
        val n = raw.replace("-", "").replace(" ", "").uppercase()
        if (n.length == 8) return "${n.take(4)}-${n.drop(4)}"
        return raw
    }
}
