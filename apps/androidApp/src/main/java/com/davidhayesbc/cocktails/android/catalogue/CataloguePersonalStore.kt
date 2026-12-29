package com.davidhayesbc.cocktails.android.catalogue

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class CatalogueNote(val id: String, val member: String, val home: String, val text: String, val rating: Int?, val made: Boolean, val at: Long)

/** Private catalogue overlays belong to household members, not the pack.
 * Stable formulation/family IDs are persisted verbatim. Replacing/removing a pack never prunes them. */
internal class CataloguePersonalStore(context: Context) {
    private val preferences = context.getSharedPreferences("catalogue_personal_v1", Context.MODE_PRIVATE)
    private fun key(type: String, id: String, member: String = "") = "$type." + digest("$id\u0000$member".toByteArray())
    private fun objectFor(key: String): JSONObject? = preferences.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun isFavorite(family: String, member: String): Boolean = objectFor(key("favorite", family, member))?.optBoolean("favorite") == true
    fun setFavorite(family: String, member: String, favorite: Boolean) {
        val json = JSONObject().put("family", family).put("member", member).put("favorite", favorite)
        preferences.edit().putString(key("favorite", family, member), json.toString()).apply()
    }

    fun links(): Map<String, String> = preferences.all.filterKeys { it.startsWith("link.") }.values.mapNotNull {
        runCatching { JSONObject(it as String).let { row -> row.getString("personal") to row.getString("catalogue") } }.getOrNull()
    }.toMap()

    fun link(personal: String, catalogue: String?) {
        val edit = preferences.edit()
        val key = key("link", personal)
        if (catalogue == null) edit.remove(key) else edit.putString(key, JSONObject().put("personal", personal).put("catalogue", catalogue).toString())
        edit.apply()
    }

    fun notes(formula: String): List<CatalogueNote> {
        val array = objectFor(key("notes", formula))?.optJSONArray("notes") ?: return emptyList()
        return List(array.length()) { i -> array.getJSONObject(i) }.mapNotNull { row ->
            runCatching { CatalogueNote(row.getString("id"), row.getString("member"), row.getString("home"),
                row.getString("text"), row.optInt("rating").takeIf { it in 1..5 }, row.optBoolean("made"), row.getLong("at")) }.getOrNull()
        }.sortedByDescending { it.at }
    }

    fun addNote(formula: String, member: String, home: String, text: String, rating: Int?, made: Boolean, at: Long) {
        val key = key("notes", formula)
        val old = objectFor(key)?.optJSONArray("notes") ?: JSONArray()
        old.put(JSONObject().put("id", UUID.randomUUID().toString()).put("member", member).put("home", home)
            .put("text", text).put("rating", rating ?: JSONObject.NULL).put("made", made).put("at", at))
        preferences.edit().putString(key, JSONObject().put("formula", formula).put("notes", old).toString()).apply()
    }

    // Only the personal records; no catalogue data or connection credentials are exported.
    fun export(): JSONObject = JSONObject().put("version", 1).put("records", JSONArray().apply {
        preferences.all.toSortedMap().forEach { (key, value) ->
            if (key.startsWith("notes.") || key.startsWith("favorite.") || key.startsWith("link."))
                runCatching { put(JSONObject(value as String)) }
        }
    })

    /** Check the entire extension during import preview; nothing is written until apply. */
    fun validate(snapshot: JSONObject) {
        require(snapshot.optInt("version") == 1) { "Unsupported catalogue personal data version." }
        val rows = snapshot.getJSONArray("records")
        require(rows.length() <= 10000)
        val keys = mutableSetOf<String>()
        fun id(row: JSONObject, field: String) = row.getString(field).also { require(it.isNotBlank() && it.length <= 512) }
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val recordKey = when {
                row.has("formula") -> {
                    val formula = id(row, "formula")
                    val notes = row.getJSONArray("notes")
                    require(notes.length() <= 10000)
                    val noteIds = mutableSetOf<String>()
                    for (j in 0 until notes.length()) {
                        val note = notes.getJSONObject(j)
                        require(noteIds.add(id(note, "id")))
                        require(note.getString("member").length <= 512 && note.getString("home").length <= 512)
                        require(note.getString("text").length <= 8000)
                        require(note.getLong("at") >= 0)
                        note.getBoolean("made")
                        if (!note.isNull("rating")) require(note.getInt("rating") in 1..5)
                    }
                    key("notes", formula)
                }
                row.has("family") && row.has("member") -> {
                    row.getBoolean("favorite")
                    key("favorite", id(row, "family"), row.getString("member").also { require(it.length <= 512) })
                }
                row.has("personal") && row.has("catalogue") -> {
                    id(row, "catalogue")
                    key("link", id(row, "personal"))
                }
                else -> error("Invalid catalogue personal record.")
            }
            require(keys.add(recordKey))
        }
    }

    /** Non-destructive merge; existing local favorites/links win on conflict, note IDs deduplicate. */
    fun restore(snapshot: JSONObject) {
        validate(snapshot)
        val rows = snapshot.getJSONArray("records")
        val edit = preferences.edit()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            when {
                row.has("formula") -> {
                    val formula = row.getString("formula")
                    val key = key("notes", formula)
                    val prior = objectFor(key)?.optJSONArray("notes") ?: JSONArray()
                    val ids = (0 until prior.length()).map { prior.getJSONObject(it).getString("id") }.toMutableSet()
                    val incoming = row.getJSONArray("notes")
                    for (j in 0 until incoming.length()) {
                        val note = incoming.getJSONObject(j)
                        if (ids.add(note.getString("id"))) prior.put(note)
                    }
                    edit.putString(key, JSONObject().put("formula", formula).put("notes", prior).toString())
                }
                row.has("family") && row.has("member") -> {
                    val key = key("favorite", row.getString("family"), row.getString("member"))
                    if (!preferences.contains(key)) edit.putString(key, row.toString())
                }
                row.has("personal") && row.has("catalogue") -> {
                    val key = key("link", row.getString("personal"))
                    if (!preferences.contains(key)) edit.putString(key, row.toString())
                }
            }
        }
        edit.apply()
    }

    /** Even retired formulations remain visible and exportable without title matching. */
    fun savedFormulations(): Set<String> = preferences.all.filterKeys { it.startsWith("notes.") }.values.mapNotNull {
        runCatching { JSONObject(it as String).getString("formula") }.getOrNull()
    }.toSet()
}
