package com.example.ui

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.PendingToolConfirmation
import com.example.ai.PilotAgentService
import com.example.ai.ToolExecutionStep
import com.example.data.AutomationRoutine
import com.example.data.CommandLog
import com.example.data.PilotRepository
import com.example.data.UiState
import com.example.data.UserProfile
import com.example.device.DeviceController
import com.example.device.DeviceStatus
import com.example.device.InstalledAppInfo
import com.example.device.VoiceManager
import com.google.firebase.Firebase
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PilotViewModel"
private const val STOP_TIMEOUT_MILLIS = 5000L

data class PilotChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val attachedBitmap: Bitmap? = null,
    val executedSteps: List<ToolExecutionStep> = emptyList(),
    val pendingConfirmations: List<PendingToolConfirmation> = emptyList(),
    val isError: Boolean = false
)

class PilotViewModel(
    private val repository: PilotRepository,
    private val agentService: PilotAgentService,
    val deviceController: DeviceController,
    val voiceManager: VoiceManager,
    private val currentUserId: String
) : ViewModel() {

    val userProfile: StateFlow<UiState<UserProfile?>> = repository.observeUserProfile(currentUserId)
        .map<UserProfile?, UiState<UserProfile?>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing profile", rootError)
            emit(UiState.Error(rootError.message ?: "Не удалось загрузить профиль"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    val routines: StateFlow<UiState<List<AutomationRoutine>>> = repository.observeRoutines(currentUserId)
        .map<List<AutomationRoutine>, UiState<List<AutomationRoutine>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing routines", rootError)
            emit(UiState.Error(rootError.message ?: "Не удалось загрузить сценарии"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    val commandLogs: StateFlow<UiState<List<CommandLog>>> = repository.observeCommandLogs(currentUserId)
        .map<List<CommandLog>, UiState<List<CommandLog>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing command logs", rootError)
            emit(UiState.Error(rootError.message ?: "Не удалось загрузить журнал"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    val deviceStatus: StateFlow<DeviceStatus> = deviceController.status
    val isListeningVoice: StateFlow<Boolean> = voiceManager.isListening
    val partialTranscript: StateFlow<String> = voiceManager.partialTranscript
    val voiceRms: StateFlow<Float> = voiceManager.rmsLevel

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            PilotChatMessage(
                id = "welcome_0",
                isUser = false,
                text = "Я PhonePilot на связи. Скажи или напиши команду — могу включить фонарик, изменить громкость, открыть приложение, поставить таймер/будильник, проложить маршрут, проверить заряд или разобрать скриншот."
            )
        )
    )
    val messages: StateFlow<List<PilotChatMessage>> = _messages.asStateFlow()

    private val _isExecuting = MutableStateFlow(false)
    val isExecuting: StateFlow<Boolean> = _isExecuting.asStateFlow()

    private val _liveToolSteps = MutableStateFlow<List<ToolExecutionStep>>(emptyList())
    val liveToolSteps: StateFlow<List<ToolExecutionStep>> = _liveToolSteps.asStateFlow()

    private val _attachedBitmap = MutableStateFlow<Bitmap?>(null)
    val attachedBitmap: StateFlow<Bitmap?> = _attachedBitmap.asStateFlow()

    private val _inputDraft = MutableStateFlow("")
    val inputDraft: StateFlow<String> = _inputDraft.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val chatHistory = mutableListOf<Content>()

    init {
        viewModelScope.launch {
            val user = Firebase.auth.currentUser
            repository.ensureUserProfileAndStarterRoutines(
                displayName = user?.displayName ?: user?.email ?: "Пилот",
                photoUrl = user?.photoUrl?.toString()
            )
        }
        refreshDeviceAndApps()
    }

    fun refreshDeviceAndApps() {
        deviceController.refreshStatus()
        viewModelScope.launch(Dispatchers.Default) {
            val apps = deviceController.getLaunchableApps()
            _installedApps.value = apps
        }
    }

    fun updateInputDraft(text: String) {
        _inputDraft.value = text
    }

    fun attachBitmap(bitmap: Bitmap?) {
        _attachedBitmap.value = bitmap
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun setBanner(msg: String) {
        _bannerMessage.value = msg
    }

    fun sendCommand(customPrompt: String? = null) {
        if (_isExecuting.value) return
        val prompt = (customPrompt ?: _inputDraft.value).trim()
        val bitmap = _attachedBitmap.value
        if (prompt.isEmpty() && bitmap == null) return

        val effectivePrompt = prompt.ifEmpty { "Проанализируй это изображение экрана и выполни подходящие действия." }
        if (customPrompt == null) {
            _inputDraft.value = ""
        }
        _attachedBitmap.value = null
        _liveToolSteps.value = emptyList()

        val userMsg = PilotChatMessage(
            id = "u_${System.nanoTime()}",
            isUser = true,
            text = effectivePrompt,
            attachedBitmap = bitmap
        )
        _messages.update { it + userMsg }
        _isExecuting.value = true

        val profile = (userProfile.value as? UiState.Success)?.data
        val autoExecute = profile?.autoExecuteIntents ?: true
        val speakReply = profile?.voiceReadback ?: false

        viewModelScope.launch {
            try {
                val outcome = agentService.executeCommand(
                    userPrompt = effectivePrompt,
                    attachedImage = bitmap,
                    chatHistory = chatHistory.toList(),
                    autoExecuteActions = autoExecute,
                    onToolStep = { step ->
                        _liveToolSteps.update { it + step }
                    }
                )

                chatHistory.add(content("user") { text(effectivePrompt) })
                chatHistory.add(content("model") { text(outcome.replyText) })
                if (chatHistory.size > 16) {
                    chatHistory.removeAt(0)
                    chatHistory.removeAt(0)
                }

                val aiMsg = PilotChatMessage(
                    id = "m_${System.nanoTime()}",
                    isUser = false,
                    text = outcome.replyText,
                    executedSteps = outcome.executedSteps,
                    pendingConfirmations = outcome.pendingConfirmations
                )
                _messages.update { it + aiMsg }

                if (speakReply) {
                    voiceManager.speak(outcome.replyText)
                }

                repository.logCommand(
                    prompt = effectivePrompt,
                    aiResponse = outcome.replyText,
                    actionsExecuted = outcome.executedSteps.map { "${it.displayTitle}: ${it.summary}" },
                    status = outcome.status,
                    hasImage = bitmap != null
                )
                deviceController.refreshStatus()
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI command timed out", e)
                val msg = "Превышено время ожидания ответа ИИ. Попробуйте повторить команду."
                appendErrorMessage(effectivePrompt, msg, bitmap != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI command failed", e)
                val msg = e.localizedMessage ?: "Не удалось выполнить AI-команду."
                appendErrorMessage(effectivePrompt, msg, bitmap != null)
            } finally {
                _isExecuting.value = false
                _liveToolSteps.value = emptyList()
            }
        }
    }

    private suspend fun appendErrorMessage(prompt: String, errorMsg: String, hasImage: Boolean) {
        _messages.update {
            it + PilotChatMessage(
                id = "err_${System.nanoTime()}",
                isUser = false,
                text = errorMsg,
                isError = true
            )
        }
        repository.logCommand(
            prompt = prompt,
            aiResponse = errorMsg,
            actionsExecuted = emptyList(),
            status = "error",
            hasImage = hasImage
        )
    }

    fun runRoutine(routine: AutomationRoutine) {
        viewModelScope.launch {
            repository.incrementRoutineRunCount(routine.id)
        }
        val combinedPrompt = "Выполни сценарий «${routine.title}» по шагам:\n" +
            routine.steps.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n")
        sendCommand(combinedPrompt)
    }

    fun confirmPendingAction(messageId: String, confirmation: PendingToolConfirmation) {
        val result = agentService.executeConfirmedAction(confirmation)
        val step = ToolExecutionStep(
            toolName = confirmation.toolName,
            displayTitle = confirmation.humanLabel,
            success = result.success,
            summary = result.summary
        )
        _messages.update { list ->
            list.map { msg ->
                if (msg.id == messageId) {
                    msg.copy(
                        executedSteps = msg.executedSteps + step,
                        pendingConfirmations = msg.pendingConfirmations.filterNot { it.id == confirmation.id }
                    )
                } else msg
            }
        }
        _bannerMessage.value = result.summary
        deviceController.refreshStatus()
    }

    fun dismissPendingAction(messageId: String, confirmationId: String) {
        _messages.update { list ->
            list.map { msg ->
                if (msg.id == messageId) {
                    msg.copy(
                        pendingConfirmations = msg.pendingConfirmations.filterNot { it.id == confirmationId }
                    )
                } else msg
            }
        }
    }

    fun startVoiceInput() {
        voiceManager.stopSpeaking()
        voiceManager.startListening(
            onFinalResult = { recognized ->
                _inputDraft.value = recognized
                sendCommand(recognized)
            },
            onError = { err ->
                _bannerMessage.value = err
            }
        )
    }

    fun stopVoiceInput() {
        voiceManager.stopListening()
    }

    fun toggleTorch() {
        val target = !deviceStatus.value.torchOn
        val res = deviceController.setFlashlight(target)
        _bannerMessage.value = res.summary
    }

    fun setMediaVolume(percent: Int) {
        val res = deviceController.setVolume("media", percent)
        if (!res.success) {
            _bannerMessage.value = res.summary
        }
    }

    fun triggerVibration(pattern: String = "double") {
        val res = deviceController.vibrateDevice(pattern)
        _bannerMessage.value = res.summary
    }

    fun launchApp(appNameOrPackage: String) {
        val res = deviceController.launchApp(appNameOrPackage)
        if (!res.success) _bannerMessage.value = res.summary
    }

    fun openSystemSettings(section: String) {
        val res = deviceController.openSettings(section)
        if (!res.success) _bannerMessage.value = res.summary
    }

    fun setQuickTimer(seconds: Int, label: String) {
        val res = deviceController.setTimer(seconds, label)
        _bannerMessage.value = res.summary
    }

    fun createRoutine(
        title: String,
        description: String,
        iconName: String,
        steps: List<String>,
        pinned: Boolean,
        onDone: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            val result = repository.createRoutine(title, description, iconName, steps, pinned)
            if (result.isSuccess) {
                onDone(true, null)
            } else {
                onDone(false, result.exceptionOrNull()?.localizedMessage ?: "Ошибка сохранения сценария")
            }
        }
    }

    fun toggleRoutinePin(routine: AutomationRoutine) {
        viewModelScope.launch {
            val res = repository.toggleRoutinePin(routine.id, !routine.pinned)
            if (res.isFailure) {
                _bannerMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Ошибка обновления"
            }
        }
    }

    fun deleteRoutine(routineId: String) {
        viewModelScope.launch {
            val res = repository.deleteRoutine(routineId)
            if (res.isFailure) {
                _bannerMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Ошибка удаления"
            }
        }
    }

    fun deleteCommandLog(commandId: String) {
        viewModelScope.launch {
            val res = repository.deleteCommandLog(commandId)
            if (res.isFailure) {
                _bannerMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Ошибка удаления записи"
            }
        }
    }

    fun toggleVoiceReadback(enabled: Boolean) {
        viewModelScope.launch {
            val res = repository.updatePreferences(voiceReadback = enabled)
            if (res.isFailure) {
                _bannerMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Не удалось сохранить настройку"
            } else if (!enabled) {
                voiceManager.stopSpeaking()
            }
        }
    }

    fun toggleAutoExecute(enabled: Boolean) {
        viewModelScope.launch {
            val res = repository.updatePreferences(autoExecuteIntents = enabled)
            if (res.isFailure) {
                _bannerMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Не удалось сохранить настройку"
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        deviceController.release()
        voiceManager.release()
    }
}
