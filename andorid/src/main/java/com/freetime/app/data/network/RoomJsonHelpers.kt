package com.freetime.app.data.network

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire helpers for the Rooms feature.
 *
 * The server speaks both the new ``room.*`` spelling and the legacy
 * ``channel.*`` spelling.  New keys always win when both are present.
 */
fun JSONObject.getRoomId(): String =
    optString("roomId").ifBlank { optString("channelId") }.ifBlank { optString("room_id") }
        .ifBlank { optString("channel_id") }

fun JSONObject.getRoomName(): String =
    optString("roomName").ifBlank { optString("channelName") }.ifBlank { optString("room_name") }
        .ifBlank { optString("channel_name") }

fun JSONObject.getRoomsArray(): JSONArray? =
    optJSONArray("rooms") ?: optJSONArray("channels")
