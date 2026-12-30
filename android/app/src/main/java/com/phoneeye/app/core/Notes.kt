package com.phoneeye.app.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * What went wrong in each app and what to do instead. Claude writes and reads it like a pupil's book of mistakes;
 * nothing here changes how the app behaves by itself.
 */
class Notes(private val load: () -> String, private val save: (String) -> Unit) {
    data class Note(val id: Int, val wrong: String, val better: String, val times: Int) {
        override fun toString() = "[$id] 잘못: $wrong → 다음엔: $better" + if (times > 1) " (${times}번 틀림)" else ""
    }

    private fun all(): JSONObject = runCatching { JSONObject(load()) }.getOrDefault(JSONObject())

    @Synchronized fun of(app: String): List<Note> {
        val a = all().optJSONArray(app) ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Note(it.getInt("id"), it.getString("wrong"), it.getString("better"), it.optInt("times", 1)) }
    }

    /** The apps that have notes. */
    @Synchronized fun apps(): List<String> = all().keys().asSequence().sorted().toList()

    @Synchronized fun add(app: String, wrong: String, better: String): Note {
        val old = of(app)
        require(old.size < MOST) { "이 앱의 오답노트가 ${MOST}개로 가득 찼습니다. 비슷한 것을 합치거나 필요 없는 것을 지우세요." }
        val n = Note((old.maxOfOrNull { it.id } ?: 0) + 1, clean(wrong, "wrong"), clean(better, "better"), 1)
        put(app, old + n)
        return n
    }

    /** Changes a note; [again] counts that the same mistake was made once more. */
    @Synchronized fun change(app: String, id: Int, wrong: String?, better: String?, again: Boolean): Note {
        val old = of(app)
        val was = old.find { it.id == id } ?: throw IllegalArgumentException("[$id] 오답노트가 없습니다.")
        val n = Note(id, wrong?.let { clean(it, "wrong") } ?: was.wrong, better?.let { clean(it, "better") } ?: was.better, was.times + if (again) 1 else 0)
        put(app, old.map { if (it.id == id) n else it })
        return n
    }

    @Synchronized fun remove(app: String, id: Int) {
        val old = of(app)
        require(old.any { it.id == id }) { "[$id] 오답노트가 없습니다." }
        put(app, old.filter { it.id != id })
    }

    @Synchronized fun clear() = save("{}")

    private fun put(app: String, notes: List<Note>) {
        val o = all()
        if (notes.isEmpty()) o.remove(app)
        else o.put(app, JSONArray().apply { for (n in notes) put(JSONObject().put("id", n.id).put("wrong", n.wrong).put("better", n.better).put("times", n.times)) })
        save(o.toString())
    }

    private fun clean(s: String, field: String): String {
        val t = s.trim().replace(Regex("\\s+"), " ")
        require(t.isNotEmpty()) { "$field 가 비었습니다." }
        require(t.length <= LONG) { "$field 가 너무 깁니다. ${LONG}자 안으로 줄이세요." }
        return t
    }

    companion object {
        const val MOST = 30
        const val LONG = 300
    }
}
