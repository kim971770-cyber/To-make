package com.phoneeye.app.core

/**
 * A look at the screen taken ahead of time, so that a touch does not have to wait for one.
 *
 * A new or changed window always spoils it. Games report changed contents all the time, so after such a
 * report a look still counts while it is young: no older than looks taken for one touch often are when
 * that touch goes down. It must have begun after the last touch had time to show its effect, or, if
 * nothing at all was reported since, that time must have passed without news.
 */
class Ready<T : Any>(
    private val maxAge: Long = 3000, private val young: Long = 1000, private val settle: Long = 100, private val quiet: Long = 300,
) {
    private class Look<T>(val began: Long, val windows: Int, val contents: Int, val value: T)
    @Volatile private var look: Look<T>? = null

    /** The counts must be read before the look begins, so that a change during the look shows. */
    fun put(began: Long, windows: Int, contents: Int, value: T) { look = Look(began, windows, contents, value) }

    fun get(now: Long, windows: Int, contents: Int, touched: Long): T? =
        look?.takeIf { soon(it, now, windows, contents, touched) == 0L }?.value

    /** How long until [get] answers if nothing more happens, or null when a new look is needed. */
    fun soon(now: Long, windows: Int, contents: Int, touched: Long): Long? = look?.let { soon(it, now, windows, contents, touched) }

    /** Whether to look again now, before the look in hand grows too old. */
    fun due(now: Long, windows: Int, contents: Int, touched: Long): Boolean {
        if (now < touched + settle) return false
        val l = look ?: return true
        if (l.windows != windows) return true
        val still = l.contents == contents
        return now - l.began > (if (still) maxAge / 3 else young / 2) || !still && l.began < touched + settle
    }

    private fun soon(l: Look<T>, now: Long, windows: Int, contents: Int, touched: Long): Long? {
        val still = l.contents == contents
        return when {
            l.windows != windows || now - l.began > (if (still) maxAge else young) -> null
            l.began >= touched + settle -> 0
            still -> (touched + quiet - now).coerceAtLeast(0)
            else -> null
        }
    }
}
