package com.example.data

import android.content.Context
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class PilotRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeUserProfile(userId: String): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch." }
        val docRef = db.collection("users").document(uid)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureUserProfileAndStarterRoutines(
        displayName: String,
        photoUrl: String?
    ): Result<Unit> {
        var currentPath = "users"
        return try {
            val uid = requireUserId()
            val userDocRef = db.collection("users").document(uid)
            currentPath = userDocRef.path
            val existingSnapshot = userDocRef.get().await()
            if (!existingSnapshot.exists()) {
                val cleanName = displayName.trim().ifBlank { "Пилот" }.take(80)
                val cleanPhoto = photoUrl?.trim()?.take(500)?.takeIf { it.isNotEmpty() }
                val profilePayload = buildMap<String, Any> {
                    put("userId", uid)
                    put("displayName", cleanName)
                    if (cleanPhoto != null) put("photoUrl", cleanPhoto)
                    put("voiceReadback", false)
                    put("autoExecuteIntents", true)
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                userDocRef.set(profilePayload).await()

                // Seed 4 starter routines on first account creation if routines collection is empty
                val routinesRef = userDocRef.collection("routines")
                val existingRoutines = routinesRef.limit(1).get().await()
                if (existingRoutines.isEmpty) {
                    val starterRoutines = listOf(
                        mapOf(
                            "userId" to uid,
                            "title" to "Утренний старт",
                            "description" to "Проверить заряд и сеть, поставить громкость 65% и завести таймер на 15 мин",
                            "iconName" to "bolt",
                            "steps" to listOf(
                                "Проверь статус телефона (батарея и сеть)",
                                "Установи громкость медиа на 65%",
                                "Поставь таймер на 15 минут с подписью Зарядка"
                            ),
                            "pinned" to true,
                            "runCount" to 0L,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ),
                        mapOf(
                            "userId" to uid,
                            "title" to "Режим фокуса",
                            "description" to "Убавить громкость медиа до 15% и запустить Помодоро-таймер на 25 минут",
                            "iconName" to "focus",
                            "steps" to listOf(
                                "Установи громкость медиа на 15%",
                                "Поставь таймер на 25 минут с подписью Глубокий фокус"
                            ),
                            "pinned" to true,
                            "runCount" to 0L,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ),
                        mapOf(
                            "userId" to uid,
                            "title" to "Ночной режим",
                            "description" to "Выключить фонарик, снизить громкость медиа до 10% и поставить будильник на 08:00",
                            "iconName" to "night",
                            "steps" to listOf(
                                "Выключи фонарик",
                                "Установи громкость медиа на 10%",
                                "Поставь будильник на 08:00"
                            ),
                            "pinned" to true,
                            "runCount" to 0L,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ),
                        mapOf(
                            "userId" to uid,
                            "title" to "Поиск телефона",
                            "description" to "Включить фонарик, дать сигнал вибрации и громкость медиа на 90%",
                            "iconName" to "alarm",
                            "steps" to listOf(
                                "Включи фонарик",
                                "Включи двойную вибрацию",
                                "Установи громкость медиа на 90%"
                            ),
                            "pinned" to false,
                            "runCount" to 0L,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    val batch = db.batch()
                    starterRoutines.forEach { routineMap ->
                        val docRef = routinesRef.document()
                        batch.set(docRef, routineMap)
                    }
                    batch.commit().await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, currentPath)
            Result.failure(e)
        }
    }

    suspend fun updatePreferences(
        voiceReadback: Boolean? = null,
        autoExecuteIntents: Boolean? = null
    ): Result<Unit> {
        var docPath = "users"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid)
            docPath = docRef.path
            val updates = buildMap<String, Any> {
                if (voiceReadback != null) put("voiceReadback", voiceReadback)
                if (autoExecuteIntents != null) put("autoExecuteIntents", autoExecuteIntents)
                put("updatedAt", FieldValue.serverTimestamp())
            }
            docRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    fun observeRoutines(userId: String): Flow<List<AutomationRoutine>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch." }
        val path = "users/$uid/routines"
        emitAll(
            db.collection("users").document(uid).collection("routines")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(AutomationRoutine::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createRoutine(
        title: String,
        description: String,
        iconName: String,
        steps: List<String>,
        pinned: Boolean
    ): Result<Unit> {
        var docPath = "users/routines"
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim().take(80)
            require(cleanTitle.isNotEmpty()) { "Название сценария не может быть пустым." }
            val cleanSteps = steps.map { it.trim().take(240) }.filter { it.isNotEmpty() }.take(10)
            require(cleanSteps.isNotEmpty()) { "Добавьте хотя бы один шаг." }
            val cleanDesc = description.trim().take(240)
            val cleanIcon = iconName.trim().ifBlank { "bolt" }.take(40)

            val docRef = db.collection("users").document(uid).collection("routines").document()
            docPath = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "title" to cleanTitle,
                "description" to cleanDesc,
                "iconName" to cleanIcon,
                "steps" to cleanSteps,
                "pinned" to pinned,
                "runCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleRoutinePin(routineId: String, pinned: Boolean): Result<Unit> {
        var docPath = "users/routines/$routineId"
        return try {
            val uid = requireUserId()
            require(routineId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("routines").document(routineId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "pinned" to pinned,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun incrementRoutineRunCount(routineId: String): Result<Unit> {
        var docPath = "users/routines/$routineId"
        return try {
            val uid = requireUserId()
            require(routineId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("routines").document(routineId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "runCount" to FieldValue.increment(1L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteRoutine(routineId: String): Result<Unit> {
        var docPath = "users/routines/$routineId"
        return try {
            val uid = requireUserId()
            require(routineId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("routines").document(routineId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    fun observeCommandLogs(userId: String): Flow<List<CommandLog>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch." }
        val path = "users/$uid/commands"
        emitAll(
            db.collection("users").document(uid).collection("commands")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(50)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(CommandLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun logCommand(
        prompt: String,
        aiResponse: String,
        actionsExecuted: List<String>,
        status: String,
        hasImage: Boolean
    ): Result<Unit> {
        var docPath = "users/commands"
        return try {
            val uid = requireUserId()
            val cleanPrompt = prompt.trim().ifBlank { "Запрос" }.take(1000)
            val cleanResponse = aiResponse.trim().take(4000)
            val cleanActions = actionsExecuted.map { it.trim().take(200) }.filter { it.isNotEmpty() }.take(15)
            val validStatus = if (status in listOf("completed", "partial", "needs_confirmation", "error")) {
                status
            } else "completed"

            val docRef = db.collection("users").document(uid).collection("commands").document()
            docPath = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "prompt" to cleanPrompt,
                "aiResponse" to cleanResponse,
                "actionsExecuted" to cleanActions,
                "status" to validStatus,
                "hasImage" to hasImage,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteCommandLog(commandId: String): Result<Unit> {
        var docPath = "users/commands/$commandId"
        return try {
            val uid = requireUserId()
            require(commandId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("commands").document(commandId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
