package com.phoneeye.app.core

/**
 * A look at the screen taken ahead of time, so that a touch does not have to wait for one.
 * It counts only while the system has reported no change since the look began, and a touch
 * in between has had time to show its effect.
 */
class Ready<T : Any>(private val maxAge: Long = 3000, private val renew: Long = 1000, private val settle: Long = 100, private val quiet: Long = 300) {
    private class Look<T>(val began: Long, val events: Int, val value: T)
    @Volatile private var look: Look<T>? = null

    /** [events] must be read before the look begins, so that a change during the look spoils it. */
    fun put(began: Long, events: Int, value: T) { look = Look(began, events, value) }

    /** The look, unless the screen has reported a change since, it is old, or the last touch may still be taking effect. */
    fun get(now: Long, events: Int, touched: Long): T? = look?.takeIf { usable(it, now, events) && wait(it, now, touched) == 0L }?.value

    /** How long until [get] answers if nothing more happens, or null when a new look is needed. */
    fun soon(now: Long, events: Int, touched: Long): Long? = look?.takeIf { usable(it, now, events) }?.let { wait(it, now, touched) }

    /** Whether to look again now, before the look in hand grows too old. */
    fun due(now: Long, events: Int, touched: Long): Boolean =
        now >= touched + settle && look.let { it == null || it.events != events || now - it.began > renew }

    private fun usable(l: Look<T>, now: Long, events: Int) = l.events == events && now - l.began <= maxAge
    private fun wait(l: Look<T>, now: Long, touched: Long) = if (l.began >= touched + settle) 0 else (touched + quiet - now).coerceAtLeast(0)
}
