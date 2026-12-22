package com.group17.agent

import android.content.Context
import com.group17.agent.core.Walkthrough
import com.group17.agent.core.WalkthroughStore
import org.json.JSONObject
import java.io.File

/** Saved walkthroughs (D35) as one small JSON file in this app's private storage. */
class FileWalkthroughStore(private val file: File) : WalkthroughStore {
    private fun read(): LinkedHashMap<String, Walkthrough> {
        val out = LinkedHashMap<String, Walkthrough>()
        try {
            if (!file.exists()) return out
            val o = JSONObject(file.readText())
            for (k in o.keys()) out[k] = Walkthrough.fromJson(o.getJSONObject(k))
        } catch (_: Exception) { out.clear() }      // a damaged file is just an empty memory
        return out
    }

    private fun write(m: Map<String, Walkthrough>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v.toJson()) }
        file.writeText(o.toString())
    }

    @Synchronized override fun load(key: String) = read()[key]
    @Synchronized override fun save(key: String, w: Walkthrough) {
        val m = read()
        m.remove(key); m[key] = w
        while (m.size > MAX_SAVED) m.remove(m.keys.first())     // oldest goes first
        write(m)
    }
    @Synchronized override fun delete(key: String) { write(read().also { it.remove(key) }) }
    @Synchronized override fun clear() { file.delete() }
    @Synchronized override fun count() = read().size
    @Synchronized override fun all() = read().entries.map { it.key to it.value }

    companion object { const val MAX_SAVED = 30 }
}

object WalkthroughFiles {
    fun store(context: Context): WalkthroughStore =
        FileWalkthroughStore(File(context.filesDir, "walkthroughs.json"))
}
