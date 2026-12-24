package dev.kyungmin.watchcoach.core

/**
 * The watch's wall clock minus the phone's, from one request and reply. Every absolute time crossing the link is
 * stamped on one clock and counted down on the other, so the watch converts them; the phone only answers.
 */
object WallClockProbe {
    /** An older peer ignores both paths, and nothing is converted. */
    const val PATH_REQUEST = "/watchcoach/time-request"
    const val PATH_REPLY = "/watchcoach/time-reply"

    data class Sample(val offsetMs: Long, val roundTripMs: Long)

    /** [watchElapsedMs] is a clock that setting the time does not move. */
    fun request(watchElapsedMs: Long): String = "1|$watchElapsedMs"

    fun reply(request: String, phoneWallMs: Long): String? {
        val fields = request.split('|')
        val sent = fields.getOrNull(1)?.toLongOrNull()
        return if (fields.size == 2 && fields[0] == "1" && sent != null) "1|$sent|$phoneWallMs" else null
    }

    /** The phone read its clock somewhere inside the round trip; the middle is at most half of it away. */
    fun sample(reply: String, nowElapsedMs: Long, nowWallMs: Long): Sample? {
        val fields = reply.split('|')
        if (fields.size != 3 || fields[0] != "1") return null
        val sent = fields[1].toLongOrNull() ?: return null
        val phone = fields[2].toLongOrNull() ?: return null
        val roundTrip = nowElapsedMs - sent
        if (roundTrip < 0) return null
        return Sample(nowWallMs - roundTrip / 2 - phone, roundTrip)
    }
}
