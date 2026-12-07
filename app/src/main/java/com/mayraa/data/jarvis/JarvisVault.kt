package com.mayraa.data.jarvis

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.mayraa.ui.browser.mcp.BrowserMcp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted login vault for the in-app browser.
 *
 * Everything is kept in one file, encrypted with an AES-256 key that lives in Android's Keystore (it never leaves the
 * phone and is not in the app's backup). The voice model can list the sites, fill a login form, or reveal an entry only
 * when the user explicitly confirms; the password is normally passed straight into the page by [fill], so it never has
 * to be spoken into the chat.
 */
object JarvisVault {
    private const val TAG = "JarvisVault"
    private const val KEY_ALIAS = "mayra_vault_key_v1"
    private const val FILE = "mayra-vault.json"
    private const val AAD = "com.mayraa.vault"

    private fun file(context: Context) = File(context.filesDir, FILE)

    // ------------------------------------------------------------------ crypto

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(AAD.toByteArray())
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("v", 1)
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(data, Base64.NO_WRAP))
            .toString()
    }

    private fun decrypt(blob: String): String {
        val o = JSONObject(blob)
        val iv = Base64.decode(o.getString("iv"), Base64.NO_WRAP)
        val data = Base64.decode(o.getString("data"), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(AAD.toByteArray())
        return String(cipher.doFinal(data), Charsets.UTF_8)
    }

    // ------------------------------------------------------------------ storage

    private class Store {
        var sites = JSONObject()
        var origin = ""
    }

    private fun load(context: Context): Store {
        val s = Store()
        val f = file(context)
        if (!f.exists()) return s
        return try {
            val plain = decrypt(f.readText())
            s.sites = JSONObject(plain).optJSONObject("sites") ?: JSONObject()
            s.origin = JSONObject(plain).optString("origin")
            s
        } catch (e: Exception) {
            Log.w(TAG, "vault could not be read: ${e.message}")
            try { f.renameTo(File(f.parentFile, "$FILE.broken-${System.currentTimeMillis()}")) } catch (_: Exception) {}
            s
        }
    }

    private fun save(context: Context, sites: JSONObject) {
        val plain = JSONObject().put("sites", sites).toString()
        file(context).writeText(encrypt(plain))
    }

    private fun siteKey(site: String): String {
        var s = site.trim().lowercase()
        s = s.removePrefix("https://").removePrefix("http://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        return s.removePrefix("www.")
    }

    private fun entryJson(e: JSONObject, withSecret: Boolean): JSONObject {
        val o = JSONObject()
            .put("site", e.optString("site"))
            .put("username", e.optString("username"))
            .put("notes", e.optString("notes"))
            .put("updated", e.optLong("updated"))
        if (withSecret) o.put("password", e.optString("password"))
        val fields = e.optJSONObject("fields")
        if (fields != null && fields.length() > 0) o.put("fields", fields)
        return o
    }

    // ------------------------------------------------------------------ autofill in the page

    /** JavaScript that fills the visible login form and any extra selectors; never throws on a missing field. */
    private fun fillScript(user: String, pass: String, fields: JSONObject?): String {
        val extra = fields?.toString() ?: "{}"
        val u = JSONObject.quote(user)
        val p = JSONObject.quote(pass)
        return """
        (() => {
          const user = $u, pass = $p, extra = $extra;
          const set = (el, v) => {
            if (!el) return false;
            el.focus();
            try {
              const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype :
                (el.tagName === 'SELECT' ? HTMLSelectElement.prototype : HTMLInputElement.prototype);
              const desc = Object.getOwnPropertyDescriptor(proto, 'value');
              if (desc && desc.set) desc.set.call(el, v); else el.value = v;
            } catch (e) { el.value = v; }
            el.dispatchEvent(new Event('input', { bubbles: true }));
            el.dispatchEvent(new Event('change', { bubbles: true }));
            return true;
          };
          const visible = el => el && el.offsetParent !== null && !el.disabled && !el.readOnly;
          let userFilled = false, passFilled = 0, extraFilled = 0;
          const passEls = [...document.querySelectorAll('input[type=password]')].filter(visible);
          for (const el of passEls) { if (set(el, pass)) passFilled++; }
          if (!userFilled) {
            const userEls = [...document.querySelectorAll(
              'input[type=email],input[autocomplete=username],input[name*=user i],input[name*=email i],input[name*=login i],' +
              'input[id*=user i],input[id*=email i],input[id*=login i],input[type=text],input[type=tel]'
            )].filter(visible);
            if (userEls.length && set(userEls[0], user)) userFilled = true;
          }
          for (const [sel, v] of Object.entries(extra || {})) {
            try { const el = document.querySelector(sel); if (el && set(el, v)) extraFilled++; } catch (e) {}
          }
          return { host: location.hostname, userFilled, passFilled, extraFilled };
        })()
        """.trimIndent()
    }

    private fun hostScript() = "location.hostname"

    private fun contentText(result: JSONObject): String {
        val content = result.optJSONArray("content") ?: return result.toString()
        if (content.length() == 0) return result.toString()
        return content.optJSONObject(0)?.optString("text").orEmpty()
    }

    private fun decodeString(text: String): String {
        val t = text.trim()
        return try {
            val v = org.json.JSONTokener(t).nextValue()
            if (v is String) v else t
        } catch (_: Exception) {
            t.trim('"')
        }
    }

    private suspend fun currentHost(context: Context, tabId: String?): String? {
        val args = JSONObject().put("script", hostScript())
        if (!tabId.isNullOrBlank()) args.put("tab_id", tabId)
        val r = runCatching { BrowserMcp.call(context, "browser_eval_js", args) }.getOrNull() ?: return null
        if (r.optBoolean("isError")) return null
        return decodeString(contentText(r)).takeIf { it.isNotBlank() && it != "null" }
    }

    // ------------------------------------------------------------------ tools

    fun handles(name: String) = name.startsWith("jarvis_vault_")

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type)
        put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) =
        JSONObject().apply {
            put("name", name)
            put("description", description)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("jarvis_vault_save",
            "Remember a login (or profile fields) for a website in the encrypted vault. The password is stored with a key in " +
                "Android's Keystore; it is never shown in the chat unless the user explicitly asks with confirm=true.",
            listOf("site"),
            "site" to prop("string", "Website host or URL, e.g. amazon.in"),
            "username" to prop("string", "Username or email"),
            "password" to prop("string", "Password (leave out to keep the saved one)"),
            "notes" to prop("string", "Anything else worth remembering"),
            "fields" to prop("string", "Extra fields as JSON: { \"CSS selector\": \"value\" }, e.g. { \"#phone\": \"98765…\" }")))
        put(tool("jarvis_vault_list", "List the sites saved in the encrypted login vault (usernames and notes, never passwords).", emptyList()))
        put(tool("jarvis_vault_fill",
            "Fill the login form of the current page (or another tab) from the vault, like a person typing. Works on the page's " +
                "own fields; the password goes straight into the page, so it never has to be spoken. Give site only when the " +
                "active page is not the one to fill.",
            emptyList(),
            "site" to prop("string", "Site key (default: the page's own host)"),
            "tab_id" to prop("string", "Browser tab (default: the active tab)")))
        put(tool("jarvis_vault_get",
            "Show one saved entry, including its password. Only after the user asked for it out loud (confirm=true); say the " +
                "password, then remind them it was stored in the encrypted vault.",
            listOf("site"), "site" to prop("string", "Site key"), "confirm" to prop("boolean", "The user explicitly asked to see it")))
        put(tool("jarvis_vault_delete", "Forget one site's saved login.", listOf("site"), "site" to prop("string", "Site key")))
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_vault_save" -> saveEntry(context, args)
                "jarvis_vault_list" -> listEntries(context)
                "jarvis_vault_fill" -> fill(context, args)
                "jarvis_vault_get" -> getEntry(context, args)
                "jarvis_vault_delete" -> deleteEntry(context, args)
                else -> err("Unknown vault tool $name")
            }
        } catch (e: Exception) {
            err("Vault failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ for other Jarvis modules

    /**
     * Saves an entry without going through the MCP dispatcher (train bookings keep the IRCTC login and the passenger
     * profiles here). Null values keep what was already stored; everything still goes through the same AES-GCM file.
     */
    suspend fun remember(
        context: Context,
        site: String,
        username: String? = null,
        password: String? = null,
        notes: String? = null,
        fields: JSONObject? = null
    ): JSONObject {
        val args = JSONObject().put("site", site)
        username?.let { args.put("username", it) }
        password?.let { args.put("password", it) }
        notes?.let { args.put("notes", it) }
        fields?.let { args.put("fields", it.toString()) }
        return saveEntry(context, args)
    }

    fun has(context: Context, site: String): Boolean = load(context).sites.optJSONObject(siteKey(site)) != null

    fun username(context: Context, site: String): String =
        load(context).sites.optJSONObject(siteKey(site))?.optString("username").orEmpty()

    fun notes(context: Context, site: String): String =
        load(context).sites.optJSONObject(siteKey(site))?.optString("notes").orEmpty()

    /** The stored password, for an in-app fill that must not pass the secret through the model. */
    fun secret(context: Context, site: String): String =
        load(context).sites.optJSONObject(siteKey(site))?.optString("password").orEmpty()

    private suspend fun saveEntry(context: Context, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val key = siteKey(args.optString("site"))
        if (key.isBlank()) return@withContext err("site is required")
        val store = load(context)
        val prev = store.sites.optJSONObject(key)
        val e = JSONObject()
            .put("site", key)
            .put("username", if (args.has("username")) args.optString("username") else prev?.optString("username").orEmpty())
            .put("password", if (args.has("password")) args.optString("password") else prev?.optString("password").orEmpty())
            .put("notes", if (args.has("notes")) args.optString("notes") else prev?.optString("notes").orEmpty())
            .put("updated", System.currentTimeMillis())
        val fields = args.optString("fields").trim()
        if (fields.isNotEmpty()) {
            val parsed = runCatching { JSONObject(fields) }.getOrNull()
            if (parsed != null) e.put("fields", parsed) else return@withContext err("fields must be a JSON object of selector → value")
        } else prev?.optJSONObject("fields")?.let { e.put("fields", it) }
        store.sites.put(key, e)
        save(context, store.sites)
        text("Saved $key${if (e.optString("username").isNotBlank()) " (${e.optString("username")})" else ""} in the encrypted vault.")
    }

    private fun listEntries(context: Context): JSONObject {
        val store = load(context)
        val arr = JSONArray()
        for (key in store.sites.keys()) {
            store.sites.optJSONObject(key)?.let { arr.put(entryJson(it, withSecret = false)) }
        }
        if (arr.length() == 0) return text("The vault is empty.")
        return text(arr.toString(2))
    }

    private fun getEntry(context: Context, args: JSONObject): JSONObject {
        val key = siteKey(args.optString("site"))
        val e = load(context).sites.optJSONObject(key) ?: return err("No vault entry for $key.")
        if (!args.optBoolean("confirm")) {
            return text("I have a saved login for $key (${e.optString("username")}). Say \"password dikhao\" or ask again with confirm to reveal it.")
        }
        return text(entryJson(e, withSecret = true).toString(2))
    }

    private fun deleteEntry(context: Context, args: JSONObject): JSONObject {
        val key = siteKey(args.optString("site"))
        val store = load(context)
        if (store.sites.optJSONObject(key) == null) return err("No vault entry for $key.")
        store.sites.remove(key)
        save(context, store.sites)
        return text("Forgot the login for $key.")
    }

    private suspend fun fill(context: Context, args: JSONObject): JSONObject {
        val tabId = args.optString("tab_id").ifBlank { null }
        val key = siteKey(args.optString("site")).ifBlank { currentHost(context, tabId)?.let { siteKey(it) } ?: "" }
        if (key.isBlank()) return err("Could not tell which site this is. Give site.")
        val store = load(context)
        val e = store.sites.optJSONObject(key) ?: return err("No saved login for $key. Save it first with jarvis_vault_save.")
        val user = e.optString("username")
        val pass = e.optString("password")
        if (user.isBlank() && pass.isBlank() && e.optJSONObject("fields") == null) return err("The entry for $key has nothing to fill.")
        val script = fillScript(user, pass, e.optJSONObject("fields"))
        val call = JSONObject().put("script", script)
        if (tabId != null) call.put("tab_id", tabId)
        val r = BrowserMcp.call(context, "browser_eval_js", call)
        if (r.optBoolean("isError")) return err("Could not fill the page: ${contentText(r).take(300)}")
        val outcome = contentText(r).trim()
        return text("Filled the $key login from the vault. The page reported: $outcome")
    }

    // ------------------------------------------------------------------ helpers

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}
