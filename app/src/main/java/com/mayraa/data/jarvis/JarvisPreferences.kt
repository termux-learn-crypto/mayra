package com.mayraa.data.jarvis

import android.content.Context
import android.content.SharedPreferences
import com.mayraa.domain.model.AgentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Settings and bookkeeping of Mayra (the hands-free voice mode). Everything is off until the user turns Mayra on in
 * Settings → Mayra. Values are read from any thread; every one is a StateFlow so the settings screen stays live.
 */
object JarvisPreferences {
    private var sp: SharedPreferences? = null

    /** One persisted value with a live flow. */
    class Pref<T : Any>(val key: String, val default: T) {
        val flow = MutableStateFlow(default)
        val state: StateFlow<T> get() = flow
        val value: T get() = flow.value

        fun set(v: T) {
            flow.value = v
            val e = sp?.edit() ?: return
            when (v) {
                is Boolean -> e.putBoolean(key, v)
                is Int -> e.putInt(key, v)
                is Long -> e.putLong(key, v)
                is Float -> e.putFloat(key, v)
                is String -> e.putString(key, v)
                else -> {}
            }
            e.apply()
        }

        @Suppress("UNCHECKED_CAST")
        internal fun load(p: SharedPreferences) {
            val d = default
            flow.value = when (d) {
                is Boolean -> p.getBoolean(key, d)
                is Int -> p.getInt(key, d)
                is Long -> p.getLong(key, d)
                is Float -> p.getFloat(key, d)
                is String -> p.getString(key, d) ?: d
                else -> d
            } as T
        }
    }

    private val all = mutableListOf<Pref<*>>()
    private fun <T : Any> pref(key: String, default: T): Pref<T> = Pref(key, default).also { all += it }

    // ---- master switch and agent
    /** Mayra is available (the Mayra chip, the MCP server and the voice controls are active). */
    val enabled = pref("enabled", false)
    /**
     * The voice side of Mayra: the floating button, the microphone, the wake phrase and replies read out loud. Off =
     * "chat only": Mayra works only in the Mayra chats the user opens from the chat list, silently.
     */
    val voiceAssistant = pref("voice_assistant", true)
    /** "CLAUDE", "AGY", "OPENCODE" or "CODEX": which agent runs the hidden Mayra chat; blank until the user picks one. */
    val agent = pref("agent", "")
    /** Model of the Mayra chat; blank = the agent's default. */
    val modelId = pref("model_id", "")

    // ---- chat rotation (all manual-first: 0 / off means never)
    /** Start a fresh Mayra chat after this many idle minutes (0 = never). */
    val rotateIdleMinutes = pref("rotate_idle_min", 0)
    /** Start a fresh Mayra chat after this many messages (0 = never). */
    val rotateMaxMessages = pref("rotate_max_msgs", 0)
    /** A new Mayra chat starts with the Mayra memory note and a short recap. */
    val carryOver = pref("carry_over", true)
    /** The note Mayra keeps across chats (jarvis_memory_write). */
    val memory = pref("memory", "")

    // ---- voice output
    /** "android" (device TTS), "google_cloud" or "openai" (any OpenAI-compatible /audio/speech API). */
    val ttsEngine = pref("tts_engine", "android")
    val ttsVoice = pref("tts_voice", "")
    val ttsLanguage = pref("tts_language", "")
    val ttsRate = pref("tts_rate", 1.0f)
    val ttsPitch = pref("tts_pitch", 1.0f)
    val ttsApiKey = pref("tts_api_key", "")
    val ttsBaseUrl = pref("tts_base_url", "")
    val ttsModel = pref("tts_model", "")
    /** Mayra says short progress updates while it works. */
    val speakProgress = pref("speak_progress", false)
    /** Quiet mode: Mayra shows its answers on the card instead of saying them (meetings, night). */
    val quietMode = pref("quiet_mode", false)

    // ---- personality and the user's own notes (sent with the first message of every Mayra chat)
    /**
     * Whom Mayra speaks as: "female", "male", "neutral" or "" (not set). It decides the grammatical gender Mayra uses
     * for itself, which matters in languages like Hindi ("kar rahi hoon" / "kar raha hoon").
     */
    val persona = pref("persona", "")
    /** What the user wants Mayra to know: what to call them, language, context, standing instructions. */
    val aboutUser = pref("about_user", "")
    /** "<chat id>|<hash>": the chat that already knows the current persona and notes. */
    val profileSentFor = pref("profile_sent_for", "")

    // ---- voice input
    /** "auto" (the Mayra agent's own dictation), "claude", "agy" or "android". */
    val sttEngine = pref("stt_engine", "auto")
    val sttLanguage = pref("stt_language", "en")
    /** How long a pause ends your sentence. */
    val silenceMs = pref("silence_ms", 1500)
    /** "push" (button only) or "phrase" (say the wake phrase while hands-free is on). */
    val hotword = pref("hotword", "push")
    /** One or more wake phrases, separated by commas ("hey mayra, ok mayra"). */
    val wakePhrase = pref("wake_phrase", "hey mayra")
    /** "phrase" (the whole phrase must be heard) or "name" (the name alone, e.g. "Mayra, …", wakes it). */
    val wakeMatch = pref("wake_match", "phrase")
    /** Old on/off switch of follow-up listening; replaced by [listenAfter], kept so old settings still load. */
    val conversationMode = pref("conversation_mode", true)
    /**
     * Opening the microphone after Mayra spoke: "auto" (when Mayra expects an answer: the model decides with
     * jarvis_speak listen_after, and a question always counts), "always" (the microphone stays open until the user says
     * bye or stop, like a phone call) or "never" (only jarvis_ask still listens).
     */
    val listenAfter = pref("listen_after", "always")
    /** How long the microphone waits for a reply after Mayra spoke; no word at all in this time closes it (seconds). */
    val followUpSeconds = pref("follow_up_s", 8)
    /**
     * Send by itself when you pause. Off (the default): what you say is sent only by a send phrase, the Send button, the
     * headset button or the notification, so taking a break to think never sends half a sentence.
     */
    val autoSend = pref("auto_send", true)
    /** How the pause is judged when [autoSend] is on: "smart" (longer when the sentence sounds unfinished) or "pause" (fixed). */
    val sendMode = pref("send_mode", "smart")
    /**
     * Answers to Mayra's own questions: "same" (sent like everything else, by the send mode) or "auto" (sent after a pause
     * even when the send mode is manual). Decided once when the microphone opens: it never changes while you talk.
     */
    val answerSend = pref("answer_send", "same")
    /** Saying one of [sendPhrases] at the end sends at once (the phrase itself is not sent). */
    val sendPhrasesOn = pref("send_phrases_on", true)
    /** One phrase per line, the user's own (empty until they add some); see [JarvisPhrases] for when a phrase counts. */
    val sendPhrases = pref("send_phrases", "")
    /** Saying one of [cancelPhrases] at the end throws the capture away. */
    val cancelPhrasesOn = pref("cancel_phrases_on", true)
    val cancelPhrases = pref("cancel_phrases", "")

    // ---- voice shortcuts: said on their own (optionally with "Mayra"), they act at once without a model turn.
    // All empty until the user adds phrases, so nothing fires by surprise.
    val cmdStop = pref("cmd_stop", "")
    val cmdBye = pref("cmd_bye", "")
    val cmdCall = pref("cmd_call", "call")
    val cmdRepeat = pref("cmd_repeat", "")
    val cmdSlower = pref("cmd_slower", "")
    val cmdFaster = pref("cmd_faster", "")
    val cmdQuietOn = pref("cmd_quiet_on", "")
    val cmdQuietOff = pref("cmd_quiet_off", "")
    val cmdNewSession = pref("cmd_new_session", "")
    /** Busy behavior "smart": a message that starts with one of these interrupts Mayra's running turn (empty: it waits). */
    val interruptPhrases = pref("interrupt_phrases", "")
    /** Longest single capture (seconds); what was heard is sent then. */
    val maxListenSeconds = pref("max_listen_s", 90)
    /**
     * Talking to other people near the phone: "off" (everything is for Mayra), "smart" (the model ignores follow-ups that
     * were clearly said to someone else), "strict" (follow-ups must name Mayra unless it just asked you something).
     */
    val sideTalk = pref("side_talk", "smart")
    /** Short tones when the microphone opens and closes. */
    val earcons = pref("earcons", true)
    /** You speak while Mayra is still working: "queue" (wait), "interrupt" (stop it and send), "smart" (your interrupt phrases interrupt). */
    val busyBehavior = pref("busy_behavior", "smart")
    /** The headset / Bluetooth button talks (one press) and stops (two presses) while hands-free is on. */
    val headsetButton = pref("headset_button", true)
    /** Live context (screen, project, chats, tasks) goes with every message so Mayra rarely has to look it up. */
    val contextInPrompt = pref("context_in_prompt", true)

    // ---- permissions
    /** "ask_each", "auto_readonly", "auto_except_risky" or "auto_all". */
    val permissionPolicy = pref("permission_policy", "ask_each")
    /** Mayra may change app settings (jarvis_set_setting). Off keeps it read-only. */
    val allowSettingChanges = pref("allow_setting_changes", false)

    // ---- phone automation that runs by itself (needs Android Automation on)
    /** Tap "Skip Ad" by itself while YouTube plays (the accessibility service watches the ad screen). */
    val skipYouTubeAds = pref("skip_youtube_ads", true)

    // ---- announcements (all off until the user asks)
    /** Read incoming phone notifications out loud: which app, who sent it and what it says (needs notification access). */
    val announceNotifications = pref("announce_notifications", true)
    /** Include the sender and the message in a notification announcement (off: only which app sent it). */
    val announceNotificationDetails = pref("announce_notification_details", true)
    /** Only announce notifications from these apps (labels or package names, comma separated; empty = all apps). */
    val announceNotificationApps = pref("announce_notification_apps", "")
    /** Say "<chat> is done, please check it" when any chat finishes working. */
    val announceDone = pref("announce_done", false)
    /** Skip the announcement for the chat the user is looking at. */
    val announceOffscreenOnly = pref("announce_offscreen_only", true)
    /** Also read the first sentence of the chat's last reply. */
    val announceSummary = pref("announce_summary", false)
    /** Warn once per window when the 5-hour usage is nearly used up. */
    val announceUsageLow = pref("announce_usage_low", false)

    // ---- manager (tasks Mayra runs in their own chats)
    /** Task news (done, failed, stuck, questions): "model" (Mayra reads it and decides what to say or do) or "speak" (just announce). */
    val eventRouting = pref("event_routing", "model")
    /** Approvals inside tasks: "policy" (the approval rules below, asking you by voice) or "jarvis" (Mayra decides from the task's goal; risky ones still ask you). */
    val taskApprovals = pref("task_approvals", "policy")
    /** Tell Mayra when a running task shows no progress for this many minutes (0 = never). */
    val stallMinutes = pref("stall_minutes", 10)

    // ---- command center (Mayra text chats, missions, teams)
    /** New Mayra text chats read their replies out loud. */
    val managerSpeakDefault = pref("manager_speak_default", false)
    /**
     * A Mayra chat that sleeps or polls while it waits for its tasks: "interrupt" (stop that turn and hand it the news),
     * "remind" (only a stern reminder in the next message) or "off".
     */
    val waitGuard = pref("wait_guard", "interrupt")
    /** Autopilot: how often an unfinished mission is nudged without progress before autopilot pauses itself. */
    val autopilotMaxNudges = pref("autopilot_max_nudges", 4)
    /** News that comes in within this time is sent to Mayra together, in one message (milliseconds). */
    val eventBatchMs = pref("event_batch_ms", 2000)
    /** The agent of the last Mayra text chat the user opened (the next one starts with it); blank: Mayra's agent. */
    val textChatAgent = pref("text_chat_agent", "")
    /** Mayra chats in the chat list's other tabs too: "none" (only under Mayra), "text" (the user's Mayra chats) or "all". */
    val jarvisInAll = pref("jarvis_in_all", "none")
    /** Quick switches shown in the Mayra panel, in order (ids of [com.mayraa.ui.jarvis.QuickSwitch]). */
    val quickPins = pref("quick_pins", "handsfree,voice,send,pause,answers,screen")

    // ---- look
    /** "floating" orb or "fullscreen" overlay. */
    val orbStyle = pref("orb_style", "floating")
    /** Size of the orb while Mayra is idle: "tiny", "small", "normal" or "hidden" (only shown while active). */
    val orbSize = pref("orb_size", "small")
    /** Edge the orb rests on ("left" / "right") and its height (0 = top, 1 = bottom). */
    val orbSide = pref("orb_side", "right")
    val orbY = pref("orb_y", 0.78f)
    /** Keep the screen on: "off", "active" (while Mayra listens, works, speaks or a task runs) or "always" (while Mayra is on). */
    val keepScreenOn = pref("keep_screen_on", "always")
    val haptics = pref("haptics", true)
    val showTranscript = pref("show_transcript", true)
    /** A small card shows what Mayra is doing while it works. */
    val showActivity = pref("show_activity", true)
    /** Outside Mayra the orb floats over other apps ("Display over other apps"); off by default. */
    val floating = pref("floating", false)
    /** The floating orb was dragged onto ✕: hidden until the user talks to Mayra in the app again. */
    val floatingHidden = pref("floating_hidden", false)
    /** The user's own picture instead of the robot face ([JarvisAvatar]); off = the robot. The pictures stay when off. */
    val avatarEnabled = pref("avatar_enabled", false)
    /** How much of the orb's disc the custom picture fills (0.6 … 1, 1 = up to the ring). */
    val avatarScale = pref("avatar_scale", 1f)

    // ---- answers from the user's GitHub repository (see [JarvisKnowledgeSync])
    /** Public repository holding the answers: owner/repo. */
    val knowledgeRepo = pref("knowledge_repo", "termux-learn-crypto/mayra")
    val knowledgeBranch = pref("knowledge_branch", "main")
    /** Folder in the repository that holds index.json. */
    val knowledgeFolder = pref("knowledge_folder", "knowledge")
    /** Check the repository on app start (at most once every [JarvisKnowledgeSync.CHECK_EVERY_MS]). */
    val knowledgeAuto = pref("knowledge_auto", true)
    /** When the index was last checked (success or not). */
    val knowledgeLastCheck = pref("knowledge_last_check", 0L)
    /** When the copy on the phone was last updated from the repository. */
    val knowledgeLastSync = pref("knowledge_last_sync", 0L)
    /** How many answers the last sync downloaded. */
    val knowledgeEntries = pref("knowledge_entries", 0)
    val knowledgeVersion = pref("knowledge_version", "")

    // ---- greetings (see [JarvisKnowledge]): the last answers, so the same one is not said twice, and when the user
    // said goodbye, so the next greeting can welcome them back
    val greetingRecent = pref("greeting_recent", "{}")
    val greetingByeAt = pref("greeting_bye_at", 0L)

    // ---- state kept between launches
    /** Hands-free mode (microphone service) was switched on. */
    val handsFree = pref("hands_free", false)
    val currentChatId = pref("chat_id", "")
    val currentChatAgent = pref("chat_agent", AgentKind.CLAUDE.name)
    val currentChatMessages = pref("chat_msgs", 0)
    val lastActivityAt = pref("last_activity", 0L)
    val setupSkillInstalled = pref("skill_installed", "")
    /** "<chat id>|<guide version>": the chat that already got the full Mayra guide (boot message). */
    val bootSentFor = pref("boot_sent_for", "")

    private val _chatIds = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of every chat Mayra ever opened (they are listed under the Mayra filter, not in the normal lists). */
    val chatIds: StateFlow<Set<String>> get() = _chatIds

    @Synchronized
    fun init(context: Context) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        sp = p
        all.forEach { it.load(p) }
        // The hands-free microphone now stays open until "bye" or "stop": move older installs that still use the old
        // "auto" default over once (a deliberate "never" is kept).
        if (!p.getBoolean("always_mic_v1", false)) {
            if (listenAfter.value != "never") listenAfter.set("always")
            p.edit().putBoolean("always_mic_v1", true).apply()
        }
        _chatIds.value = p.getStringSet("chat_ids", emptySet())?.toSet().orEmpty()
        JarvisAvatar.init(context)
    }

    @Synchronized
    fun addChatId(id: String) {
        if (id.isBlank() || id in _chatIds.value) return
        val next = _chatIds.value + id
        _chatIds.value = next
        sp?.edit()?.putStringSet("chat_ids", next)?.apply()
    }

    @Synchronized
    fun removeChatId(id: String) {
        val next = _chatIds.value - id
        _chatIds.value = next
        sp?.edit()?.putStringSet("chat_ids", next)?.apply()
    }

    /** The agent the user picked for Mayra, or null when none was picked yet. */
    val agentKind: AgentKind?
        get() = agent.value.takeIf { it.isNotBlank() }?.let { runCatching { AgentKind.valueOf(it) }.getOrNull() }

    fun isJarvisChat(id: String?): Boolean = id != null && id in _chatIds.value
}
