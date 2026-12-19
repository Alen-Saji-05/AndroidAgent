package com.group17.agent.core

import java.text.Normalizer

/*
 * Contacts (D34): find the person a command names, on the phone. Port of
 * memory/contacts.py — same rules, same scores.
 *
 * The address book never goes to a model. This only decides who "call mom" means;
 * the planner is told the chosen NAME, and the number is shown to the user alone, on
 * the approval step. An ambiguous name returns every candidate so the user chooses.
 */

data class Contact(val name: String, val numbers: List<String> = emptyList()) {
    /** Name and number(s), for the approval step. Never for a prompt. */
    fun shown(): String {
        val nums = numbers.take(2).joinToString(" / ")
        return if (nums.isEmpty()) name else "$name · $nums"
    }
}

enum class ResolutionKind { NONE, ONE, AMBIGUOUS }

data class Resolution(val kind: ResolutionKind, val contacts: List<Contact> = emptyList()) {
    val contact: Contact? get() = if (kind == ResolutionKind.ONE) contacts.first() else null
}

private val INTENT = Regex(
    "\\b(call|calling|dial|dialing|ring|phone|message|messaging|text|texting|sms|whatsapp|" +
        "email|e-mail|mail|send|ping|tell|contact)\\b", RegexOption.IGNORE_CASE)
private val REACH_STEP = Regex(
    "\\b(call|calling|dial|dialing|ring|send|sending|share|forward)\\b", RegexOption.IGNORE_CASE)

private val IGNORE = ("a an the and or to of for in on at with my me i please it is this that " +
    "call calling dial dialing ring phone message messaging text texting sms whatsapp email mail " +
    "send ping tell contact him her them now up open app").split(" ").toSet()

/** Lower-case word tokens with accents removed. */
fun normalise(text: String?): List<String> {
    val s = Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFKD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .lowercase()
    return Regex("[a-z0-9]+").findAll(s).map { it.value }.toList()
}

fun hasContactIntent(goal: String) = INTENT.containsMatchIn(goal)

/** True for a subgoal that places a call or sends something to a person. */
fun isReachingStep(description: String) = REACH_STEP.containsMatchIn(description)

private fun withinOneEdit(a: String, b: String): Boolean {
    if (a == b) return true
    if (kotlin.math.abs(a.length - b.length) > 1) return false
    if (a.length == b.length) return a.indices.count { a[it] != b[it] } <= 1
    val (short, long) = if (a.length < b.length) a to b else b to a
    var i = 0; var j = 0; var diff = 0
    while (i < short.length && j < long.length) {
        if (short[i] == long[j]) i++ else { diff++; if (diff > 1) return false }
        j++
    }
    return true
}

private fun containsRun(words: List<String>, run: List<String>): Boolean {
    if (run.isEmpty()) return false
    return (0..words.size - run.size).any { i -> words.subList(i, i + run.size) == run }
}

class ContactBook(contacts: List<Contact>, aliases: Map<String, String> = emptyMap()) {
    val contacts: List<Contact>
    /** alias phrase -> the contact name it stands for (set by the user, never inferred) */
    private val aliases: Map<String, String>

    init {
        val merged = LinkedHashMap<String, Contact>()
        for (c in contacts) {
            val key = normalise(c.name).joinToString(" ")
            if (key.isEmpty()) continue
            val m = merged.getOrPut(key) { Contact(c.name, emptyList()) }
            merged[key] = m.copy(numbers = m.numbers + c.numbers.filter { it.isNotEmpty() && it !in m.numbers })
        }
        this.contacts = merged.values.toList()
        this.aliases = aliases.mapNotNull { (a, n) ->
            val na = normalise(a).joinToString(" "); val nn = normalise(n).joinToString(" ")
            if (na.isEmpty() || nn.isEmpty()) null else na to nn
        }.toMap()
    }

    val size get() = contacts.size

    /** Who does [goal] mean? Empty unless the goal is about reaching someone. */
    fun resolve(goal: String): Resolution {
        if (!hasContactIntent(goal)) return Resolution(ResolutionKind.NONE)
        val words = normalise(goal)
        val scored = contacts.map { score(it, words) to it }.filter { it.first > 0 }
        if (scored.isEmpty()) return Resolution(ResolutionKind.NONE)
        val best = scored.maxOf { it.first }
        val top = scored.filter { it.first == best }.map { it.second }
        return Resolution(if (top.size == 1) ResolutionKind.ONE else ResolutionKind.AMBIGUOUS, top)
    }

    private fun score(c: Contact, words: List<String>): Int {
        val name = normalise(c.name)
        val key = name.joinToString(" ")
        for ((alias, target) in aliases) {
            if (target == key && containsRun(words, alias.split(" "))) return 100
        }
        if (containsRun(words, name)) return 90 + name.size
        val usable = name.filter { it.length >= 3 && it !in IGNORE }
        val goalWords = words.filter { it.length >= 3 && it !in IGNORE }
        if (usable.any { it in goalWords }) return 50
        if (usable.any { t -> t.length >= 5 && goalWords.any { w -> w.length >= 5 && withinOneEdit(t, w) } }) return 40
        return 0
    }
}
