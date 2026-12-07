package com.mayraa.data.jarvis

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Train-ticket help for the voice assistant.
 *
 * The actual booking happens in IRCTC inside Mayra's own browser. This object does the parts that are easy to get
 * wrong by voice: it validates the journey, turns "kal" or "13-05-2026" into a real date, builds the next dates to
 * check when the first one has no seats, fixes the class order (Sleeper first, then 3A and 2A), and keeps the IRCTC
 * login and passenger profiles in the encrypted vault.
 *
 * It never pays, never enters a card or UPI detail and never reads an OTP: those steps are always the user's.
 */
object JarvisTrain {
    private const val IRCTC_SITE = "irctc.co.in"
    private const val PASSENGER_SITE = "irctc-passengers"
    private const val IRCTC_URL = "https://www.irctc.co.in/nget/train-search"
    private const val CONFIRMTKT_URL = "https://www.confirmtkt.com/"
    private const val ERAIL_URL = "https://erail.in/trains-between-stations"
    private const val RAIL_CONNECT_PACKAGE = "cris.org.in.prs.ima"
    private const val RAIL_CONNECT_URL = "https://play.google.com/store/apps/details?id=cris.org.in.prs.ima"
    private const val MAX_PASSENGERS = 6
    private const val ARP_DAYS = 60

    private val classLabels = linkedMapOf(
        "SL" to "Sleeper",
        "3A" to "AC 3 Tier",
        "2A" to "AC 2 Tier",
        "1A" to "AC First Class",
        "3E" to "AC 3 Economy",
        "CC" to "AC Chair Car",
        "EC" to "Executive Chair Car",
        "2S" to "Second Sitting"
    )
    private val defaultClasses = listOf("SL", "3A", "2A")
    private val berths = setOf("LB", "MB", "UB", "SL", "SU", "WS")

    fun handles(name: String) = name.startsWith("jarvis_train_")

    // ------------------------------------------------------------------ tools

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
        put(tool("jarvis_train_plan",
            "First step for any train ticket: validate the journey and date, work out the next dates to check when the " +
                "first one has no seats, fix the class order (SL default, then 3A and 2A) and open IRCTC in Mayra's browser. " +
                "It does not book and does not pay. Ask the user for from, to, date and passengers first.",
            listOf("from", "to"),
            "from" to prop("string", "From station, as the user said it (name or code)"),
            "to" to prop("string", "To station, as the user said it (name or code)"),
            "date" to prop("string", "Travel date: yyyy-MM-dd, dd-MM-yyyy, today or tomorrow (default: tomorrow)"),
            "passengers" to prop("integer", "How many passengers, 1-6 (default 1)"),
            "classes" to prop("string", "Comma list. Default \"SL,3A,2A\": Sleeper first, but always report 3A and 2A too."),
            "next_days" to prop("integer", "How many following dates to check when the first has no seats, 0-6 (default 3)"),
            "quota" to prop("string", "IRCTC quota (default GN; TQ for Tatkal)"),
            "site" to prop("string", "Which route to open", listOf("irctc", "app", "confirmtkt", "erail")),
            "open" to prop("boolean", "Open the site in Mayra's browser now (default true)")))
        put(tool("jarvis_train_login",
            "The IRCTC login, kept in the encrypted vault. save stores the username and password (never shown again), " +
                "fill types them into the IRCTC website, fill_username_app / fill_password_app type them into the " +
                "focused field of the Rail Connect app (the password never goes through the chat), status says whether " +
                "one is saved, forget removes it. Ask for the username and password only after the user confirmed the " +
                "train and date; ask the user to type the password in the chat and never speak or repeat it.",
            emptyList(),
            "action" to prop("string", "save, status, fill, fill_username_app, fill_password_app or forget (default status)",
                listOf("save", "status", "fill", "fill_username_app", "fill_password_app", "forget")),
            "username" to prop("string", "IRCTC username or registered mobile/email"),
            "password" to prop("string", "IRCTC password (stored encrypted; never spoken back)"),
            "element_id" to prop("string", "For fill_username_app / fill_password_app: the field from the latest phone tree; omit for the focused field")))
        put(tool("jarvis_train_passengers",
            "Passenger profiles for IRCTC bookings, kept in the encrypted vault. save takes a JSON array of " +
                "{\"name\":\"…\",\"age\":30,\"gender\":\"M\",\"berth\":\"LB\"}; list shows who is saved; clear removes them. " +
                "Never store an Aadhaar, PAN or card number here.",
            emptyList(),
            "action" to prop("string", "save, list or clear (default list)", listOf("save", "list", "clear")),
            "passengers" to prop("string", "JSON array for save, e.g. [{\"name\":\"Rahul\",\"age\":30,\"gender\":\"M\",\"berth\":\"LB\"}]")))
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_train_plan" -> plan(context, args)
                "jarvis_train_login" -> login(context, args)
                "jarvis_train_passengers" -> passengers(context, args)
                else -> err("Unknown train tool $name")
            }
        } catch (e: Exception) {
            err("Train helper failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ plan

    private suspend fun plan(context: Context, args: JSONObject): JSONObject {
        val from = args.optString("from").trim()
        val to = args.optString("to").trim()
        if (from.isBlank() || to.isBlank()) return err("Give both from and to (station names or codes).")
        if (from.equals(to, true)) return err("From and to are the same station.")

        val dateRaw = args.optString("date").trim()
        val requested = if (dateRaw.isBlank()) addDays(today(), 1)
        else parseDate(dateRaw) ?: return err("I couldn't read the date \"$dateRaw\". Use yyyy-MM-dd, dd-MM-yyyy, today or tomorrow.")
        val start = today()
        if (requested.before(start)) return err("That date is in the past. Give today or a later date.")
        val lastBookable = addDays(start, ARP_DAYS)
        if (requested.after(lastBookable)) {
            return err("IRCTC opens bookings only $ARP_DAYS days ahead. The last date you can book is ${label(lastBookable)}.")
        }

        val passengers = args.optInt("passengers", 1).coerceIn(1, MAX_PASSENGERS)
        val nextDays = args.optInt("next_days", 3).coerceIn(0, 6)
        val quota = args.optString("quota", "GN").trim().uppercase(Locale.US).ifBlank { "GN" }

        val rawClasses = args.optString("classes").trim()
        val asked = if (rawClasses.isBlank()) emptyList()
        else rawClasses.split(',', '/', ' ').map { it.trim().uppercase(Locale.US) }.filter { it.isNotEmpty() }.distinct()
        val unknown = asked.filter { it !in classLabels.keys }
        if (unknown.isNotEmpty()) {
            return err("Unknown class ${unknown.joinToString(", ")}. Use one of: ${classLabels.keys.joinToString(", ")}.")
        }
        // Sleeper, 3A and 2A are always reported; an explicitly asked class is added to that set.
        val classes = (defaultClasses + asked).distinct()
        val defaultClass = if (asked.isEmpty() || "SL" in asked) "SL" else asked.first()

        val dates = JSONArray()
        var day = requested
        var added = 0
        while (added <= nextDays && !day.after(lastBookable)) {
            dates.put(JSONObject()
                .put("iso", iso(day))
                .put("label", label(day))
                .put("requested", added == 0))
            day = addDays(day, 1)
            added++
        }

        val classesJson = JSONArray()
        for (c in classes) {
            classesJson.put(JSONObject()
                .put("code", c)
                .put("label", classLabels[c])
                .put("default", c == defaultClass))
        }

        val site = args.optString("site", "irctc").trim().lowercase(Locale.US).let {
            if (it in setOf("irctc", "app", "confirmtkt", "erail")) it else "irctc"
        }
        val url = when (site) {
            "confirmtkt" -> CONFIRMTKT_URL
            "erail" -> ERAIL_URL
            "app" -> RAIL_CONNECT_URL
            else -> IRCTC_URL
        }
        val open = if (args.has("open")) args.optBoolean("open") else true
        var appOpened = false
        if (open) {
            if (site == "app") {
                appOpened = withContext(Dispatchers.Main) {
                    val intent = context.packageManager.getLaunchIntentForPackage(RAIL_CONNECT_PACKAGE)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    intent != null && runCatching { context.startActivity(intent) }.isSuccess
                }
                if (!appOpened) {
                    // No Rail Connect app: show its Play Store page instead of silently doing nothing.
                    withContext(Dispatchers.Main) {
                        com.mayraa.ui.browser.BrowserSessionManager.instance.openUrl(RAIL_CONNECT_URL, newTab = true)
                    }
                    JarvisController.vm.requestViewMode("BROWSER")
                }
            } else {
                withContext(Dispatchers.Main) {
                    com.mayraa.ui.browser.BrowserSessionManager.instance.openUrl(url, newTab = true)
                }
                JarvisController.vm.requestViewMode("BROWSER")
            }
        }

        val dateList = (0 until dates.length()).joinToString(", ") { dates.getJSONObject(it).optString("label") }
        val flow = JSONArray()
        if (site == "app") {
            flow.put("IRCTC Rail Connect app: use jarvis_phone_tree to read the screen, jarvis_phone_tap to tap, " +
                "jarvis_phone_type to type and jarvis_phone_key for Back. Search From \"$from\", To \"$to\", " +
                "date ${label(requested)}, class $defaultClass, quota $quota. Android Automation must be on.")
        } else {
            flow.put("Search on IRCTC: From \"$from\", To \"$to\", date ${label(requested)}, class $defaultClass, " +
                "quota $quota. On ConfirmTkt or eRail, type the same stations and date.")
        }
        flow
            .put("Read the results and report each useful train: number and name, departure–arrival, duration, and " +
                "availability for ${classes.joinToString(", ")}. Say the Sleeper number first.")
            .put("If ${label(requested)} has no seats or a long waitlist, search the next dates ($dateList) and offer " +
                "the best comparisons. Do not change the travel date without telling the user and getting a yes.")
            .put("Repeat the chosen train, date, class, passengers and quota; ask for a clear yes with jarvis_ask.")
            .put("Only after that yes: jarvis_train_login action=status; if a login is saved, action=fill on the website. " +
                "In the Rail Connect app, focus the username field and use action=fill_username_app, then focus the " +
                "password field and use action=fill_password_app; the password never goes through the chat. Otherwise " +
                "ask the user to type the IRCTC username and password in the chat (never speak the password), save with " +
                "action=save, then fill.")
            .put("Fill the passengers from jarvis_train_passengers action=list; when none are saved, ask for name, age " +
                "and gender and save them. Check the review page with the user.")
            .put("Stop at every captcha, OTP and payment page. Say exactly what the user must do. Never read an OTP " +
                "aloud, never enter card or UPI details, never press Pay.")
            .put("Only when the page shows a PNR, say the booking is done and read the PNR, coach and seat.")

        val rules = JSONArray()
            .put("Sleeper is the default class, but report 3A and 2A as well for every train.")
            .put("Never guess availability, fare or a PNR: read them from the page.")
            .put("A date change, a Tatkal booking or a different class is a new confirmation.")
            .put("IRCTC login, captcha, OTP and payment are the user's steps; Mayra prepares and fills, then waits.")
            .put("Never say booked until the page shows a PNR. A PDF or an SMS is not a confirmed ticket on its own.")

        val out = JSONObject()
            .put("ok", true)
            .put("query", JSONObject()
                .put("from", from)
                .put("to", to)
                .put("date", iso(requested))
                .put("date_label", label(requested))
                .put("days_ahead", daysBetween(start, requested))
                .put("passengers", passengers)
                .put("quota", quota)
                .put("default_class", defaultClass)
                .put("next_days", nextDays))
            .put("classes", classesJson)
            .put("dates", dates)
            .put("opened", JSONObject().put("site", site).put("url", url).put("opened", open).put("app_opened", appOpened))
            .put("sites", JSONObject()
                .put("irctc", IRCTC_URL)
                .put("app", RAIL_CONNECT_URL)
                .put("rail_connect_package", RAIL_CONNECT_PACKAGE)
                .put("confirmtkt", CONFIRMTKT_URL)
                .put("erail", ERAIL_URL))
            .put("flow", flow)
            .put("rules", rules)

        if (nextDays > 0) {
            out.put("note", "If the requested date has no seats, compare ${dates.length()} dates and tell the user " +
                "the best one instead of silently changing the date.")
        }
        if (site == "app" && open && !appOpened) {
            out.put("app_note", "The IRCTC Rail Connect app is not installed, so its Play Store page is open. " +
                "Ask the user to install it, or use the IRCTC website route with site=irctc.")
        }
        return text(out.toString(2))
    }

    // ------------------------------------------------------------------ IRCTC login (in the vault)

    private suspend fun login(context: Context, args: JSONObject): JSONObject {
        return when (val action = args.optString("action", "status").trim().lowercase(Locale.US)) {
            "save" -> {
                val user = args.optString("username").trim()
                val pass = args.optString("password")
                if (user.isBlank()) return err("Give the IRCTC username (or registered mobile/email) to save.")
                if (pass.isBlank() && !JarvisVault.has(context, IRCTC_SITE)) {
                    return err("Give the IRCTC password too; nothing is saved for this site yet.")
                }
                JarvisVault.remember(
                    context, IRCTC_SITE,
                    username = user,
                    password = pass.ifBlank { null },
                    notes = "IRCTC login for train booking"
                )
                text("Saved the IRCTC login for $user in the encrypted vault. The password is never shown again; " +
                    "use action=fill on the login page.")
            }
            "fill" -> {
                if (!JarvisVault.has(context, IRCTC_SITE)) {
                    return err("No IRCTC login is saved yet. Ask the user for the username and password, save them with action=save, then fill.")
                }
                JarvisVault.call(context, "jarvis_vault_fill", JSONObject().put("site", IRCTC_SITE))
            }
            "fill_username_app" -> fillRailConnect(context, args, password = false)
            "fill_password_app" -> fillRailConnect(context, args, password = true)
            "forget" -> JarvisVault.call(context, "jarvis_vault_delete", JSONObject().put("site", IRCTC_SITE))
            "status", "" -> {
                if (!JarvisVault.has(context, IRCTC_SITE)) {
                    text("No IRCTC login is saved. After the user confirms a train, ask for the username and password and use action=save.")
                } else {
                    text("An IRCTC login is saved for ${JarvisVault.username(context, IRCTC_SITE)}. Use action=fill on the IRCTC login page; the password is never shown.")
                }
            }
            else -> err("Unknown action \"$action\". Use save, status, fill, fill_username_app, fill_password_app or forget.")
        }
    }

    /**
     * Types the saved IRCTC username or password into the Rail Connect app through the accessibility service. The
     * password is read here and handed straight to the field, so it never passes through the model or the chat.
     */
    private suspend fun fillRailConnect(context: Context, args: JSONObject, password: Boolean): JSONObject {
        if (!JarvisVault.has(context, IRCTC_SITE)) {
            return err("No IRCTC login is saved yet. Ask the user to type the username and password, save them with action=save, then fill.")
        }
        val value = if (password) JarvisVault.secret(context, IRCTC_SITE) else JarvisVault.username(context, IRCTC_SITE)
        if (value.isBlank()) {
            return err("The saved IRCTC ${if (password) "password" else "username"} is empty. Save the login again with action=save.")
        }
        val target = JSONObject().put("text", value)
        val element = args.optString("element_id").trim()
        if (element.isNotEmpty()) target.put("element_id", element)
        val result = com.mayraa.data.automation.AndroidAutomation.call(context, "android_type_text", target)
        return if (result.optBoolean("isError")) {
            err("Could not type the IRCTC ${if (password) "password" else "username"} into the app. Tap the field first (Android Automation must be on), then try again.")
        } else {
            text("Typed the saved IRCTC ${if (password) "password" else "username"} into the app field. The password was never shown or spoken.")
        }
    }

    // ------------------------------------------------------------------ passengers (in the vault)

    private suspend fun passengers(context: Context, args: JSONObject): JSONObject {
        return when (val action = args.optString("action", "list").trim().lowercase(Locale.US)) {
            "save" -> {
                val raw = args.optString("passengers").trim()
                if (raw.isBlank()) {
                    return err("Give passengers as a JSON array, e.g. [{\"name\":\"Rahul\",\"age\":30,\"gender\":\"M\",\"berth\":\"LB\"}].")
                }
                val arr = runCatching { JSONArray(raw) }.getOrNull()
                    ?: return err("passengers must be a JSON array of objects.")
                if (arr.length() == 0) return err("Give at least one passenger.")
                if (arr.length() > MAX_PASSENGERS) return err("IRCTC allows at most $MAX_PASSENGERS passengers in one booking.")

                val clean = JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: return err("Passenger ${i + 1} must be an object.")
                    val name = o.optString("name").trim()
                    if (name.isBlank()) return err("Passenger ${i + 1} needs a name.")
                    val age = o.optInt("age", 0)
                    if (age !in 1..120) return err("Passenger ${i + 1} needs an age between 1 and 120.")
                    val gender = when (o.optString("gender").trim().uppercase(Locale.US)) {
                        "M", "MALE" -> "M"
                        "F", "FEMALE" -> "F"
                        "O", "OTHER" -> "O"
                        else -> return err("Passenger ${i + 1}: gender must be M, F or O.")
                    }
                    val berth = o.optString("berth").trim().uppercase(Locale.US)
                    if (berth.isNotBlank() && berth !in berths) {
                        return err("Passenger ${i + 1}: berth must be LB, MB, UB, SL, SU or WS.")
                    }
                    clean.put(JSONObject()
                        .put("name", name)
                        .put("age", age)
                        .put("gender", gender)
                        .put("berth", berth))
                }
                JarvisVault.remember(context, PASSENGER_SITE, notes = clean.toString())
                text("Saved ${clean.length()} passenger${if (clean.length() == 1) "" else "s"} in the encrypted vault: " +
                    describe(clean) + ". These are profiles, not a ticket: confirm them before booking.")
            }
            "clear" -> JarvisVault.call(context, "jarvis_vault_delete", JSONObject().put("site", PASSENGER_SITE))
            "list", "" -> {
                val raw = JarvisVault.notes(context, PASSENGER_SITE).trim()
                if (raw.isBlank()) {
                    return text("No passengers are saved. Ask for name, age and gender, then save them with action=save.")
                }
                val arr = runCatching { JSONArray(raw) }.getOrNull()
                    ?: return text("The saved passenger list could not be read. Save it again with action=save.")
                text("Saved passengers: ${describe(arr)}. Confirm the names, ages and berths before booking.")
            }
            else -> err("Unknown action \"$action\". Use save, list or clear.")
        }
    }

    private fun describe(arr: JSONArray): String {
        val parts = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val berth = o.optString("berth").ifBlank { "no berth" }
            parts.add("${o.optString("name")} (${o.optInt("age")}, ${o.optString("gender")}, $berth)")
        }
        return parts.joinToString("; ")
    }

    // ------------------------------------------------------------------ dates

    private fun today(): Date = startOfDay(Date())

    private fun addDays(date: Date, days: Int): Date {
        val cal = Calendar.getInstance().apply { time = startOfDay(date) }
        cal.add(Calendar.DAY_OF_MONTH, days)
        return cal.time
    }

    private fun startOfDay(date: Date): Date {
        val cal = Calendar.getInstance().apply { time = date }
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.time
    }

    private fun daysBetween(from: Date, to: Date): Int {
        val cal = Calendar.getInstance().apply { time = startOfDay(from) }
        var days = 0
        while (cal.time.before(startOfDay(to)) && days < 400) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
            days++
        }
        return days
    }

    private fun parseDate(raw: String): Date? {
        val lower = raw.trim().lowercase(Locale.US)
        when (lower) {
            "today", "aaj", "aaaj" -> return today()
            "tomorrow", "tomorow", "kal", "kall" -> return addDays(today(), 1)
            "day after tomorrow", "parso", "parson" -> return addDays(today(), 2)
        }
        val patterns = listOf(
            "yyyy-MM-dd", "dd-MM-yyyy", "dd/MM/yyyy", "d/M/yyyy", "d-M-yyyy",
            "d MMM yyyy", "d MMMM yyyy", "MMM d yyyy", "MMMM d yyyy"
        )
        for (pattern in patterns) {
            val format = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val parsed = runCatching { format.parse(raw.trim()) }.getOrNull() ?: continue
            return startOfDay(parsed)
        }
        return null
    }

    private fun iso(date: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

    private fun label(date: Date): String = SimpleDateFormat("EEE, d MMM yyyy", Locale.ENGLISH).format(date)

    // ------------------------------------------------------------------ json helpers

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))

    private fun err(message: String) = text(message).put("isError", true)
}
