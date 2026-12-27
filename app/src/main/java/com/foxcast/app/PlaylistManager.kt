package com.foxcast.app

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Channel(
    val name: String,
    val group: String,
    val url: String,
    val userAgent: String = "",
    val referer: String = ""
)

private class Row(val label: String, val onClick: () -> Unit, val onLong: (() -> Unit)? = null)

/** Gestore liste M3U e account Xtream: liste -> categorie -> canali. */
class PlaylistManager(
    private val activity: AppCompatActivity,
    private val onPlay: (SniffedMedia) -> Unit
) {
    private val prefs = activity.getSharedPreferences("foxcast_playlists", Context.MODE_PRIVATE)
    private val cache = HashMap<String, List<Channel>>()
    private val stack = mutableListOf<() -> Unit>()
    private val shown = mutableListOf<Row>()
    private var allRows: List<Row> = emptyList()

    private lateinit var dialog: Dialog
    private lateinit var title: TextView
    private lateinit var action: Button
    private lateinit var search: EditText
    private lateinit var adapter: ArrayAdapter<String>

    /** Chiamata all'avvio dell'app: riscarica tutte le liste salvate. */
    fun refreshAll() {
        val sources = objects("sources")
        Thread {
            var failed = 0
            for (src in sources) {
                val id = src.optString("id")
                val jobs: List<Pair<String, () -> List<Channel>>> = if (src.optBoolean("xtream")) {
                    listOf(
                        "${id}Canali in diretta" to { loadXtream(src, false) },
                        "${id}Film" to { loadXtream(src, true) }
                    )
                } else {
                    listOf(id to { download(src.optString("url")) { parseM3u(it) } })
                }
                for ((key, job) in jobs) {
                    val list = runCatching(job).getOrNull()
                    if (list.isNullOrEmpty()) failed++ else {
                        store(key, list)
                        activity.runOnUiThread { cache[key] = list }
                    }
                }
            }
            if (failed > 0) activity.runOnUiThread { toast("Alcune liste non sono state aggiornate") }
        }.start()
    }

    private fun file(key: String) = java.io.File(activity.filesDir, "list_${key.replace(' ', '_')}.json")

    private fun store(key: String, list: List<Channel>) {
        runCatching {
            val arr = JSONArray(list.map {
                JSONObject().put("n", it.name).put("g", it.group).put("u", it.url)
                    .put("a", it.userAgent).put("r", it.referer)
            })
            file(key).writeText(arr.toString())
        }
    }

    private fun restore(key: String): List<Channel>? = runCatching {
        val arr = JSONArray(file(key).readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Channel(o.optString("n"), o.optString("g"), o.optString("u"), o.optString("a"), o.optString("r"))
        }
    }.getOrNull()

    fun show() {
        dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F1115"))
            setPadding(24, 24, 24, 0)
        }
        val bar = LinearLayout(activity)
        val back = Button(activity).apply { text = "‹"; setOnClickListener { goBack() } }
        title = TextView(activity).apply {
            textSize = 17f
            setTextColor(Color.parseColor("#F59E0B"))
            setPadding(20, 0, 20, 0)
            maxLines = 1
        }
        action = Button(activity)
        bar.addView(back)
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(action)
        search = EditText(activity).apply {
            hint = "Cerca..."
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = filter()
            })
        }
        val list = ListView(activity)
        adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, ArrayList<String>())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ -> shown.getOrNull(i)?.onClick?.invoke() }
        list.setOnItemLongClickListener { _, _, i, _ ->
            val long = shown.getOrNull(i)?.onLong
            long?.invoke()
            long != null
        }
        root.addView(bar)
        root.addView(search)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(root)
        dialog.setOnKeyListener { _, key, event ->
            if (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                goBack()
                true
            } else key == KeyEvent.KEYCODE_BACK
        }
        stack.clear()
        open { showSources() }
        dialog.show()
    }

    private fun open(screen: () -> Unit) {
        stack.add(screen)
        search.setText("")
        screen()
    }

    private fun goBack() {
        if (stack.size <= 1) {
            dialog.dismiss()
            return
        }
        stack.removeAt(stack.lastIndex)
        search.setText("")
        stack.last().invoke()
    }

    private fun render(heading: String, rows: List<Row>, button: String? = null, onButton: () -> Unit = {}) {
        title.text = heading
        action.text = button ?: ""
        action.visibility = if (button == null) Button.GONE else Button.VISIBLE
        action.setOnClickListener { onButton() }
        allRows = rows
        filter()
    }

    private fun filter() {
        val q = search.text.toString().trim()
        shown.clear()
        shown.addAll(allRows.filter { it.label.contains(q, ignoreCase = true) })
        adapter.clear()
        adapter.addAll(shown.map { it.label })
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()

    // ---- Liste salvate ----

    private fun load(key: String): JSONArray =
        try { JSONArray(prefs.getString(key, "[]")) } catch (_: Exception) { JSONArray() }

    private fun save(key: String, items: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(items).toString()).apply()
    }

    private fun objects(key: String): MutableList<JSONObject> {
        val arr = load(key)
        return MutableList(arr.length()) { arr.getJSONObject(it) }
    }

    private fun showSources() {
        val rows = objects("sources").mapIndexed { i, src ->
            Row(src.optString("name"), { openSource(src) }, {
                AlertDialog.Builder(activity)
                    .setTitle(src.optString("name"))
                    .setPositiveButton("Elimina") { _, _ ->
                        val items = objects("sources")
                        items.removeAt(i)
                        val id = src.optString("id")
                        cache.keys.removeAll { it.startsWith(id) }
                        activity.filesDir.listFiles()?.filter { it.name.startsWith("list_$id") }?.forEach { it.delete() }
                        save("sources", items)
                        showSources()
                    }
                    .setNeutralButton("Aggiorna") { _, _ ->
                        cache.keys.removeAll { it.startsWith(src.optString("id")) }
                        toast("La lista verrà riscaricata")
                    }
                    .setNegativeButton("Annulla", null)
                    .show()
            })
        } + Row("★ Preferiti", { open { showChannels("Preferiti", favorites()) } })
        render("Le mie liste", rows, "+ Aggiungi") {
            AlertDialog.Builder(activity)
                .setItems(arrayOf("Link M3U / M3U8", "Account Xtream")) { _, which -> addSource(which == 1) }
                .show()
        }
    }

    private fun addSource(xtream: Boolean) {
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        fun field(label: String, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(activity).apply { hint = label; inputType = type; form.addView(this) }
        val uri = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val name = field("Nome")
        val url = field(if (xtream) "Server (http://host:porta)" else "Link della lista", uri)
        val user = if (xtream) field("Username", uri) else null
        val pass = if (xtream) field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) else null
        AlertDialog.Builder(activity)
            .setTitle(if (xtream) "Account Xtream" else "Lista M3U")
            .setView(form)
            .setPositiveButton("Salva") { _, _ ->
                var link = url.text.toString().trim()
                if (link.isEmpty()) return@setPositiveButton
                if (!link.startsWith("http", true)) link = "http://$link"
                val src = JSONObject()
                    .put("id", System.currentTimeMillis().toString())
                    .put("name", name.text.toString().trim().ifEmpty { "Lista" })
                    .put("url", link.trimEnd('/'))
                    .put("user", user?.text?.toString()?.trim() ?: "")
                    .put("pass", pass?.text?.toString()?.trim() ?: "")
                    .put("xtream", xtream)
                save("sources", objects("sources") + src)
                showSources()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun openSource(src: JSONObject) {
        val name = src.optString("name")
        if (!src.optBoolean("xtream")) {
            fetch(src.optString("id"), { download(src.optString("url")) { parseM3u(it) } }) { showCategories(name, it) }
            return
        }
        open {
            render(name, listOf("Canali in diretta" to false, "Film" to true).map { (label, movies) ->
                Row(label, {
                    fetch(src.optString("id") + label, { loadXtream(src, movies) }) { showCategories("$name · $label", it) }
                })
            })
        }
    }

    // ---- Scaricamento (in background) ----

    private fun fetch(key: String, job: () -> List<Channel>, then: (List<Channel>) -> Unit) {
        cache[key]?.let { list -> open { then(list) }; return }
        val wait = AlertDialog.Builder(activity).setMessage("Caricamento...").setCancelable(false).show()
        Thread {
            var offline = false
            var result = runCatching { job() }
            result.getOrNull()?.takeIf { it.isNotEmpty() }?.let { store(key, it) }
            if (result.isFailure) restore(key)?.let { offline = true; result = Result.success(it) }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                wait.dismiss()
                result.onSuccess { list ->
                    if (list.isEmpty()) toast("Nessun canale trovato") else {
                        if (offline) toast("Server non raggiungibile: uso la copia salvata") else cache[key] = list
                        if (dialog.isShowing) open { then(list) }
                    }
                }.onFailure {
                    // Il messaggio dell'eccezione puo' contenere il link con le credenziali
                    toast("Errore di caricamento: ${it.message?.takeIf { m -> m.startsWith("HTTP") } ?: it.javaClass.simpleName}")
                }
            }
        }.start()
    }

    private fun <T> download(url: String, read: (BufferedReader) -> T): T {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        try {
            if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use(read)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseM3u(reader: BufferedReader): List<Channel> {
        val out = ArrayList<Channel>()
        val attr = Regex("""([\w-]+)="([^"]*)"""")
        var name = ""
        var group = ""
        var ua = ""
        var ref = ""
        reader.forEachLine { raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.startsWith("#EXTINF", true) -> {
                    val attrs = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    group = attrs["group-title"].orEmpty()
                    // La virgola del nome e' la prima fuori dalle virgolette
                    name = attr.replace(line, "").substringAfter(",", "").trim()
                        .ifEmpty { attrs["tvg-name"].orEmpty() }
                }
                line.startsWith("#EXTGRP:", true) -> if (group.isEmpty()) group = line.substringAfter(":").trim()
                line.startsWith("#EXTVLCOPT:http-user-agent=", true) -> ua = line.substringAfter("=")
                line.startsWith("#EXTVLCOPT:http-referrer=", true) -> ref = line.substringAfter("=")
                line.startsWith("http", true) -> {
                    out.add(Channel(name.ifEmpty { "Canale ${out.size + 1}" }, group.ifEmpty { "Senza categoria" }, line, ua, ref))
                    name = ""; group = ""; ua = ""; ref = ""
                }
            }
        }
        return out
    }

    private fun loadXtream(src: JSONObject, movies: Boolean): List<Channel> {
        val base = src.optString("url")
        val user = URLEncoder.encode(src.optString("user"), "UTF-8")
        val pass = URLEncoder.encode(src.optString("pass"), "UTF-8")
        val api = "$base/player_api.php?username=$user&password=$pass&action="
        fun array(action: String) = JSONArray(download(api + action) { it.readText() })

        val kind = if (movies) "vod" else "live"
        val cats = array("get_${kind}_categories")
        val groups = (0 until cats.length()).map { cats.getJSONObject(it) }
            .associate { it.optString("category_id") to it.optString("category_name") }
        val streams = array("get_${kind}_streams")
        return (0 until streams.length()).map { i ->
            val s = streams.getJSONObject(i)
            val id = s.optString("stream_id")
            val path = if (movies) "movie/$user/$pass/$id.${s.optString("container_extension", "mp4")}"
                       else "live/$user/$pass/$id.ts"
            Channel(s.optString("name"), groups[s.optString("category_id")] ?: "Senza categoria", "$base/$path")
        }
    }

    // ---- Categorie, canali, preferiti ----

    private fun showCategories(heading: String, channels: List<Channel>) {
        val groups = channels.groupBy { it.group }
        val rows = listOf(Row("Tutti (${channels.size})", { open { showChannels(heading, channels) } })) +
            groups.map { (group, list) -> Row("$group (${list.size})", { open { showChannels(group, list) } }) }
        render(heading, rows)
    }

    private fun showChannels(heading: String, channels: List<Channel>) {
        render(heading, channels.map { ch ->
            Row(ch.name, { play(ch) }, { toggleFavorite(ch) })
        })
    }

    private fun favorites(): List<Channel> = objects("favorites").map {
        Channel(it.optString("name"), "Preferiti", it.optString("url"), it.optString("ua"), it.optString("ref"))
    }

    private fun toggleFavorite(ch: Channel) {
        val items = objects("favorites")
        val removed = items.removeAll { it.optString("url") == ch.url }
        if (!removed) items.add(
            JSONObject().put("name", ch.name).put("url", ch.url).put("ua", ch.userAgent).put("ref", ch.referer)
        )
        save("favorites", items)
        toast(if (removed) "Rimosso dai preferiti" else "Aggiunto ai preferiti")
        stack.lastOrNull()?.invoke()
    }

    private fun play(ch: Channel) {
        val path = ch.url.substringBefore('?')
        val last = path.substringAfterLast('/')
        // .ts oppure link stile Xtream senza estensione (.../utente/password/123)
        val isTs = path.endsWith(".ts", true) || (last.isNotEmpty() && last.all { it.isDigit() })
        onPlay(
            SniffedMedia(
                kind = "video", url = ch.url, referer = ch.referer, userAgent = ch.userAgent,
                format = if (isTs) "ts" else ""
            )
        )
        dialog.dismiss()
    }
}
