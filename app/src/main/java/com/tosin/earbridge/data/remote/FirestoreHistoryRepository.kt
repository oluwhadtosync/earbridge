package com.tosin.earbridge.data.remote

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.firestore
import com.tosin.earbridge.data.model.HybridSource
import com.tosin.earbridge.data.model.MessageDirection
import com.tosin.earbridge.data.model.TranslationLine
import com.tosin.earbridge.data.model.TranslationSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.tasks.await

class FirestoreHistoryRepository {
    private val tag = "FirestoreHistory"
    private val firestore: FirebaseFirestore = Firebase.firestore
    private val auth: FirebaseAuth = Firebase.auth

    suspend fun ensureAnonymousAuth(): String? {
        val current = auth.currentUser
        if (current != null) return current.uid

        return try {
            val result = auth.signInAnonymously().await()
            val uid = result.user?.uid
            Log.i(tag, "Signed in anonymously as $uid")
            uid
        } catch (e: Exception) {
            Log.w(tag, "Anonymous sign-in skipped/failed (offline mode): ${e.message}")
            null
        }
    }

    suspend fun saveSession(session: TranslationSession) {
        val uid = auth.currentUser?.uid ?: kotlinx.coroutines.withTimeoutOrNull(3000) { ensureAnonymousAuth() } ?: run {
            Log.i(tag, "No authenticated uid; keeping session ${session.id} local")
            return
        }

        try {
            val sessionDoc = firestore.collection("users").document(uid)
                .collection("sessions").document(session.id)

            val sessionData = hashMapOf(
                "createdAt" to com.google.firebase.Timestamp(java.util.Date(session.createdAt)),
                "srcLang" to session.srcLang,
                "tgtLang" to session.tgtLang,
                "title" to session.title,
                "deviceLines" to session.deviceLines,
                "cloudLines" to session.cloudLines,
                "avgDeviceMs" to session.avgDeviceMs,
                "avgCloudMs" to session.avgCloudMs
            )
            sessionDoc.set(sessionData)

            // Save lines in subcollection
            val linesBatch = firestore.batch()
            session.lines.forEach { line ->
                val lineDoc = sessionDoc.collection("lines").document(line.id)
                val lineData = hashMapOf(
                    "direction" to if (line.direction == MessageDirection.LISTEN) "listen" else "reply",
                    "original" to line.original,
                    "translated" to line.translated,
                    "srcLang" to line.srcLang,
                    "tgtLang" to line.tgtLang,
                    "inferenceSource" to line.inferenceSource.name,
                    "latencyMs" to line.latencyMs,
                    "routeReason" to line.routeReason,
                    "offline" to line.isOffline,
                    "error" to line.translationError,
                    "createdAt" to com.google.firebase.Timestamp(java.util.Date(line.createdAt))
                )
                linesBatch.set(lineDoc, lineData)
            }
            linesBatch.commit()
            Log.d(tag, "Dispatched saveSession ${session.id} with ${session.lines.size} lines")
        } catch (e: Exception) {
            Log.w(tag, "Firestore saveSession warning: ${e.message}")
        }
    }

    suspend fun addLineToSession(sessionId: String, line: TranslationLine) {
        val uid = auth.currentUser?.uid ?: kotlinx.coroutines.withTimeoutOrNull(3000) { ensureAnonymousAuth() } ?: run {
            Log.i(tag, "No authenticated uid; keeping line ${line.id} local")
            return
        }

        try {
            val sessionDoc = firestore.collection("users").document(uid)
                .collection("sessions").document(sessionId)

            val lineDoc = sessionDoc.collection("lines").document(line.id)
            val lineData = hashMapOf(
                "direction" to if (line.direction == MessageDirection.LISTEN) "listen" else "reply",
                "original" to line.original,
                "translated" to line.translated,
                "srcLang" to line.srcLang,
                "tgtLang" to line.tgtLang,
                "inferenceSource" to line.inferenceSource.name,
                "latencyMs" to line.latencyMs,
                "routeReason" to line.routeReason,
                "offline" to line.isOffline,
                "error" to line.translationError,
                "voiceNotice" to line.voiceNotice,
                "isSpokenAloud" to line.isSpokenAloud,
                "createdAt" to com.google.firebase.Timestamp(java.util.Date(line.createdAt))
            )
            lineDoc.set(lineData)
        } catch (e: Exception) {
            Log.w(tag, "Failed to append line to session: ${e.message}")
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSessions(): Flow<List<TranslationSession>> {
        val authFlow: Flow<String?> = callbackFlow {
            val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                trySend(firebaseAuth.currentUser?.uid)
            }
            auth.addAuthStateListener(listener)
            trySend(auth.currentUser?.uid)
            awaitClose { auth.removeAuthStateListener(listener) }
        }

        return authFlow.flatMapLatest { uid ->
            if (uid == null) {
                flowOf(emptyList())
            } else {
                callbackFlow {
                    val registration = firestore.collection("users").document(uid)
                        .collection("sessions")
                        .orderBy("createdAt", Query.Direction.DESCENDING)
                        .addSnapshotListener { snapshot, error ->
                            if (error != null) {
                                Log.w(tag, "Observe sessions snapshot error: ${error.message}")
                                trySend(emptyList())
                                return@addSnapshotListener
                            }
                            val list = snapshot?.documents?.mapNotNull { doc ->
                                try {
                                    val createdAtTs = doc.getTimestamp("createdAt")
                                    val createdAtMs = createdAtTs?.toDate()?.time ?: System.currentTimeMillis()
                                    TranslationSession(
                                        id = doc.id,
                                        createdAt = createdAtMs,
                                        srcLang = doc.getString("srcLang") ?: "fr",
                                        tgtLang = doc.getString("tgtLang") ?: "en",
                                        title = doc.getString("title") ?: "Live Translation",
                                        deviceLines = doc.getLong("deviceLines")?.toInt() ?: 0,
                                        cloudLines = doc.getLong("cloudLines")?.toInt() ?: 0,
                                        avgDeviceMs = doc.getLong("avgDeviceMs") ?: 0L,
                                        avgCloudMs = doc.getLong("avgCloudMs") ?: 0L
                                    )
                                } catch (e: Exception) {
                                    null
                                }
                            } ?: emptyList()
                            trySend(list)
                        }
                    awaitClose { registration.remove() }
                }
            }
        }
    }

    suspend fun getSessionWithLines(sessionId: String): TranslationSession? {
        val uid = ensureAnonymousAuth() ?: return null
        return try {
            val sessionDoc = firestore.collection("users").document(uid)
                .collection("sessions").document(sessionId).get().await()

            if (!sessionDoc.exists()) return null

            val linesSnap = sessionDoc.reference.collection("lines")
                .orderBy("createdAt", Query.Direction.ASCENDING).get().await()

            val lines = linesSnap.documents.mapNotNull { doc ->
                val dirStr = doc.getString("direction") ?: "listen"
                val sourceStr = doc.getString("inferenceSource") ?: "IN_CLOUD"
                val ts = doc.getTimestamp("createdAt")

                val source = try {
                    HybridSource.valueOf(sourceStr)
                } catch (_: Exception) {
                    if (sourceStr == "ON_DEVICE") HybridSource.ON_DEVICE else HybridSource.IN_CLOUD
                }

                TranslationLine(
                    id = doc.id,
                    direction = if (dirStr == "reply") MessageDirection.REPLY else MessageDirection.LISTEN,
                    original = doc.getString("original") ?: "",
                    translated = doc.getString("translated") ?: "",
                    srcLang = doc.getString("srcLang") ?: "",
                    tgtLang = doc.getString("tgtLang") ?: "",
                    inferenceSource = source,
                    latencyMs = doc.getLong("latencyMs") ?: 0L,
                    routeReason = doc.getString("routeReason") ?: "",
                    isOffline = doc.getBoolean("offline") ?: false,
                    translationError = doc.getString("error"),
                    voiceNotice = doc.getString("voiceNotice"),
                    isSpokenAloud = doc.getBoolean("isSpokenAloud") ?: false,
                    createdAt = ts?.toDate()?.time ?: System.currentTimeMillis()
                )
            }

            val createdAtTs = sessionDoc.getTimestamp("createdAt")
            TranslationSession(
                id = sessionDoc.id,
                createdAt = createdAtTs?.toDate()?.time ?: System.currentTimeMillis(),
                srcLang = sessionDoc.getString("srcLang") ?: "fr",
                tgtLang = sessionDoc.getString("tgtLang") ?: "en",
                title = sessionDoc.getString("title") ?: "Live Translation",
                deviceLines = sessionDoc.getLong("deviceLines")?.toInt() ?: 0,
                cloudLines = sessionDoc.getLong("cloudLines")?.toInt() ?: 0,
                avgDeviceMs = sessionDoc.getLong("avgDeviceMs") ?: 0L,
                avgCloudMs = sessionDoc.getLong("avgCloudMs") ?: 0L,
                lines = lines
            )
        } catch (e: Exception) {
            Log.w(tag, "Failed to load session $sessionId: ${e.message}")
            null
        }
    }

    suspend fun deleteSession(sessionId: String) {
        val uid = ensureAnonymousAuth() ?: return
        try {
            val sessionDoc = firestore.collection("users").document(uid)
                .collection("sessions").document(sessionId)
            val linesSnap = sessionDoc.collection("lines").get().await()
            val batch = firestore.batch()
            linesSnap.documents.forEach { batch.delete(it.reference) }
            batch.delete(sessionDoc)
            batch.commit().await()
            Log.d(tag, "Deleted session $sessionId")
        } catch (e: Exception) {
            Log.w(tag, "Failed to delete session: ${e.message}")
        }
    }
}
