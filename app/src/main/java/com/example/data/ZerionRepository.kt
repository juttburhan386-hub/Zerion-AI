package com.example.data

import android.content.Context
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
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

class ZerionRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    private fun userDoc(uid: String) = db.collection("users").document(uid)

    fun observeConversations(userId: String): Flow<List<Conversation>> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank" }
        val path = "users/$userId/conversations"
        emitAll(
            userDoc(userId).collection("conversations")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(Conversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> = flow {
        require(userId.isNotBlank() && conversationId.isNotBlank())
        val path = "users/$userId/conversations/$conversationId/messages"
        emitAll(
            userDoc(userId).collection("conversations").document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(ChatMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedBy { it.createdAt ?: Timestamp(Long.MAX_VALUE, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeSettings(userId: String): Flow<UserSettings> = flow {
        require(userId.isNotBlank())
        val path = "users/$userId/settings/preferences"
        emitAll(
            userDoc(userId).collection("settings").document("preferences")
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(UserSettings::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                            ?: UserSettings(userId = userId)
                    } else {
                        UserSettings(userId = userId)
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureUserProfile(
        displayName: String,
        email: String?,
        photoUrl: String?
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/profile/account"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("profile").document("account")
            docPath = ref.path
            val safeName = displayName.trim().ifBlank { "Zerion User" }.take(120)
            val snap = ref.get().await()
            if (!snap.exists()) {
                val payload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "displayName" to safeName,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                email?.trim()?.takeIf { it.isNotEmpty() }?.let { payload["email"] = it.take(200) }
                photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { payload["photoUrl"] = it.take(1000) }
                ref.set(payload).await()
            } else {
                val updates = mutableMapOf<String, Any>(
                    "displayName" to safeName,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                email?.trim()?.takeIf { it.isNotEmpty() }?.let { updates["email"] = it.take(200) }
                photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { updates["photoUrl"] = it.take(1000) }
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveSettings(settings: UserSettings): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/settings/preferences"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("settings").document("preferences")
            docPath = ref.path
            val safeRate = settings.speechRate.coerceIn(0.5, 2.0)
            val safePitch = settings.voicePitch.coerceIn(0.5, 2.0)
            val snap = ref.get().await()
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "themeMode" to AppThemeMode.fromRaw(settings.themeMode).name,
                "language" to AppLanguage.fromRaw(settings.language).name,
                "textSize" to AppTextSize.fromRaw(settings.textSize).name,
                "voiceEnabled" to settings.voiceEnabled,
                "speechRate" to safeRate,
                "voicePitch" to safePitch,
                "saveHistory" to settings.saveHistory,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val voiceName = settings.selectedVoiceName.trim().take(150)
            if (voiceName.isNotEmpty()) {
                payload["selectedVoiceName"] = voiceName
            }
            if (!snap.exists()) {
                ref.set(payload).await()
            } else {
                payload.remove("userId")
                ref.update(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    fun newConversationId(): String? = try {
        val uid = auth.currentUser?.uid ?: return null
        userDoc(uid).collection("conversations").document().id
    } catch (_: Exception) {
        null
    }

    fun newMessageId(conversationId: String): String? = try {
        val uid = auth.currentUser?.uid ?: return null
        userDoc(uid).collection("conversations").document(conversationId)
            .collection("messages").document().id
    } catch (_: Exception) {
        null
    }

    suspend fun createConversation(title: String, firstPreview: String = ""): Result<String> {
        val id = newConversationId() ?: return Result.failure(
            IllegalStateException("User must be signed in with Google before accessing Firestore.")
        )
        return createConversationWithId(id, title, firstPreview)
    }

    suspend fun createConversationWithId(
        conversationId: String,
        title: String,
        firstPreview: String = ""
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            val docRef = userDoc(uid).collection("conversations").document(conversationId)
            docPath = docRef.path
            val safeTitle = title.trim().ifBlank { "New Chat" }.take(120)
            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "lastMessagePreview" to firstPreview.trim().take(300),
                "messageCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun renameConversation(conversationId: String, newTitle: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            val safeTitle = newTitle.trim().take(120)
            require(conversationId.isNotBlank() && safeTitle.isNotEmpty()) { "Title cannot be empty." }
            val ref = userDoc(uid).collection("conversations").document(conversationId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "title" to safeTitle,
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

    suspend fun updateConversationMeta(
        conversationId: String,
        lastPreview: String,
        messageCount: Long,
        newTitle: String? = null
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("conversations").document(conversationId)
            docPath = ref.path
            val updates = mutableMapOf<String, Any>(
                "lastMessagePreview" to lastPreview.trim().replace("\n", " ").take(300),
                "messageCount" to messageCount.coerceIn(0L, 10000L),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val cleanedTitle = newTitle?.trim()?.take(120)
            if (!cleanedTitle.isNullOrEmpty()) {
                updates["title"] = cleanedTitle
            }
            ref.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveMessage(
        conversationId: String,
        role: String,
        text: String,
        attachmentName: String? = null,
        attachmentMimeType: String? = null,
        hasImage: Boolean = false,
        modelUsed: String? = null,
        messageId: String? = null
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId/messages"
        return try {
            val uid = requireUserId()
            require(role == "user" || role == "model") { "Invalid message role: $role" }
            val messagesCol = userDoc(uid).collection("conversations").document(conversationId)
                .collection("messages")
            val docRef = if (!messageId.isNullOrBlank()) messagesCol.document(messageId) else messagesCol.document()
            docPath = docRef.path
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "conversationId" to conversationId,
                "role" to role,
                "text" to text.take(32000),
                "hasImage" to hasImage,
                "createdAt" to FieldValue.serverTimestamp()
            )
            attachmentName?.trim()?.takeIf { it.isNotEmpty() }?.let {
                payload["attachmentName"] = it.take(200)
            }
            attachmentMimeType?.trim()?.takeIf { it.isNotEmpty() }?.let {
                payload["attachmentMimeType"] = it.take(100)
            }
            modelUsed?.trim()?.takeIf { it.isNotEmpty() }?.let {
                payload["modelUsed"] = it.take(100)
            }
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateMessageText(
        conversationId: String,
        messageId: String,
        newText: String,
        modelUsed: String
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId/messages/$messageId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("conversations").document(conversationId)
                .collection("messages").document(messageId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "text" to newText.take(32000),
                    "modelUsed" to modelUsed.take(100)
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

    suspend fun clearMessagesInConversation(conversationId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId/messages"
        return try {
            val uid = requireUserId()
            val messagesRef = userDoc(uid).collection("conversations").document(conversationId)
                .collection("messages")
            val docs = messagesRef.get().await().documents
            docs.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            userDoc(uid).collection("conversations").document(conversationId)
                .update(
                    mapOf(
                        "lastMessagePreview" to "",
                        "messageCount" to 0L,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteConversation(conversationId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            val convRef = userDoc(uid).collection("conversations").document(conversationId)
            docPath = convRef.path
            val msgDocs = convRef.collection("messages").get().await().documents
            msgDocs.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            convRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteAllConversations(): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/conversations"
        return try {
            val uid = requireUserId()
            val convs = userDoc(uid).collection("conversations").get().await().documents
            for (conv in convs) {
                val msgDocs = conv.reference.collection("messages").get().await().documents
                msgDocs.chunked(400).forEach { chunk ->
                    val batch = db.batch()
                    chunk.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
                conv.reference.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
