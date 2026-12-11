package com.riya.assistant.ui.viewmodel

import android.app.Activity
import android.app.Application
import android.media.AudioManager
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riya.assistant.ai.AiEngineRouter
import com.riya.assistant.ai.CommandIntent
import com.riya.assistant.ai.NexaLanguage
import com.riya.assistant.ai.SmartIntent
import com.riya.assistant.ai.SmartTools
import com.riya.assistant.service.ReminderScheduler
import com.riya.assistant.ai.WakeVariantGenerator
import com.riya.assistant.core.AppForeground
import com.riya.assistant.ai.WakeMatchResult
import com.riya.assistant.core.model.ActionKind
import com.riya.assistant.core.model.AiEngineMode
import com.riya.assistant.core.model.AssistantState
import com.riya.assistant.core.model.ChatMessageEntity
import com.riya.assistant.core.model.FeatureCategory
import com.riya.assistant.core.model.FeatureItem
import com.riya.assistant.core.model.FeatureStatus
import com.riya.assistant.core.model.NoteReminderEntity
import com.riya.assistant.core.model.PendingActionProposal
import com.riya.assistant.core.model.RiyaSettings
import com.riya.assistant.core.model.SavedContactEntity
import com.riya.assistant.core.security.KeystoreCryptoManager
import com.riya.assistant.core.storage.RiyaDatabase
import com.riya.assistant.core.storage.SettingsDataStore
import com.riya.assistant.service.NexaAccessibilityService
import com.riya.assistant.service.NexaInCallService
import com.riya.assistant.service.NexaMediaNotificationListener
import com.riya.assistant.service.NexaOverlayService
import com.riya.assistant.service.RiyaVoiceForegroundService
import com.riya.assistant.service.WakeBridge
import com.riya.assistant.voice.NexaLiveVoiceClient
import com.riya.assistant.voice.VoiceAndSystemController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.UUID

class RiyaViewModel(app: Application) : AndroidViewModel(app) {
    private var awaitingSplitScreenApps: Boolean = false


    private val crypto = KeystoreCryptoManager()
    private val settingsStore = SettingsDataStore(app, crypto)
    private val db = RiyaDatabase.get(app)
    private val router = AiEngineRouter()

    private var activityRef: WeakReference<Activity>? = null

    private val _assistantState = MutableStateFlow(AssistantState.IDLE)
    val assistantState: StateFlow<AssistantState> = _assistantState.asStateFlow()

    private val _liveTranscript = MutableStateFlow("")
    val liveTranscript: StateFlow<String> = _liveTranscript.asStateFlow()

    private val _lastHeardExact = MutableStateFlow("")
    val lastHeardExact: StateFlow<String> = _lastHeardExact.asStateFlow()

    private val _isContinuousDictationActive = MutableStateFlow(false)
    val isContinuousDictationActive: StateFlow<Boolean> = _isContinuousDictationActive.asStateFlow()

    private val _pendingContactChoices = MutableStateFlow<List<VoiceAndSystemController.ContactCandidate>>(emptyList())
    val pendingContactChoices: StateFlow<List<VoiceAndSystemController.ContactCandidate>> = _pendingContactChoices.asStateFlow()

    private val safeHandler = CoroutineExceptionHandler { _, t ->
        android.util.Log.e("MeghanaViewModel", "Background task failed", t)
        _assistantState.value = AssistantState.IDLE
        _lastError.value = "Something went wrong: ${t.localizedMessage ?: t.javaClass.simpleName}"
    }

    private val _pendingWhatsAppChoices = MutableStateFlow<List<VoiceAndSystemController.ContactCandidate>>(emptyList())
    val pendingWhatsAppChoices: StateFlow<List<VoiceAndSystemController.ContactCandidate>> = _pendingWhatsAppChoices.asStateFlow()

    private var pendingWhatsAppMessage: String? = null

    private val _isLiveConversationActive = MutableStateFlow(false)
    val isLiveConversationActive: StateFlow<Boolean> = _isLiveConversationActive.asStateFlow()

    private val _pendingAction = MutableStateFlow<PendingActionProposal?>(null)
    val pendingAction: StateFlow<PendingActionProposal?> = _pendingAction.asStateFlow()

    private val _hasApiKey = MutableStateFlow(false)
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()
    @Volatile private var cachedApiKey: String = "" 

    private val _hasDevicePin = MutableStateFlow(false)
    val hasDevicePin: StateFlow<Boolean> = _hasDevicePin.asStateFlow()

    private val _isEnrollingVoice = MutableStateFlow(false)
    val isEnrollingVoice: StateFlow<Boolean> = _isEnrollingVoice.asStateFlow()

    private val _voiceEnrollmentStatus = MutableStateFlow("")
    val voiceEnrollmentStatus: StateFlow<String> = _voiceEnrollmentStatus.asStateFlow()

    private val _hasVaultPass = MutableStateFlow(false)
    val hasVaultPass: StateFlow<Boolean> = _hasVaultPass.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _navigationEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val navigationEvent: SharedFlow<String> = _navigationEvent.asSharedFlow()

    val availableVoices: StateFlow<List<String>>
        get() = controller.availableVoices

    val settings: StateFlow<RiyaSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RiyaSettings())

    val messages: StateFlow<List<ChatMessageEntity>> = db.chatDao().observeMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notesAndReminders: StateFlow<List<NoteReminderEntity>> = db.noteReminderDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val contacts: StateFlow<List<SavedContactEntity>> = db.contactDao().observeContacts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val offline = com.riya.assistant.voice.OfflineDeviceActions(app)
    private val controller = VoiceAndSystemController(
        context = app,
        onStateChanged = { _assistantState.value = it },
        onPartialSpeech = { _liveTranscript.value = it },
        onSpeechResult = { spoken -> onFinalSpeechHeard(spoken) },
        onSpeechError = { err -> _lastError.value = err },
        isContinuousDictationActiveProvider = { _isContinuousDictationActive.value }
    )

    private val liveVoiceClient = NexaLiveVoiceClient(
        onStateChanged = { _assistantState.value = it },
        onUserTranscript = { tx ->
            _liveTranscript.value = tx
            _lastHeardExact.value = tx
        },
        onAssistantTranscript = { tx ->
            viewModelScope.launch(safeHandler) {
                db.chatDao().insert(ChatMessageEntity(sender = "riya", text = tx, engineUsed = "Gemini Live (Real-Time)"))
            }
        },
        onSessionClosed = {
            _isLiveConversationActive.value = false
            _liveTranscript.value = ""
        },
        onError = { err ->
            _isLiveConversationActive.value = false
            _lastError.value = err
        }
    )

    private var wakeTileVisible = false

    /** Google-style continued conversation: keep listening for follow-ups until silence or "thanks/bye". */
    @Volatile
    private var conversationMode = false
    @Volatile
    private var lastHeardAt = System.currentTimeMillis()

    fun markWakeTriggered() {
        wakeTileVisible = true
    }

    fun startWakeServiceIfEnabled() {
        viewModelScope.launch(safeHandler) {
            val s = settingsStore.settingsFlow.first()
            val ctx = getApplication<Application>()
            val micOk = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (s.wakeWordEnabled && micOk) {
                runCatching {
                    ContextCompat.startForegroundService(ctx, Intent(ctx, RiyaVoiceForegroundService::class.java))
                }
            }
        }
    }

    init {
        WakeBridge.handler = { heard ->
            markWakeTriggered()
            conversationMode = true
            controller.stopSpeaking()
            val wakeCfg = settings.value
            if (router.matchWakePhrase(heard, wakeCfg) is WakeMatchResult.WakeOnly) {
                // Name only: open the mic RIGHT NOW. No spoken greeting first (the overlay
                // already shows "Tell me"), so there is zero TTS delay before listening.
                lastHeardAt = System.currentTimeMillis()
                viewModelScope.launch(safeHandler) {
                    respond(NexaLanguage.greeting(wakeCfg.languageTag), "Meghana Wake", wakeCfg, autoListenAfter = true, insertDb = false)
                }
            } else {
                // "Meghana open YouTube": run the command straight away.
                controller.requestSpeechAudioFocus()
                submitCommand(heard, fromVoice = true)
            }
            viewModelScope.launch(safeHandler) {
                val am = getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (am.isMusicActive || NexaMediaNotificationListener.isNotificationAccessEnabled(getApplication())) {
                    NexaMediaNotificationListener.pausedByNexa = true
                }
                NexaMediaNotificationListener.dispatchMediaAction(getApplication(), "pause")
                val a11y = NexaAccessibilityService.instance
                if (a11y != null && NexaAccessibilityService.isTapPauseAppActive()) {
                    a11y.tapScreenCenter()
                }
            }
        }
        WakeBridge.busyProvider = {
            _assistantState.value != AssistantState.IDLE || _isLiveConversationActive.value
        }
        controller.ownerGateEnabled = { settings.value.onlyOwnerVoice && settings.value.ownerVoiceprintCsv.isNotBlank() }
        startWakeServiceIfEnabled()
        // Create the SpeechRecognizer now so the first "Meghana" doesn't pay the setup cost.
        controller.prewarmRecognizer()
        // Continued conversation ends after a few seconds of silence (nobody answered the follow-up).
        viewModelScope.launch(safeHandler) {
            _assistantState.collectLatest { st ->
                if (st == AssistantState.IDLE && !conversationMode) {
                    delay(900)
                    if (_assistantState.value == AssistantState.IDLE && !conversationMode) {
                        NexaMediaNotificationListener.resumeIfPausedByNexa(getApplication())
                    }
                }
            }
        }
        // Continuous conversation: when the mic closes only because of silence, re-open it.
        // It stops only on "bye" / "thanks" (or after 10 minutes with no speech, to save battery).
        viewModelScope.launch(safeHandler) {
            _assistantState.collectLatest { st ->
                if (st != AssistantState.IDLE || !conversationMode) return@collectLatest
                delay(450)
                if (_assistantState.value == AssistantState.IDLE && conversationMode &&
                    controller.lastEndWasSilence &&
                    !_isContinuousDictationActive.value && _pendingAction.value == null &&
                    !_isLiveConversationActive.value
                ) {
                    if (System.currentTimeMillis() - lastHeardAt > 10 * 60_000L) {
                        conversationMode = false
                        return@collectLatest
                    }
                    controller.startListeningSilent(settings.value.languageTag)
                }
            }
        }
        // The Nexa tile follows the assistant state after a wake-name trigger and hides when idle.
        viewModelScope.launch(safeHandler) {
            _assistantState.collectLatest { st ->
                if (!wakeTileVisible) return@collectLatest
                val ctx = getApplication<Application>()
                if (st == AssistantState.IDLE) {
                    delay(1500)
                    if (_assistantState.value == AssistantState.IDLE && wakeTileVisible) {
                        wakeTileVisible = false
                        NexaOverlayService.hidePopup(ctx)
                    }
                } else {
                    val label = when (st) {
                        AssistantState.LISTENING -> "Listening..."
                        AssistantState.THINKING -> "Thinking..."
                        AssistantState.SPEAKING -> "Speaking..."
                        else -> "Meghana"
                    }
                    NexaOverlayService.showPopup(ctx, st, label, "Meghana is active")
                }
            }
        }
        viewModelScope.launch(safeHandler) {
            cachedApiKey = settingsStore.getDecryptedApiKey()
            _hasApiKey.value = cachedApiKey.isNotBlank()
            _hasVaultPass.value = settingsStore.hasVaultPassphrase()
            _hasDevicePin.value = settingsStore.getDevicePin().isNotEmpty()
            val existing = db.chatDao().observeMessages().first()
            if (existing.isEmpty()) {
                val cur = settings.value
                db.chatDao().insert(
                    ChatMessageEntity(
                        sender = "riya",
                        text = "Hi ${cur.ownerName}, I'm ${cur.assistantName}. Say \"Meghana\", \"Hey Meghana\", or \"Ok Meghana\"—I listen silently with zero beep sound.",
                        engineUsed = "Meghana Core"
                    )
                )
            }
        }

        // Countdown ticker for due timers and reminders
        viewModelScope.launch(safeHandler) {
            while (true) {
                delay(5_000L)
                val now = System.currentTimeMillis()
                val due = notesAndReminders.value.filter { it.type != "reminder" && !it.isCompleted && it.triggerAtMillis != null && it.triggerAtMillis <= now }
                for (item in due) {
                    db.noteReminderDao().insert(item.copy(isCompleted = true))
                    val alert = if (item.type == "timer") "Timer finished: ${item.content}." else "Reminder: ${item.content}."
                    respond(alert, "Meghana Clock", settings.value, autoListenAfter = conversationMode)
                }
            }
        }
    }

    fun attachActivity(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun getFeatureDirectory(): List<FeatureItem> {
        val keyReady = _hasApiKey.value
        val a11y = NexaAccessibilityService.instance != null
        val A = FeatureCategory.AI_VOICE
        val D = FeatureCategory.DEVICE_CONTROL
        val P = FeatureCategory.PHONE_CALLS
        val M = FeatureCategory.MESSAGING_PAY
        val Z = FeatureCategory.MEDIA_PRODUCTIVITY
        val S = FeatureCategory.SYSTEM_PRIVACY
        fun f(id: String, title: String, cat: FeatureCategory, desc: String, say: List<String>, needsA11y: Boolean = false, note: String = "Works offline."): FeatureItem =
            FeatureItem(
                id = id, title = title, category = cat, description = desc, voiceExamples = say,
                permissions = if (needsA11y) listOf("AccessibilityService") else emptyList(),
                status = if (needsA11y && !a11y) FeatureStatus.NEEDS_SETUP else FeatureStatus.READY,
                statusReason = if (needsA11y && !a11y) "Turn on Meghana in Accessibility settings. $note" else note
            )
        return listOf(
            f("wake", "Wake up Meghana", A, "Say her name, then your command. Works with the screen off if Wake word is on in Settings.",
                listOf("Meghana", "Hey Meghana", "Ok Meghana")),
            f("ai", "Ask anything", A, "Answers questions with Gemini when online; offline she handles time, date and all device commands.",
                listOf("What time is it", "What is today's date", "Who are you"),
                note = if (keyReady) "Cloud answers need internet. Time/date work offline." else "Add a Gemini key in Settings for cloud answers. Time/date work offline."),

            f("torch_on", "Flashlight ON", D, "Turns the torch on.", listOf("Turn on flashlight", "Flashlight on", "Torch on")),
            f("torch_off", "Flashlight OFF", D, "Turns the torch off.", listOf("Turn off flashlight", "Flashlight off", "Torch off")),
            f("vol_up", "Volume up", D, "Raises media volume.", listOf("Volume up", "Increase volume", "Louder")),
            f("vol_down", "Volume down", D, "Lowers media volume.", listOf("Volume down", "Decrease volume", "Quieter")),
            f("vol_set", "Mute, max or exact volume", D, "Mute, unmute, full volume or a percentage.", listOf("Mute", "Max volume", "Set volume to 50 percent")),
            f("bright", "Brightness", D, "Needs the 'Modify system settings' permission once.", listOf("Increase brightness", "Brightness down", "Set brightness to 50 percent")),
            f("shot", "Screenshot", D, "Saves a screenshot to Pictures.", listOf("Take screenshot", "Screenshot", "Capture screen"), needsA11y = true),
            f("split", "Split screen", D, "Opens two apps one above the other.", listOf("Split screen YouTube and WhatsApp", "Split screen Chrome and Maps", "Split screen"), needsA11y = true),
            f("close_all", "Close all background apps", D, "Clears Recents and background processes.", listOf("Close all apps", "Close all background apps", "Clear recent apps"), needsA11y = true),
            f("recents", "Recent apps", D, "Shows the app switcher.", listOf("Recent apps", "Show recent apps", "Open recents"), needsA11y = true),
            f("notif", "Notifications & quick settings", D, "Pulls down the panels.", listOf("Show notifications", "Quick settings", "Open quick settings"), needsA11y = true),
            f("panels", "Wi-Fi, Bluetooth, hotspot", D, "Opens the panel. Android only lets you flip the switch yourself.", listOf("Turn on wifi", "Bluetooth settings", "Hotspot settings")),
            f("camera", "Camera", D, "Opens the camera.", listOf("Open camera", "Take photo", "Camera")),
            f("home_back", "Home & Back", D, "Presses the Home or Back button.", listOf("Go home", "Go back", "Home screen"), needsA11y = true),

            f("lock", "Lock screen", S, "Locks the phone.", listOf("Lock", "Lock phone", "Lock screen"), needsA11y = true),
            f("unlock", "Unlock screen", S, "Wakes the phone and enters your saved PIN. Save the PIN in Privacy & Security first.", listOf("Unlock phone", "Open lock", "Unlock"), needsA11y = true),

            f("open_app", "Open any app", P, "Opens any installed app by name.", listOf("Open YouTube", "Launch Spotify", "Open WhatsApp")),
            f("call", "Call a contact", P, "Calls by name. If several match, she reads them out.", listOf("Call Ravi", "Call mom", "Call 9876543210")),
            f("answer", "Answer a call", P, "Needs the default phone role.", listOf("Answer call", "Accept call", "Pick up")),
            f("reject", "Reject a call", P, "Needs the default phone role.", listOf("Reject call", "Decline call", "Cut call")),

            f("music", "Play music", Z, "Plays songs stored on your phone. Allow music access once.", listOf("Play music", "Play Believer song", "Play some music")),
            f("music_ctl", "Pause, resume, next, previous", Z, "Controls the player, YouTube and Reels.", listOf("Pause", "Next song", "Previous song"),
                note = "Works offline. Turn on Notification Access for music apps."),
            f("alarm", "Set alarm", Z, "Sets a real alarm in your Clock app.", listOf("Set alarm for 6 am", "Set an alarm 7:30 pm", "Set alarm for 5 am wake up")),
            f("timer", "Set timer", Z, "Starts a timer in your Clock app.", listOf("Set timer for 5 minutes", "Set a timer 30 seconds", "Set timer for 1 hour")),
            f("remind", "Reminder", Z, "Reminds you inside the app.", listOf("Remind me to drink water in 10 min", "Remind me to call Ravi in 30 min", "Remind me to take a break in 20 min")),
            f("note", "Notes & shopping list", Z, "Saves to the Notes tab.", listOf("Take a note buy milk", "Note meeting at 5", "Add eggs to my shopping list")),
            f("calc", "Calculator & converter", Z, "Maths and unit conversion.", listOf("Calculate 25 + 17", "Convert 10 km to miles", "Calculate 120 / 5")),
            f("fun", "Coin, dice, random number", Z, "Quick randomizers.", listOf("Flip a coin", "Roll a dice", "Random number between 1 and 100")),
            f("battery", "Battery level", Z, "Tells you battery % and charging state.", listOf("Battery", "Battery level", "Charge level")),
            f("weather", "Weather", Z, "Needs internet.", listOf("Weather", "Weather in Hyderabad", "Weather for Warangal"), note = "Needs internet."),

            f("type", "Voice typing & send", M, "Types what you say into the open text box.", listOf("Start typing", "Type I am on my way", "Send"), needsA11y = true),
            f("clear_text", "Clear typed text", M, "Erases the text box.", listOf("Clear text", "Delete text", "Erase text"), needsA11y = true),
            f("wa", "WhatsApp", M, "Opens a chat, sends a message or starts a video call.", listOf("WhatsApp Ravi saying hello", "WhatsApp video call Ravi", "Open WhatsApp")),
            f("upi", "UPI payment", M, "Asks you to confirm. You enter the PIN yourself.", listOf("Pay 250 to Ravi on PhonePe", "Pay 100 to Anil on Google Pay", "Send 50 to Ravi")),
            f("save_contact", "Save a contact", P, "Saves a name and number.", listOf("Save contact Mom number 9876543210", "Save contact Ravi number 9123456780", "Save contact Anil phone 9000011111")),
            f("search", "Search in any app", Z, "Searches in the app you name, or the web.", listOf("Search cats on YouTube", "Search pizza near me", "Open Chrome and search weather")),
            f("lang", "Switch language", A, "Switches between English and Telugu.", listOf("Let's continue in English", "Telugu lo matladu", "Continue in Telugu")),

            // v15 smart pack
            f("smart_remind", "Smart reminders", Z, "Real reminders with natural times. They ring with a notification and voice even when the app is closed, and survive a restart.",
                listOf("Remind me to call Mom at 6 pm", "Remind me tomorrow at 7 am to go for a walk", "Remind me to drink water in half an hour")),
            f("lists", "Read or clear your lists", Z, "Reads your shopping list, notes or reminders aloud.",
                listOf("Read my shopping list", "What are my reminders", "Clear my shopping list")),
            f("briefing", "Morning briefing & night mode", A, "Time, battery, weather, today's reminders and shopping list. Night mode reads tomorrow's reminders and turns on Do Not Disturb.",
                listOf("Start my day", "Morning briefing", "Good night")),
            f("navigate", "Turn-by-turn navigation", P, "Starts Google Maps navigation by car, bike, cycle or walking.",
                listOf("Navigate to Hanamkonda bus stand", "Directions to Charminar by walk", "Take me to Kazipet station on bike")),
            f("sms", "Send an SMS", M, "Fills in the message; you tap Send.",
                listOf("Text Ravi saying I'm on my way", "Send SMS to Mom saying reached", "Message Anil saying call me")),
            f("read_notif", "Read my notifications", A, "Reads your latest messages and alerts.",
                listOf("Read my notifications", "Who messaged me", "Any new messages"), note = "Works offline. Needs Notification Access."),
            f("dnd", "Do Not Disturb, silent, vibrate", D, "Allow Do Not Disturb access once.",
                listOf("Turn on do not disturb", "Silent mode", "Put phone on vibrate")),
            f("money", "EMI, GST, tips & discounts", Z, "Indian-format money maths, fully offline.",
                listOf("EMI for 5 lakh at 9 percent for 5 years", "18 percent GST on 5000", "20 percent off 1500")),
            f("countdown", "Days until", Z, "Counts days to a date or festival.",
                listOf("How many days until Christmas", "Days left until 15 August", "Days to new year")),
            f("voice_ctl", "Repeat & speaking speed", A, "Repeats her last answer or changes how fast she talks.",
                listOf("Repeat that", "Speak slower", "Talk faster")),
            f("help", "What can you do?", A, "A quick spoken tour of her skills.", listOf("What can you do", "Help", "What can I say"))
        )
    }

    fun toggleListening() {
        if (_isLiveConversationActive.value || liveVoiceClient.isSessionActive) {
            stopRealTimeConversation()
            return
        }
        if (_assistantState.value == AssistantState.LISTENING) {
            _isContinuousDictationActive.value = false
            controller.hardResetRecognizer()
            _assistantState.value = AssistantState.IDLE
        } else {
            controller.stopSpeaking()
            WakeBridge.pauseWakeListening()
            conversationMode = true
            controller.startListeningSilent(settings.value.languageTag)
        }
    }

    fun startRealTimeConversation() {
        viewModelScope.launch(safeHandler) {
            val apiKey = cachedApiKey.ifBlank { settingsStore.getDecryptedApiKey().also { cachedApiKey = it } }
            val cur = settings.value
            if (apiKey.isNotBlank() && (cur.engineMode == AiEngineMode.GEMINI_LIVE || cur.engineMode == AiEngineMode.AUTO_HYBRID)) {
                controller.stopSpeaking()
                controller.hardResetRecognizer()
                WakeBridge.pauseWakeListening()
                _isLiveConversationActive.value = true
                liveVoiceClient.startLiveConversation(apiKey, cur)
            } else {
                // Fallback to silent continuous turn-taking if offline / no Gemini key
                controller.startListeningSilent(cur.languageTag)
            }
        }
    }

    fun stopRealTimeConversation() {
        _isLiveConversationActive.value = false
        liveVoiceClient.stopLiveConversation()
    }

    fun stopSpeaking() {
        controller.stopSpeaking()
    }

    fun triggerOverlayPopup() {
        val ctx = getApplication<Application>()
        if (!NexaOverlayService.canDrawOverlay(ctx)) {
            NexaOverlayService.openOverlayPermissionSettings(ctx)
            return
        }
        NexaOverlayService.showPopup(
            context = ctx,
            state = AssistantState.LISTENING,
            headline = "Hmm, tell me",
            subText = "Say \"Meghana\", \"Hey Meghana\", or \"Ok Meghana\""
        )
    }

    fun onFinalSpeechHeard(finalText: String) {
        val exact = finalText.trim()
        _liveTranscript.value = ""
        if (exact.isEmpty()) {
            _assistantState.value = AssistantState.IDLE
            return
        }
        val curVoiceSettings = settings.value
        if (curVoiceSettings.onlyOwnerVoice) {
            val verdict = if (curVoiceSettings.ownerVoiceprintCsv.isNotBlank()) controller.verifyOwner(curVoiceSettings.ownerVoiceprintCsv) else null
            val notOwner = when {
                verdict != null -> !verdict
                curVoiceSettings.ownerVoiceEnergyBaseline > 0f ->
                    kotlin.math.abs(controller.lastRmsDb - curVoiceSettings.ownerVoiceEnergyBaseline) > 6.5f
                else -> false
            }
            if (notOwner) {
                if (conversationMode) {
                    controller.startListeningSilent(curVoiceSettings.languageTag)
                } else {
                    _assistantState.value = AssistantState.IDLE
                }
                return
            }
        }
        _lastHeardExact.value = exact
        lastHeardAt = System.currentTimeMillis()

        val curSettings = settings.value
        val endTalk = exact.lowercase().replace(Regex("""[.,!?]"""), " ").replace(Regex("""\s+"""), " ").trim()
        val isBye = Regex("""^(?:ok(?:ay)?\s+)?(?:bye|by|goodbye|good bye|బై|బాయ్|గుడ్ బై)\b.*$""").matches(endTalk)
        val isThanks = endTalk.split(" ").size <= 6 && Regex(
            """^(?:ok(?:ay)?\s+)?(?:thanks?|thank you|thanks a lot|thank you so much|thanks meghana|thank you meghana|that'?s all|that is all|that'?s it|no thanks|no thank you|nothing else|stop listening|థాంక్స్|థాంక్ యు|ధన్యవాదాలు)(?:\s+(?:meghana|meghna|rama))?$"""
        ).matches(endTalk)
        if (conversationMode &&
            !_isContinuousDictationActive.value &&
            _pendingWhatsAppChoices.value.isEmpty() &&
            _pendingContactChoices.value.isEmpty() &&
            _pendingAction.value == null &&
            (isBye || isThanks)
        ) {
            conversationMode = false
            viewModelScope.launch(safeHandler) {
                respond(if (isBye) "Okay, bye." else "You're welcome.", "Meghana", curSettings, autoListenAfter = false, insertDb = false)
                delay(700L)
                NexaMediaNotificationListener.resumeIfPausedByNexa(getApplication())
            }
            return
        }
        val stripped = when (val wake = router.matchWakePhrase(exact, curSettings)) {
            is WakeMatchResult.WakeOnly -> {
                conversationMode = true
                if (_isContinuousDictationActive.value) {
                    controller.startListeningSilent(curSettings.languageTag)
                    return
                }
                viewModelScope.launch(safeHandler) {
                    val greeting = NexaLanguage.greeting(curSettings.languageTag)
                    db.chatDao().insert(ChatMessageEntity(sender = "user", text = exact, engineUsed = "Wake Word"))
                    db.chatDao().insert(ChatMessageEntity(sender = "riya", text = greeting, engineUsed = "Meghana Wake"))
                    val apiKey = cachedApiKey.ifBlank { settingsStore.getDecryptedApiKey().also { cachedApiKey = it } }
                    if (apiKey.isNotBlank() && curSettings.engineMode == AiEngineMode.GEMINI_LIVE) {
                        startRealTimeConversation()
                    } else {
                        // Say "Hmm, tell me" right away (no network involved), then open the mic.
                        respond(greeting, "Meghana Wake", curSettings, autoListenAfter = true, insertDb = false)
                    }
                }
                return
            }
            is WakeMatchResult.WakeWithCommand -> wake.command
            is WakeMatchResult.NoWakePhrase -> exact
        }

        if (_isContinuousDictationActive.value) {
            handleContinuousDictationUtterance(stripped, curSettings)
            return
        }

        if (resolvePendingContactReply(stripped, curSettings)) {
            return
        }

        if (resolvePendingWhatsAppReply(stripped, curSettings)) {
            return
        }

        submitCommand(stripped, fromVoice = true)
    }

    private fun handleContinuousDictationUtterance(utterance: String, curSettings: RiyaSettings) {
        val lower = utterance.lowercase().trim()
        val a11y = NexaAccessibilityService.instance

        when {
            lower in setOf("stop", "stop typing", "stop dictation", "cancel dictation", "exit typing") -> {
                _isContinuousDictationActive.value = false
                viewModelScope.launch(safeHandler) {
                    respond("Dictation stopped.", "Voice Typing", curSettings, autoListenAfter = conversationMode)
                }
            }
            lower in setOf("send", "send it", "send message", "send now", "submit") -> {
                _isContinuousDictationActive.value = false
                val sent = a11y?.clickSendButtonInActiveApp() == true
                viewModelScope.launch(safeHandler) {
                    respond(
                        if (sent) "Sent." else "Couldn't find a Send button on this screen.",
                        "Voice Send",
                        curSettings,
                        autoListenAfter = conversationMode
                    )
                }
            }
            lower in setOf("clear text", "delete all", "erase all") -> {
                a11y?.clearActiveInputText()
                controller.startListeningSilent(curSettings.languageTag)
            }
            else -> {
                if (a11y == null) {
                    _isContinuousDictationActive.value = false
                    viewModelScope.launch(safeHandler) {
                        respond("Enable Meghana Accessibility service to type into other apps.", "Voice Typing", curSettings, autoListenAfter = conversationMode)
                    }
                    return
                }
                val formatted = formatSpokenPunctuation(utterance)
                val typed = a11y.typeTextInActiveApp(formatted, append = true)
                if (typed) {
                    controller.startListeningSilent(curSettings.languageTag)
                } else {
                    _isContinuousDictationActive.value = false
                    viewModelScope.launch(safeHandler) {
                        respond("Tap a text box first, then say start typing.", "Voice Typing", curSettings, autoListenAfter = conversationMode)
                    }
                }
            }
        }
    }

    private fun formatSpokenPunctuation(raw: String): String {
        return raw
            .replace(Regex("""\s*\bcomma\b""", RegexOption.IGNORE_CASE), ",")
            .replace(Regex("""\s*\b(?:full stop|period)\b""", RegexOption.IGNORE_CASE), ".")
            .replace(Regex("""\s*\bquestion mark\b""", RegexOption.IGNORE_CASE), "?")
            .replace(Regex("""\s*\bexclamation mark\b""", RegexOption.IGNORE_CASE), "!")
            .replace(Regex("""\s*\bnew line\b""", RegexOption.IGNORE_CASE), "\n")
            .trim()
    }

    fun submitCommand(rawText: String, fromVoice: Boolean = false, planned: Boolean = false) {
        val trimmed = rawText.trim()
        if (awaitingSplitScreenApps && trimmed.isNotEmpty()) {
            awaitingSplitScreenApps = false
            val parts = trimmed.split(Regex("""\s+(?:and|with|plus|&|\+|/)\s+""", RegexOption.IGNORE_CASE), limit = 2)
            val a1 = parts.getOrNull(0)?.trim().orEmpty()
            val a2 = parts.getOrNull(1)?.trim().orEmpty()
            if (a1.isNotEmpty() && a2.isNotEmpty()) {
                launchSplitScreenPair(a1, a2)
                return
            } else {
                awaitingSplitScreenApps = true
                val cur = settings.value
                viewModelScope.launch(safeHandler) { respond("Please tell me two app names, for example: YouTube and WhatsApp.", "Split Screen", cur, autoListenAfter = true) }
                return
            }
        }


        if (trimmed.isEmpty()) return
        _lastError.value = null

        viewModelScope.launch(safeHandler) {
            val curSettings = settings.value
            val stripped = when (val w = router.matchWakePhrase(trimmed, curSettings)) {
                is WakeMatchResult.WakeOnly -> {
                    respond(NexaLanguage.greeting(curSettings.languageTag), "Meghana Wake", curSettings, autoListenAfter = true)
                    return@launch
                }
                is WakeMatchResult.WakeWithCommand -> w.command
                is WakeMatchResult.NoWakePhrase -> trimmed
            }

            if (!planned) {
                db.chatDao().insert(
                    ChatMessageEntity(
                        sender = "user",
                        text = stripped,
                        engineUsed = if (fromVoice) "Voice (Exact)" else "Text"
                    )
                )
            }
            _assistantState.value = AssistantState.THINKING

            val subCommands = router.splitCompoundCommands(stripped)
            cmdLoop@ for (singleCmd in subCommands) {
                when (val intent = router.parseIntent(singleCmd, curSettings)) {
                    is CommandIntent.SwitchLanguage -> {
                        settingsStore.updateSettings { it.copy(languageTag = intent.languageTag) }
                        val newSettings = curSettings.copy(languageTag = intent.languageTag)
                        val msg = if (NexaLanguage.isTelugu(intent.languageTag)) NexaLanguage.SWITCHED_TE else NexaLanguage.SWITCHED_EN
                        respond(msg, "Language", newSettings, autoListenAfter = true)
                    }
                    is CommandIntent.NavigateHome -> {
                        val a11y = NexaAccessibilityService.instance
                        if (AppForeground.visible) {
                            _navigationEvent.tryEmit("home")
                        } else if (a11y != null) {
                            a11y.pressHome()
                        } else {
                            runCatching {
                                getApplication<Application>().startActivity(
                                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        respond("Going home.", "Navigation", curSettings, autoListenAfter = conversationMode)
                    }
                    is CommandIntent.NavigateBack -> {
                        val a11y = NexaAccessibilityService.instance
                        if (AppForeground.visible) {
                            _navigationEvent.tryEmit("back")
                            respond("Going back.", "Navigation", curSettings, autoListenAfter = conversationMode)
                        } else if (a11y != null) {
                            a11y.pressBack()
                            respond("Going back.", "Navigation", curSettings, autoListenAfter = conversationMode)
                        } else {
                            respond(
                                "Enable Meghana Accessibility service so I can press Back in other apps.",
                                "Navigation", curSettings, autoListenAfter = conversationMode
                            )
                        }
                    }
                    is CommandIntent.SearchInApp -> {
                        // Unknown app name ("search pizza in chennai") -> treat the whole thing as the query.
                        val appKnown = intent.appName == null ||
                            controller.resolveInstalledApp(intent.appName) != null ||
                            intent.appName.lowercase().replace(" ", "") in setOf("google", "web", "theweb", "internet")
                        val outcome = if (appKnown) controller.searchInApp(intent.appName, intent.query)
                        else controller.searchInApp(null, intent.rawQuery)
                        respond(outcome.message, "Search", curSettings, autoListenAfter = conversationMode)
                    }
                    is CommandIntent.LockPhone -> {
                        val locked = NexaAccessibilityService.instance?.lockDeviceScreen() == true
                        respond(
                            if (locked) "Locked." else "Enable Meghana Accessibility service first so I can lock the screen.",
                            "Device Lock",
                            curSettings,
                            autoListenAfter = conversationMode
                        )
                    }
                    is CommandIntent.TakeScreenshot -> {
                        val a11y = NexaAccessibilityService.instance
                        if (a11y == null) {
                            respond(
                                "Enable Meghana Accessibility service first so I can take a screenshot.",
                                "Screenshot",
                                curSettings,
                                autoListenAfter = conversationMode
                            )
                        } else {
                            a11y.captureScreenNow { _, msg ->
                                viewModelScope.launch {
                                    respond(msg, "Screenshot", settings.value, autoListenAfter = conversationMode)
                                }
                            }
                        }
                    }
                    is CommandIntent.SplitScreen -> {
                        val a1 = intent.app1?.trim().orEmpty()
                        val a2 = intent.app2?.trim().orEmpty()
                        if (a1.isBlank() || a2.isBlank()) {
                            awaitingSplitScreenApps = true
                            respond(
                                "Which two apps do you want in split screen? Say the two app names.",
                                "Split Screen",
                                curSettings,
                                autoListenAfter = true
                            )
                        } else {
                            launchSplitScreenPair(a1, a2)
                        }
                    }
                    is CommandIntent.UnlockPhone -> {
                        run {
                            val spokenPass = intent.spokenPassphrase?.trim().orEmpty()
                            val hasExplicitVault = settingsStore.hasVaultPassphrase()
                            if (hasExplicitVault && spokenPass.isNotEmpty() && !settingsStore.verifyVaultPassphrase(spokenPass)) {
                                respond("Wrong unlock passphrase.", "Security Guard", curSettings, autoListenAfter = conversationMode)
                            } else {
                                controller.wakeAndRequestUnlock(activityRef?.get())
                                delay(350L)
                                val km = getApplication<Application>().getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
                                val reply = if (!km.isKeyguardLocked) {
                                    "Unlocked."
                                } else {
                                    val pin = settingsStore.getDevicePin()
                                    val a11y = NexaAccessibilityService.instance
                                    when {
                                        pin.isEmpty() -> "Screen woken. Save your phone PIN in Meghana Settings so I can enter it."
                                        a11y == null -> "Screen woken. Enable Meghana Accessibility service so I can enter your PIN."
                                        else -> {
                                            val entered = a11y.unlockWithPin(pin)
                                            delay(700L)
                                            when {
                                                !km.isKeyguardLocked -> "Unlocked."
                                                entered -> "PIN entered, but phone is still locked. Check your saved PIN in Settings."
                                                else -> "Could not reach the lock screen PIN pad on this phone. Please unlock manually."
                                            }
                                        }
                                    }
                                }
                                respond(reply, "Security Guard", curSettings, autoListenAfter = conversationMode)
                            }
                        }
                    }
                    is CommandIntent.AnswerIncomingCall -> {
                        val answered = NexaInCallService.instance?.answerRingingCallNow() == true
                        respond(
                            if (answered) "Answering call." else "No ringing call found or Android requires default phone role to answer.",
                            "Call Control",
                            curSettings,
                            autoListenAfter = conversationMode
                        )
                    }
                    is CommandIntent.RejectIncomingCall -> {
                        val rejected = NexaInCallService.instance?.rejectRingingCallNow() == true
                        respond(
                            if (rejected) "Call rejected." else "No ringing call found or Android requires default phone role to reject.",
                            "Call Control",
                            curSettings,
                            autoListenAfter = conversationMode
                        )
                    }
                    is CommandIntent.DictateText -> {
                        val a11y = NexaAccessibilityService.instance
                        if (a11y == null) {
                            respond("Enable Meghana Accessibility service first so I can type into other apps.", "Voice Typing", curSettings, autoListenAfter = conversationMode)
                        } else {
                            _isContinuousDictationActive.value = true
                            if (intent.sentence.isNotBlank()) {
                                a11y.typeTextInActiveApp(formatSpokenPunctuation(intent.sentence), append = true)
                            }
                            controller.startListeningSilent(curSettings.languageTag)
                        }
                    }
                    is CommandIntent.ClearTypedText -> {
                        val cleared = NexaAccessibilityService.instance?.clearActiveInputText() == true
                        respond(if (cleared) "Cleared." else "No active text box found.", "Voice Typing", curSettings)
                    }
                    is CommandIntent.SendActiveMessage -> {
                        val sent = NexaAccessibilityService.instance?.clickSendButtonInActiveApp() == true
                        respond(
                            if (sent) "Sent." else "Couldn't find a Send button on this screen.",
                            "Voice Send",
                            curSettings,
                            autoListenAfter = conversationMode
                        )
                    }
                    is CommandIntent.SaveContact -> {
                        val norm = intent.name.lowercase().trim()
                        db.contactDao().upsert(SavedContactEntity(norm, intent.name.trim(), intent.phone.trim()))
                        respond("Saved ${intent.name} (${intent.phone}) to Meghana contacts.", "Contacts", curSettings)
                    }
                    is CommandIntent.AddNote -> {
                        db.noteReminderDao().insert(NoteReminderEntity(type = intent.listName, content = intent.content))
                        respond("Added ${intent.content} to ${intent.listName}.", "Notes", curSettings)
                    }
                    is CommandIntent.AddReminder -> {
                        val trigger = System.currentTimeMillis() + intent.minutesFromNow * 60_000L
                        val newId = db.noteReminderDao().insert(
                            NoteReminderEntity(type = "reminder", content = intent.content, triggerAtMillis = trigger)
                        )
                        ReminderScheduler.schedule(getApplication<Application>(), newId, intent.content, trigger)
                        respond("Reminder set for ${intent.minutesFromNow} minutes: ${intent.content}.", "Reminders", curSettings)
                    }
                    is CommandIntent.SetTimer -> {
                        db.noteReminderDao().insert(
                            NoteReminderEntity(
                                type = "timer",
                                content = intent.label,
                                triggerAtMillis = System.currentTimeMillis() + intent.seconds * 1000L
                            )
                        )
                        val ok = offline.setTimer(intent.seconds, intent.label)
                        respond(if (ok) "Timer set for ${intent.label}." else "Saved the timer, but no clock app could start it.", "Timer", curSettings)
                    }
                    is CommandIntent.SetAlarm -> {
                        val timeLabel = "%02d:%02d".format(intent.hour24, intent.minute)
                        db.noteReminderDao().insert(
                            NoteReminderEntity(type = "alarm", content = "${intent.label} at $timeLabel")
                        )
                        val ok = offline.setAlarm(intent.hour24, intent.minute, intent.label)
                        respond(if (ok) "Alarm set for $timeLabel." else "Saved the alarm, but no clock app could set it.", "Alarm", curSettings)
                    }
                    is CommandIntent.Calculate -> {
                        val res = router.evaluateSimpleMath(intent.expression)
                        val reply = if (res != null) {
                            val formatted = if (res % 1.0 == 0.0) res.toLong().toString() else "%.4f".format(res)
                            "${intent.expression} equals $formatted."
                        } else {
                            "I couldn't evaluate \"${intent.expression}\"."
                        }
                        respond(reply, "Calculator", curSettings)
                    }
                    is CommandIntent.ConvertUnit -> {
                        val converted = router.convertUnit(intent.value, intent.fromUnit, intent.toUnit)
                            ?: "Unsupported conversion from ${intent.fromUnit} to ${intent.toUnit}."
                        respond(converted, "Converter", curSettings)
                    }
                    is CommandIntent.CoinOrDice -> {
                        respond(router.rollCoinOrDice(intent.isCoin, intent.sides), "Randomizer", curSettings)
                    }
                    is CommandIntent.RandomNumber -> {
                        respond(router.randomBetween(intent.min, intent.max), "Randomizer", curSettings)
                    }
                    is CommandIntent.BatteryCheck -> {
                        respond(controller.getBatterySummary(), "Battery", curSettings)
                    }
                    is CommandIntent.WeatherCheck -> {
                        respond(
                            if (offline.isOnline()) router.fetchWeather(intent.city) else "Weather needs internet, and you're offline right now.",
                            "Open-Meteo", curSettings
                        )
                    }
                    is CommandIntent.CallContact -> {
                        handleCallRequest(intent.query, curSettings)
                    }
                    is CommandIntent.WhatsAppAction -> {
                        handleWhatsAppRequest(intent.contactOrPhone, intent.message, curSettings)
                    }
                    is CommandIntent.UpiPayment -> {
                        _pendingAction.value = PendingActionProposal(
                            id = UUID.randomUUID().toString(),
                            kind = ActionKind.UPI_PAYMENT,
                            title = "Confirm UPI Payment (${intent.appName})",
                            detail = "Pay ₹${intent.amount} to ${intent.recipient} via ${intent.appName}. Enter your UPI PIN manually inside the payment app.",
                            recipient = intent.recipient,
                            amount = intent.amount,
                            targetPackageOrUri = intent.appName
                        )
                        respond(
                            "Payment summary: ₹${intent.amount} to ${intent.recipient} on ${intent.appName}. Confirm to continue.",
                            "UPI Guard",
                            curSettings,
                            autoListenAfter = conversationMode
                        )
                    }
                    is CommandIntent.MediaAction -> {
                        val cmd = intent.command
                        val wasAutoPausedOnWake = NexaMediaNotificationListener.pausedByNexa
                        if (cmd == "pause" || cmd == "play") {
                            NexaMediaNotificationListener.pausedByNexa = false
                        }
                        if (cmd == "pause") {
                            conversationMode = false
                        }
                        val isSkip = cmd == "next" || cmd == "previous"
                        val a11y = NexaAccessibilityService.instance
                        val swipe = isSkip && when (intent.target) {
                            "reel" -> a11y != null
                            "any" -> a11y != null && NexaAccessibilityService.isReelsAppActive()
                            else -> false
                        }

                        if (swipe && a11y != null) {
                            val swiped = if (cmd == "next") a11y.swipeNextReel() else a11y.swipePreviousReel()
                            respond(
                                if (swiped) (if (cmd == "next") "Next." else "Previous.") else "Could not swipe reel.",
                                "Reels Gesture",
                                curSettings,
                                autoListenAfter = conversationMode
                            )
                        } else if (!isSkip && a11y != null && NexaAccessibilityService.isTapPauseAppActive()) {
                            // Reels/Shorts have no media session: a centre tap toggles play/pause.
                            val am = getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            val playingNow = am.isMusicActive
                            if (cmd == "toggle" && (playingNow || wasAutoPausedOnWake)) {
                                NexaMediaNotificationListener.pausedByNexa = false
                                conversationMode = false
                            }
                            val reply = when {
                                cmd == "pause" && !playingNow && wasAutoPausedOnWake -> "Paused."
                                cmd == "pause" && !playingNow -> "Already paused."
                                cmd == "play" && playingNow -> "Already playing."
                                else -> {
                                    if (!(cmd == "toggle" && !playingNow && wasAutoPausedOnWake)) {
                                        a11y.tapScreenCenter()
                                    }
                                    if (cmd == "pause" || (cmd == "toggle" && (playingNow || wasAutoPausedOnWake))) "Paused." else "Playing."
                                }
                            }
                            respond(reply, "Reels Gesture", curSettings, autoListenAfter = conversationMode)
                        } else if (isSkip && intent.target == "reel") {
                            respond(
                                "Turn on Meghana Accessibility in Android Settings to swipe reels.",
                                "Reels Gesture",
                                curSettings,
                                autoListenAfter = conversationMode
                            )
                        } else {
                            val app = getApplication<Application>()
                            val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            if (cmd == "toggle" && (am.isMusicActive || wasAutoPausedOnWake)) {
                                NexaMediaNotificationListener.pausedByNexa = false
                                conversationMode = false
                            }
                            val result = if (cmd == "pause" && wasAutoPausedOnWake && !am.isMusicActive) {
                                NexaMediaNotificationListener.MediaResult.SESSION
                            } else {
                                NexaMediaNotificationListener.dispatchMediaAction(app, cmd)
                            }
                            val hasAccess = NexaMediaNotificationListener.isNotificationAccessEnabled(app)
                            val reply = when {
                                result == NexaMediaNotificationListener.MediaResult.NO_PLAYER && !hasAccess -> {
                                    runCatching { NexaMediaNotificationListener.openNotificationAccessSettings(app) }
                                    "Please enable Notification Access for Meghana so I can control your music and videos."
                                }
                                result == NexaMediaNotificationListener.MediaResult.NO_PLAYER && cmd == "play" ->
                                    offline.playMusic("")
                                result == NexaMediaNotificationListener.MediaResult.NO_PLAYER ->
                                    "No active media player found."
                                else -> when (cmd) {
                                    "next" -> "Next."
                                    "previous" -> "Previous."
                                    "pause" -> "Paused."
                                    "play" -> "Playing."
                                    else -> "Done."
                                }
                            }
                            respond(reply, "Media Session", curSettings, autoListenAfter = conversationMode)
                        }
                    }
                    is CommandIntent.OpenApp -> {
                        val outcome = controller.openAnyInstalledApp(intent.appName)
                        respond(outcome.message, "App Launcher", curSettings, autoListenAfter = conversationMode)
                    }
                    is CommandIntent.Device -> {
                        val a = intent.action
                        val reply = when {
                            a == "flashlight_on" -> offline.flashlight("on")
                            a == "flashlight_off" -> offline.flashlight("off")
                            a == "flashlight_toggle" -> offline.flashlight("toggle")
                            a.startsWith("volume_") -> offline.volume(a.removePrefix("volume_"), intent.arg)
                            a.startsWith("brightness_") -> offline.brightness(a.removePrefix("brightness_"), intent.arg)
                            a.startsWith("panel_") -> offline.panel(a.removePrefix("panel_"))
                            a == "global_close_all" -> offline.closeAllBackgroundApps()
                            a.startsWith("global_") -> offline.global(a.removePrefix("global_"))
                            a == "camera" -> offline.openCamera()
                            a == "settings" -> offline.openSettings()
                            else -> "I can't do that yet."
                        }
                        val keepOpen = conversationMode && (a.startsWith("volume_") || a.startsWith("brightness_") || a.startsWith("flashlight"))
                        respond(reply, "Device", curSettings, autoListenAfter = keepOpen)
                    }
                    is CommandIntent.PlayMusic -> {
                        conversationMode = false
                        if (intent.appName != null) {
                            val outcome = controller.searchInApp(intent.appName, intent.query.ifBlank { "music" })
                            respond(outcome.message, "Music", curSettings, autoListenAfter = false)
                        } else {
                            respond(offline.playMusic(intent.query), "Music", curSettings, autoListenAfter = false)
                        }
                    }
                    is CommandIntent.CodeRequest -> {
                        conversationMode = true
                        val key = if (!offline.isOnline()) "" else cachedApiKey.ifBlank { settingsStore.getDecryptedApiKey().also { cachedApiKey = it } }
                        if (key.isBlank()) {
                            respond("I need internet and your Gemini key to write code.", "Code", curSettings, autoListenAfter = true)
                        } else {
                            val result = try { router.generateCode(intent.text, key, curSettings) } catch (e: Exception) { "" }
                            if (result.isBlank()) {
                                respond("Sorry, I couldn't write that code. Please try again.", "Code", curSettings, autoListenAfter = true)
                            } else {
                                val (_, ext) = com.riya.assistant.ai.CodeRequestParser.languageOf(intent.text)
                                runCatching {
                                    val dir = java.io.File(getApplication<Application>().filesDir, "code").apply { mkdirs() }
                                    val body = Regex("```[a-zA-Z+#]*\\n([\\s\\S]*?)```").find(result)?.groupValues?.get(1) ?: result
                                    java.io.File(dir, "meghana_" + System.currentTimeMillis() + "." + ext).writeText(body)
                                }
                                // Full code goes into the chat as a code card; only a short line is spoken.
                                db.chatDao().insert(ChatMessageEntity(sender = "riya", text = result, engineUsed = "Code"))
                                respond("Done. Your code is ready in the app.", "Code", curSettings, autoListenAfter = true, insertDb = false)
                            }
                        }
                    }
                    is CommandIntent.Smart -> {
                        handleSmart(intent.intent, curSettings)
                    }
                    is CommandIntent.AiPrompt -> {
                        conversationMode = true
                        // Long-term memory commands: "remember that ...", "what do you remember", "forget ..."
                        val memoryReply = com.riya.assistant.ai.AssistantMemory.handleVoiceCommand(intent.text)
                        if (memoryReply != null) {
                            respond(memoryReply, "Memory", curSettings, autoListenAfter = true)
                            continue@cmdLoop
                        }
                        // Agent mode: turn a free-form request into real phone actions, run in order
                        if (!planned && router.looksActionable(intent.text) && offline.isOnline() &&
                            curSettings.engineMode != com.riya.assistant.core.model.AiEngineMode.QWEN_OFFLINE
                        ) {
                            val agentKey = cachedApiKey.ifBlank { settingsStore.getDecryptedApiKey().also { cachedApiKey = it } }
                            if (agentKey.isNotBlank()) {
                                val plan = runCatching {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        router.planAgentActions(intent.text, agentKey, curSettings, messages.value.takeLast(6).map { it.sender to it.text })
                                    }
                                }.getOrNull()
                                val sensitive = Regex("^(pay|send \\d|whatsapp|call|unlock)\\b", RegexOption.IGNORE_CASE)
                                val valid = plan?.actions.orEmpty()
                                    .filter { router.parseIntent(it, curSettings) !is CommandIntent.AiPrompt }
                                    .take(5)
                                val steps = valid.filterNot { sensitive.containsMatchIn(it) } + valid.filter { sensitive.containsMatchIn(it) }
                                if (steps.isNotEmpty()) {
                                    db.chatDao().insert(
                                        ChatMessageEntity(sender = "riya", text = "On it: " + steps.joinToString("  \u2192  "), engineUsed = "Agent")
                                    )
                                    for ((idx, step) in steps.withIndex()) {
                                        submitCommand(step, fromVoice = false, planned = true)
                                        // a call / message / payment needs the user's attention, so it is always the last step
                                        if (idx == steps.lastIndex || sensitive.containsMatchIn(step)) break
                                        kotlinx.coroutines.delay(1400)
                                    }
                                    continue@cmdLoop
                                }
                            }
                        }
                        // Daily briefing: "good morning", "brief me", "what's my day"
                        if (Regex("""^(good morning|good afternoon|good evening|brief me|daily brief(ing)?|morning brief(ing)?|what'?s my day|give me (my )?(briefing|update))\b[ a-z]{0,12}$""", RegexOption.IGNORE_CASE)
                                .matches(intent.text.trim().trimEnd('.', '!', '?'))) {
                            val now = System.currentTimeMillis()
                            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                            val hello = when { hour < 12 -> "Good morning"; hour < 17 -> "Good afternoon"; else -> "Good evening" }
                            val date = java.text.SimpleDateFormat("EEEE, d MMMM, h:mm a", java.util.Locale.getDefault()).format(java.util.Date(now))
                            val weather = if (offline.isOnline())
                                runCatching { router.fetchWeather(curSettings.defaultCity) }.getOrDefault("")
                                    .takeIf { it.isNotBlank() && !it.startsWith("Weather lookup failed") } ?: ""
                            else ""
                            val upcoming = notesAndReminders.value
                                .filter { !it.isCompleted && it.triggerAtMillis != null && it.triggerAtMillis > now }
                                .sortedBy { it.triggerAtMillis }
                            val agenda = if (upcoming.isEmpty()) "You have nothing scheduled."
                                else "Coming up: " + upcoming.take(3).joinToString(". ") { it.content } + "."
                            val brief = listOf(
                                "$hello, ${curSettings.ownerName}. It's $date.",
                                weather,
                                agenda,
                                controller.getBatterySummary()
                            ).filter { it.isNotBlank() }.joinToString(" ")
                            respond(brief, "Briefing", curSettings, autoListenAfter = true)
                            continue@cmdLoop
                        }
                        val cached = router.cachedReply(intent.text)
                        val key = if (!offline.isOnline()) "" else cachedApiKey.ifBlank { settingsStore.getDecryptedApiKey().also { cachedApiKey = it } }
                        val canStream = key.isNotBlank() && curSettings.engineMode != com.riya.assistant.core.model.AiEngineMode.QWEN_OFFLINE
                        val recent = messages.value.takeLast(12).map { it.sender to it.text }
                        var streamedText = ""
                        var startedSpeaking = false
                        if (cached == null && canStream) {
                            try {
                                streamedText = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    router.streamReply(intent.text, key, curSettings, recent) { sentence ->
                                        controller.speakChunk(sentence, curSettings.languageTag, curSettings.speechRate, curSettings.speechPitch, first = !startedSpeaking)
                                        startedSpeaking = true
                                    }
                                }
                            } catch (e: Exception) {
                                // weak / no signal: fall through to the offline path below unless we already started talking
                            }
                        }
                        if (cached != null) {
                            respond(cached, "Meghana Cache", curSettings, autoListenAfter = true)
                        } else if (startedSpeaking) {
                            if (streamedText.isNotBlank()) {
                                db.chatDao().insert(ChatMessageEntity(sender = "riya", text = streamedText, engineUsed = "Gemini Stream"))
                                router.rememberReply(intent.text, streamedText)
                            }
                            controller.finishSpeakChunks { controller.startListeningSilent(curSettings.languageTag) }
                        } else {
                            val aiReply = router.generateResponse(intent.text, if (canStream) key else "", curSettings, recent)
                            router.rememberReply(intent.text, aiReply.text)
                            respond(aiReply.text.trim(), aiReply.engineUsed, curSettings, autoListenAfter = true)
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleCallRequest(rawQuery: String, curSettings: RiyaSettings) {
        val digitsOnly = rawQuery.filter { it.isDigit() || it == '+' }
        if (digitsOnly.length >= 7 && rawQuery.none { it.isLetter() }) {
            val res = controller.placeDirectOrDialCall(digitsOnly)
            respond(
                if (res == VoiceAndSystemController.CallLaunchResult.DIRECT_CALL_STARTED) "Calling $digitsOnly." else "Opening dialer for $digitsOnly.",
                "Call Dialer",
                curSettings,
                autoListenAfter = conversationMode
            )
            return
        }

        val deviceMatches = controller.searchDeviceContacts(rawQuery)
        val localMatches = contacts.value
            .filter { it.displayName.contains(rawQuery, ignoreCase = true) }
            .map { VoiceAndSystemController.ContactCandidate(it.displayName, it.phoneNumber) }

        val allMatches = (deviceMatches + localMatches)
            .distinctBy { "${it.displayName.lowercase()}|${it.phoneNumber}" }

        when {
            allMatches.isEmpty() -> {
                respond(
                    "I couldn't find anyone named $rawQuery in your contacts. Please tell me the phone number to call.",
                    "Contacts",
                    curSettings,
                    autoListenAfter = true
                )
            }
            allMatches.size == 1 -> {
                val chosen = allMatches.first()
                _pendingContactChoices.value = emptyList()
                val res = controller.placeDirectOrDialCall(chosen.phoneNumber)
                respond(
                    if (res == VoiceAndSystemController.CallLaunchResult.DIRECT_CALL_STARTED) "Calling ${chosen.displayName}." else "Opening dialer for ${chosen.displayName}.",
                    "Call Dialer",
                    curSettings,
                    autoListenAfter = conversationMode
                )
            }
            else -> {
                _pendingContactChoices.value = allMatches
                val spokenList = allMatches.mapIndexed { idx, c ->
                    "Option ${idx + 1}: ${c.displayName}, number ${c.phoneNumber.toCharArray().joinToString(" ")}"
                }.joinToString(". ")
                val prompt = "I found ${allMatches.size} contacts matching $rawQuery. $spokenList. Whom should I call, or tell me the number?"
                respond(prompt, "Contact Disambiguation", curSettings, autoListenAfter = true)
            }
        }
    }

    private fun resolvePendingContactReply(utterance: String, curSettings: RiyaSettings): Boolean {
        val choices = _pendingContactChoices.value
        if (choices.isEmpty()) return false

        val lower = utterance.lowercase().trim()
        if (lower in setOf("cancel", "stop", "never mind")) {
            _pendingContactChoices.value = emptyList()
            viewModelScope.launch(safeHandler) { respond("Call cancelled.", "Call Guard", curSettings, autoListenAfter = conversationMode) }
            return true
        }

        val indexMatch = when {
            Regex("""\b(1|one|first)\b""").containsMatchIn(lower) -> 0
            Regex("""\b(2|two|second)\b""").containsMatchIn(lower) -> 1
            Regex("""\b(3|three|third)\b""").containsMatchIn(lower) -> 2
            Regex("""\b(4|four|fourth)\b""").containsMatchIn(lower) -> 3
            else -> null
        }
        val picked = if (indexMatch != null && indexMatch in choices.indices) {
            choices[indexMatch]
        } else {
            choices.firstOrNull { lower.contains(it.displayName.lowercase()) }
        }

        if (picked != null) {
            _pendingContactChoices.value = emptyList()
            val res = controller.placeDirectOrDialCall(picked.phoneNumber)
            viewModelScope.launch(safeHandler) {
                val msg = if (res == VoiceAndSystemController.CallLaunchResult.DIRECT_CALL_STARTED) {
                    "Calling ${picked.displayName}."
                } else {
                    "Opening dialer for ${picked.displayName}."
                }
                respond(msg, "Call Dialer", curSettings, autoListenAfter = conversationMode)
            }
            return true
        }

        val spokenDigits = utterance.filter { it.isDigit() || it == '+' }
        if (spokenDigits.length >= 7) {
            _pendingContactChoices.value = emptyList()
            val res = controller.placeDirectOrDialCall(spokenDigits)
            viewModelScope.launch(safeHandler) {
                respond(
                    if (res == VoiceAndSystemController.CallLaunchResult.DIRECT_CALL_STARTED) "Calling $spokenDigits." else "Opening dialer for $spokenDigits.",
                    "Call Dialer",
                    curSettings,
                    autoListenAfter = conversationMode
                )
            }
            return true
        }

        return false
    }


    private suspend fun handleWhatsAppRequest(rawTarget: String, message: String?, curSettings: RiyaSettings) {
        val trimmed = rawTarget.trim()
        val directDigits = trimmed.filter { it.isDigit() }

        if (directDigits.length >= 7 && trimmed.none { it.isLetter() }) {
            val opened = controller.openWhatsAppChatForNumber(directDigits, message)
            respond(
                if (opened) "Opening WhatsApp for $directDigits." else "Could not open WhatsApp.",
                "WhatsApp",
                curSettings,
                autoListenAfter = conversationMode
            )
            return
        }

        val deviceMatches = controller.searchDeviceContacts(trimmed)
        val localMatches = contacts.value
            .filter { it.displayName.contains(trimmed, ignoreCase = true) }
            .map { VoiceAndSystemController.ContactCandidate(it.displayName, it.phoneNumber) }

        val allMatches = (deviceMatches + localMatches)
            .distinctBy { "${it.displayName.lowercase()}|${it.phoneNumber.filter { ch -> ch.isDigit() }}" }

        when {
            allMatches.isEmpty() -> {
                respond(
                    "I couldn't find any contact matching $trimmed. Please say the WhatsApp number.",
                    "WhatsApp",
                    curSettings,
                    autoListenAfter = true
                )
            }
            allMatches.size == 1 -> {
                val chosen = allMatches.first()
                _pendingWhatsAppChoices.value = emptyList()
                pendingWhatsAppMessage = null
                val opened = controller.openWhatsAppChatForNumber(chosen.phoneNumber, message)
                respond(
                    if (opened) "Opening WhatsApp for ${chosen.displayName}." else "Could not open WhatsApp for ${chosen.displayName}.",
                    "WhatsApp",
                    curSettings,
                    autoListenAfter = conversationMode
                )
            }
            else -> {
                _pendingWhatsAppChoices.value = allMatches
                pendingWhatsAppMessage = message
                val spokenOptions = allMatches.mapIndexed { idx, c ->
                    val digitsSpoken = c.phoneNumber.filter { it.isDigit() }.toCharArray().joinToString(" ")
                    "Option ${idx + 1}: ${c.displayName}, number $digitsSpoken"
                }.joinToString(". ")
                respond(
                    "I found ${allMatches.size} contacts matching $trimmed. $spokenOptions. Which one should I open on WhatsApp?",
                    "WhatsApp Disambiguation",
                    curSettings,
                    autoListenAfter = true
                )
            }
        }
    }

    private fun resolvePendingWhatsAppReply(utterance: String, curSettings: RiyaSettings): Boolean {
        val choices = _pendingWhatsAppChoices.value
        if (choices.isEmpty()) return false

        val lower = utterance.lowercase().trim()
        if (lower in setOf("cancel", "stop", "never mind")) {
            _pendingWhatsAppChoices.value = emptyList()
            pendingWhatsAppMessage = null
            viewModelScope.launch(safeHandler) { respond("WhatsApp cancelled.", "WhatsApp", curSettings, autoListenAfter = conversationMode) }
            return true
        }

        val indexMatch = when {
            Regex("""\b(1|one|first)\b""").containsMatchIn(lower) -> 0
            Regex("""\b(2|two|second)\b""").containsMatchIn(lower) -> 1
            Regex("""\b(3|three|third)\b""").containsMatchIn(lower) -> 2
            Regex("""\b(4|four|fourth)\b""").containsMatchIn(lower) -> 3
            else -> null
        }

        val picked = if (indexMatch != null && indexMatch in choices.indices) {
            choices[indexMatch]
        } else {
            choices.firstOrNull { lower.contains(it.displayName.lowercase()) }
        }

        if (picked != null) {
            val msg = pendingWhatsAppMessage
            _pendingWhatsAppChoices.value = emptyList()
            pendingWhatsAppMessage = null
            viewModelScope.launch(safeHandler) {
                val opened = controller.openWhatsAppChatForNumber(picked.phoneNumber, msg)
                respond(
                    if (opened) "Opening WhatsApp for ${picked.displayName}." else "Could not open WhatsApp for ${picked.displayName}.",
                    "WhatsApp",
                    curSettings,
                    autoListenAfter = conversationMode
                )
            }
            return true
        }

        val digits = utterance.filter { it.isDigit() }
        if (digits.length >= 7) {
            val msg = pendingWhatsAppMessage
            _pendingWhatsAppChoices.value = emptyList()
            pendingWhatsAppMessage = null
            viewModelScope.launch(safeHandler) {
                val opened = controller.openWhatsAppChatForNumber(digits, msg)
                respond(
                    if (opened) "Opening WhatsApp for $digits." else "Could not open WhatsApp for $digits.",
                    "WhatsApp",
                    curSettings,
                    autoListenAfter = conversationMode
                )
            }
            return true
        }

        return false
    }

    fun confirmPendingAction() {
        val proposal = _pendingAction.value ?: return
        _pendingAction.value = null
        viewModelScope.launch(safeHandler) {
            when (proposal.kind) {
                ActionKind.PHONE_CALL -> {
                    val res = controller.placeDirectOrDialCall(proposal.recipient.orEmpty())
                    db.chatDao().insert(
                        ChatMessageEntity(
                            sender = "riya",
                            text = if (res == VoiceAndSystemController.CallLaunchResult.DIRECT_CALL_STARTED) "Calling ${proposal.recipient}." else "Dialer opened.",
                            engineUsed = "Call Guard"
                        )
                    )
                }
                ActionKind.WHATSAPP_MESSAGE, ActionKind.WHATSAPP_CALL -> {
                    val ok = controller.launchWhatsAppMessageOrChat(proposal.recipient.orEmpty(), proposal.messageBody)
                    db.chatDao().insert(ChatMessageEntity(sender = "riya", text = if (ok) "WhatsApp opened." else "WhatsApp could not be opened.", engineUsed = "WhatsApp Guard"))
                }
                ActionKind.UPI_PAYMENT -> {
                    val ok = controller.launchUpiChooser(
                        recipient = proposal.recipient.orEmpty(),
                        amount = proposal.amount.orEmpty(),
                        preferredApp = proposal.targetPackageOrUri ?: settings.value.preferredUpiApp
                    )
                    db.chatDao().insert(
                        ChatMessageEntity(
                            sender = "riya",
                            text = if (ok) "Payment app opened. Please authorize manually with your UPI PIN." else "UPI launch failed.",
                            engineUsed = "UPI Guard"
                        )
                    )
                }
            }
        }
    }

    fun cancelPendingAction() {
        _pendingAction.value = null
        viewModelScope.launch(safeHandler) {
            db.chatDao().insert(ChatMessageEntity(sender = "riya", text = "Action cancelled.", engineUsed = "Safety Guard"))
        }
    }

    private fun launchSplitScreenPair(appName1: String, appName2: String) {
        viewModelScope.launch {
            val curSettings = settings.value
            val res1 = controller.openAnyInstalledApp(appName1)
            if (!res1.opened) {
                respond("Could not find $appName1. Tell me the two app names for split screen.", "Split Screen", curSettings, autoListenAfter = true)
                return@launch
            }
            kotlinx.coroutines.delay(500L)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                runCatching {
                    NexaAccessibilityService.instance?.performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
                    )
                }
            }
            kotlinx.coroutines.delay(700L)
            val res2 = controller.openAnyInstalledApp(appName2)
            val msg = if (res2.opened) {
                "Opening ${res1.matchedLabel ?: appName1} and ${res2.matchedLabel ?: appName2} in split screen."
            } else {
                "Opened ${res1.matchedLabel ?: appName1}, but could not find $appName2."
            }
            respond(msg, "Split Screen", curSettings, autoListenAfter = conversationMode)
        }
    }

    private suspend fun respond(
        text: String,
        engine: String,
        s: RiyaSettings,
        autoListenAfter: Boolean = s.silentAutoListen || conversationMode,
        insertDb: Boolean = true
    ) {
        if (insertDb) {
            db.chatDao().insert(ChatMessageEntity(sender = "riya", text = text, engineUsed = engine))
        }
        val appCtx = getApplication<Application>()
        if (!com.riya.assistant.core.AppForeground.visible && NexaOverlayService.canDrawOverlay(appCtx)) {
            NexaOverlayService.showPopup(
                context = appCtx,
                state = AssistantState.SPEAKING,
                headline = text,
                subText = if (conversationMode) "Say \"bye\" or \"thanks\" to finish" else "Meghana",
                compactCircle = false
            )
        }
        val shouldListen = autoListenAfter && _pendingAction.value == null
        controller.setVoiceStyle(s.selectedVoicePreset, s.selectedDeviceVoiceName, s.speechRate, s.speechPitch)
        controller.speak(
            text = NexaLanguage.spokenForm(text, s.languageTag),
            languageTag = s.languageTag,
            rate = s.speechRate,
            pitch = s.speechPitch,
            listenAfterDone = shouldListen,
            onDoneCallback = {
                if (_pendingAction.value == null) {
                    controller.startListeningSilent(s.languageTag)
                }
            }
        )
        if (_assistantState.value == AssistantState.THINKING) {
            _assistantState.value = AssistantState.IDLE
        }
    }

    fun saveSettings(updated: RiyaSettings, newApiKey: String?, newVaultPass: String? = null) {
        viewModelScope.launch(safeHandler) {
            val prevWake = settings.value.wakeWordEnabled
            val prevName = settings.value.assistantName
            settingsStore.updateSettings { updated }
            if (newApiKey != null) {
                settingsStore.saveApiKey(newApiKey)
                cachedApiKey = newApiKey.trim()
                _hasApiKey.value = cachedApiKey.isNotBlank()
            }
            val effectiveKey = newApiKey?.takeIf { it.isNotBlank() } ?: settingsStore.getDecryptedApiKey()
            if (effectiveKey.isNotBlank()) {
                WakeVariantGenerator.generateVariantsWithGemini(
                    name = updated.assistantName.ifBlank { "Meghana" },
                    apiKey = effectiveKey,
                    modelName = updated.geminiModel
                )
            }
            if (newVaultPass != null) {
                settingsStore.saveVaultPassphrase(newVaultPass)
                _hasVaultPass.value = newVaultPass.isNotBlank()
            }
            val ctx = getApplication<Application>()
            val svcIntent = Intent(ctx, RiyaVoiceForegroundService::class.java)
            if (updated.wakeWordEnabled && !prevWake) {
                val micOk = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (micOk) ContextCompat.startForegroundService(ctx, svcIntent)
            } else if (!updated.wakeWordEnabled && prevWake) {
                ctx.stopService(svcIntent)
            } else if (updated.wakeWordEnabled && !updated.assistantName.equals(prevName, ignoreCase = true)) {
                // New name: restart the wake service so it listens for the new name and its misspellings.
                ctx.stopService(svcIntent)
                delay(500L)
                val micOk = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (micOk) ContextCompat.startForegroundService(ctx, svcIntent)
            }
        }
    }

    fun deleteNoteOrReminder(id: Long) {
        viewModelScope.launch(safeHandler) {
            ReminderScheduler.cancel(getApplication<Application>(), id)
            db.noteReminderDao().deleteById(id)
        }
    }

    fun wipeAllLocalData() {
        viewModelScope.launch(safeHandler) {
            _isContinuousDictationActive.value = false
            controller.stopSpeaking()
            controller.hardResetRecognizer()
            db.chatDao().clearAll()
            db.noteReminderDao().getPendingReminders().forEach { ReminderScheduler.cancel(getApplication<Application>(), it.id) }
            db.noteReminderDao().clearAll()
            db.contactDao().clearAll()
            settingsStore.clearAllData()
            _hasApiKey.value = false
            _hasVaultPass.value = false
            _hasDevicePin.value = false
        }
    }

    fun calibrateOwnerVoice() {
        if (_isEnrollingVoice.value) return
        viewModelScope.launch(safeHandler) {
            _isEnrollingVoice.value = true
            WakeBridge.pauseWakeListening()
            controller.stopSpeaking()
            controller.hardResetRecognizer()
            val prompts = listOf(
                "Sample 1 of 3: Say \"Hey Meghana, it's me\"",
                "Sample 2 of 3: Say \"Meghana, open my apps\"",
                "Sample 3 of 3: Say \"Hey Meghana, how is today\""
            )
            val collected = mutableListOf<FloatArray>()
            for ((idx, prompt) in prompts.withIndex()) {
                _voiceEnrollmentStatus.value = prompt
                val vec = com.riya.assistant.voice.OwnerVoiceprintEngine.recordEnrollmentSample(
                    getApplication(), durationMs = 2200
                )
                if (vec != null) {
                    collected.add(vec)
                } else {
                    _voiceEnrollmentStatus.value = "Didn't hear sample ${idx + 1}. Tap Enroll again and speak clearly."
                    _isEnrollingVoice.value = false
                    startWakeServiceIfEnabled()
                    return@launch
                }
            }
            val merged = com.riya.assistant.voice.OwnerVoiceprintEngine.averageEmbeddings(collected)
            if (merged != null && merged.isNotEmpty()) {
                val csv = com.riya.assistant.voice.OwnerVoiceprintEngine.serialize(merged)
                settingsStore.updateSettings {
                    it.copy(
                        onlyOwnerVoice = true,
                        ownerVoiceprintCsv = csv,
                        ownerVoiceEnergyBaseline = if (controller.lastRmsDb > 0f) controller.lastRmsDb else 6.5f
                    )
                }
                _voiceEnrollmentStatus.value = "Voiceprint locked! Meghana will now respond only to your voice."
            } else {
                _voiceEnrollmentStatus.value = "Could not build voiceprint. Please try again."
            }
            _isEnrollingVoice.value = false
            startWakeServiceIfEnabled()
        }
    }

    /** Quick on/off for \"Only my voice\" (Home screen switch). */
    fun setOnlyOwnerVoice(on: Boolean) {
        viewModelScope.launch(safeHandler) {
            settingsStore.updateSettings { it.copy(onlyOwnerVoice = on) }
            _voiceEnrollmentStatus.value = when {
                !on -> "Only my voice is OFF: Meghana listens to everyone."
                settings.value.ownerVoiceprintCsv.isBlank() -> "Only my voice is ON. Tap Enroll so Meghana can learn your voice."
                else -> "Only my voice is ON."
            }
        }
    }

    fun clearOwnerVoiceprint() {
        viewModelScope.launch(safeHandler) {
            settingsStore.updateSettings {
                it.copy(ownerVoiceprintCsv = "", ownerVoiceEnergyBaseline = 0f)
            }
            _voiceEnrollmentStatus.value = "Voiceprint cleared."
        }
    }

    fun saveDevicePin(pin: String) {
        viewModelScope.launch(safeHandler) {
            val clean = pin.trim()
            settingsStore.saveDevicePin(clean)
            _hasDevicePin.value = clean.isNotEmpty()
        }
    }

    // ---------------- v15 smart pack ----------------

    private suspend fun handleSmart(si: SmartIntent, s: RiyaSettings) {
        val appCtx = getApplication<Application>()
        when (si) {
            is SmartIntent.Reminder -> {
                val at = SmartTools.toEpochMillis(si.at)
                val id = db.noteReminderDao().insert(NoteReminderEntity(type = "reminder", content = si.task, triggerAtMillis = at))
                ReminderScheduler.ensureChannel(appCtx)
                val exact = ReminderScheduler.schedule(appCtx, id, si.task, at)
                val tail = if (exact) "" else " It may ring a few minutes late until you allow Alarms & reminders for Meghana."
                respond("Okay, I'll remind you to ${si.task} ${SmartTools.whenSpoken(si.at)}.$tail", "Reminders", s)
            }
            is SmartIntent.Percent -> respond(SmartTools.percentReply(si), "Calculator", s)
            is SmartIntent.Emi -> respond(SmartTools.emiReply(si), "EMI Calculator", s)
            is SmartIntent.DaysUntil -> respond(SmartTools.daysUntilReply(si), "Calendar", s)
            is SmartIntent.ReadList -> {
                val items = db.noteReminderDao().getOpenByType(si.listType)
                val labels = if (si.listType == "reminder") {
                    items.map { r ->
                        val at = r.triggerAtMillis
                        if (at == null) r.content else {
                            val ldt = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), java.time.ZoneId.systemDefault())
                            "${r.content} ${SmartTools.whenSpoken(ldt)}"
                        }
                    }
                } else items.map { it.content }
                respond(SmartTools.listReply(si.listType, labels), "Notes", s)
            }
            is SmartIntent.ClearList -> {
                if (si.listType == "reminder") {
                    db.noteReminderDao().getPendingReminders().forEach { ReminderScheduler.cancel(appCtx, it.id) }
                }
                db.noteReminderDao().deleteByType(si.listType)
                val name = when (si.listType) { "shopping" -> "shopping list"; "note" -> "notes"; else -> "reminders" }
                respond("Cleared your $name.", "Notes", s)
            }
            is SmartIntent.Navigate -> {
                conversationMode = false
                respond(offline.navigate(si.destination, si.mode), "Maps", s, autoListenAfter = false)
            }
            is SmartIntent.SendSms -> {
                val digits = si.contact.filter { it.isDigit() || it == '+' }
                val target: VoiceAndSystemController.ContactCandidate? =
                    if (digits.length >= 7 && si.contact.none { it.isLetter() }) VoiceAndSystemController.ContactCandidate(digits, digits)
                    else (controller.searchDeviceContacts(si.contact) +
                        contacts.value.filter { it.displayName.contains(si.contact, ignoreCase = true) }
                            .map { VoiceAndSystemController.ContactCandidate(it.displayName, it.phoneNumber) })
                        .firstOrNull()
                if (target == null) {
                    respond("I couldn't find ${si.contact} in your contacts.", "SMS", s)
                } else {
                    conversationMode = false
                    val ok = offline.composeSms(target.phoneNumber, si.message)
                    respond(
                        if (ok) "Message to ${target.displayName} is ready. Tap send." else "I couldn't open your messages app.",
                        "SMS", s, autoListenAfter = false
                    )
                }
            }
            is SmartIntent.RepeatLast -> {
                val last = messages.value.lastOrNull { it.sender == "riya" }?.text
                respond(last ?: "I haven't said anything yet.", "Repeat", s, insertDb = false)
            }
            is SmartIntent.SpeechSpeed -> {
                val newRate = SmartTools.nextSpeechRate(s.speechRate, si.change)
                settingsStore.updateSettings { it.copy(speechRate = newRate) }
                val word = when (si.change) { "slower" -> "slower"; "faster" -> "faster"; else -> "at normal speed" }
                respond("Okay, I'll speak $word now.", "Voice", s.copy(speechRate = newRate))
            }
            is SmartIntent.RingerMode -> respond(offline.ringerMode(si.mode), "Sound", s)
            is SmartIntent.ReadNotifications -> {
                val summary = NexaMediaNotificationListener.readRecentForSpeech(appCtx)
                if (summary == null) {
                    runCatching {
                        appCtx.startActivity(
                            Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    respond("Turn on Notification access for Meghana Media Controller, then ask me again.", "Notifications", s)
                } else respond(summary, "Notifications", s)
            }
            is SmartIntent.Routine -> respond(buildRoutine(si.name, s), "Routine", s, autoListenAfter = si.name == "morning" && conversationMode)
            is SmartIntent.Help -> respond(SmartTools.HELP_TEXT, "Help", s)
        }
    }

    private suspend fun buildRoutine(name: String, s: RiyaSettings): String {
        val now = java.time.LocalDateTime.now()
        val zone = java.time.ZoneId.systemDefault()
        val pending = db.noteReminderDao().getPendingReminders()
        fun dayOf(r: NoteReminderEntity) = r.triggerAtMillis?.let {
            java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        }
        val parts = mutableListOf<String>()
        if (name == "morning") {
            val hello = when (now.hour) { in 4..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }
            val date = now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM", java.util.Locale.ENGLISH))
            val time = now.format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.ENGLISH))
            parts += "$hello ${s.ownerName}. It's $time on $date."
            parts += controller.getBatterySummary()
            if (offline.isOnline()) runCatching { parts += router.fetchWeather(s.defaultCity) }
            val today = pending.filter { dayOf(it) == now.toLocalDate() }
            parts += if (today.isEmpty()) "No reminders today." else
                "Today: " + today.joinToString(", ") { r ->
                    val t = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(r.triggerAtMillis ?: 0L), zone)
                    "${r.content} ${SmartTools.whenSpoken(t, now)}"
                } + "."
            val shop = db.noteReminderDao().getOpenByType("shopping").size
            if (shop > 0) parts += "$shop item${if (shop == 1) "" else "s"} on your shopping list."
        } else {
            val tomorrow = now.toLocalDate().plusDays(1)
            val tm = pending.filter { dayOf(it) == tomorrow }
            if (tm.isNotEmpty()) parts += "Tomorrow: " + tm.joinToString(", ") { it.content } + "."
            if (offline.hasDndAccess()) parts += offline.ringerMode("dnd_on")
            parts += "Good night ${s.ownerName}. Sleep well."
            conversationMode = false
        }
        return parts.joinToString(" ")
    }

    override fun onCleared() {
        WakeBridge.handler = null
        WakeBridge.busyProvider = null
        liveVoiceClient.release()
        controller.destroy()
        super.onCleared()
    }
}
