package com.group17.agent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import com.group17.agent.core.Contact
import com.group17.agent.core.ContactBook

/**
 * Reads the phone's contacts so a command like "call Mom" can be matched on the phone (D34).
 * Nothing here leaves the device: the result goes to [ContactBook], which only ever tells
 * the planner a chosen name. Off unless the user turned it on and granted the permission.
 */
object ContactsRepository {

    fun granted(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Contacts + the user's own aliases, or null when contacts are off / not permitted. */
    fun book(context: Context): ContactBook? {
        val s = Settings(context)
        if (!s.contactsEnabled || !granted(context)) return null
        return ContactBook(read(context), parseAliases(s.contactAliases))
    }

    private fun read(context: Context): List<Contact> {
        val out = mutableListOf<Contact>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0)?.trim().orEmpty()
                    val number = c.getString(1)?.filter { it.isDigit() || it == '+' }.orEmpty()
                    if (name.isNotEmpty() && number.isNotEmpty()) out += Contact(name, listOf(number))
                }
            }
        }   // a refused or failing query just means no contacts: the agent still works
        return out
    }

    /** "mom = Mother Name" per line: the user's own nicknames, never inferred. */
    fun parseAliases(text: String): Map<String, String> =
        text.lineSequence().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.toMap()
}
