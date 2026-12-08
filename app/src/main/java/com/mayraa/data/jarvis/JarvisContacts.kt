package com.mayraa.data.jarvis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/**
 * Spoken names to phone numbers, for calling and for WhatsApp.
 *
 * A best match wins: the name alone, then a first name ("Ravi" for "Ravi Sharma"); that one is only used when it fits
 * exactly one contact, so a common name never writes to a stranger.
 */
object JarvisContacts {

    data class Match(val name: String, val number: String)

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Useful characters of a number (a leading + is kept; spaces, dashes and brackets are dropped). */
    fun normalize(number: String): String {
        val trimmed = number.trim()
        val plus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (plus) "+$digits" else digits
    }

    /** True when the text already looks like a phone number rather than a name. */
    fun looksLikeNumber(text: String): Boolean {
        val digits = text.count { it.isDigit() }
        return digits >= 5 && text.filter { it.isDigit() || it == '+' || it == ' ' || it == '-' || it == '(' || it == ')' }.length == text.trim().length
    }

    /** Every contact number whose display name matches [name] (exact, first name, then containing). */
    fun matches(context: Context, name: String): List<Match> {
        if (!hasPermission(context)) return emptyList()
        val needle = name.lowercase().trim()
        if (needle.isEmpty()) return emptyList()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val out = ArrayList<Match>()
        runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                val nameCol = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberCol = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext() && out.size < 1000) {
                    val display = c.getString(nameCol)?.trim().orEmpty()
                    val number = c.getString(numberCol)?.trim().orEmpty()
                    if (display.isNotBlank() && number.isNotBlank()) out += Match(display, number)
                }
            }
        }
        if (out.isEmpty()) return emptyList()
        val exact = out.filter { it.name.equals(name, ignoreCase = true) }
        if (exact.isNotEmpty()) return exact
        val starts = out.filter { it.name.lowercase().startsWith("$needle ") }
        if (starts.isNotEmpty()) return starts
        return out.filter { it.name.lowercase().contains(needle) }
    }

    /** The one number for [name], or null when there is no match or the match is ambiguous. */
    fun resolve(context: Context, name: String): Match? {
        val found = matches(context, name)
        val numbers = found.map { normalize(it.number) }.filter { it.isNotBlank() }.distinct()
        return if (numbers.size == 1) Match(found.first().name, numbers.first()) else null
    }

    /** The saved contact for a caller's [number], or null when the number is not in the contacts. */
    fun lookupNumber(context: Context, number: String): Match? {
        if (!hasPermission(context)) return null
        val normalized = normalize(number)
        if (normalized.isBlank()) return null
        val uri = android.net.Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            android.net.Uri.encode(normalized)
        )
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return null
                val name = c.getString(0)?.trim().orEmpty()
                if (name.isBlank()) null else Match(name, normalized)
            }
        }.getOrNull()
    }
}
