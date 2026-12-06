package com.motionai.app.data

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

/** Chat text/history lives in Firestore (users/{uid}/chats/...). Media files stay on the device. */
class ChatRepo {
    private val db get() = FirebaseFirestore.getInstance()
    private fun chats(uid: String) = db.collection("users").document(uid).collection("chats")

    private fun DocumentSnapshot.toChat() = Chat(
        id = id, title = getString("title") ?: "Chat", updatedAt = getLong("updatedAt") ?: 0L,
        sourceJson = getString("sourceJson"), planJson = getString("planJson"),
    )

    private fun DocumentSnapshot.toMessage(): Message {
        val atts = try {
            AppJson.decodeFromString(ListSerializer(Attachment.serializer()), getString("attachments") ?: "[]")
        } catch (e: Exception) { emptyList() }
        return Message(id, getString("role") ?: "assistant", getString("text") ?: "", atts,
            getLong("createdAt") ?: 0L, getString("status") ?: "done", getString("model"))
    }

    fun chatsFlow(uid: String): Flow<List<Chat>> = callbackFlow {
        val reg = chats(uid).orderBy("updatedAt", Query.Direction.DESCENDING).addSnapshotListener { snap, _ ->
            if (snap != null) trySend(snap.documents.map { it.toChat() })
        }
        awaitClose { reg.remove() }
    }

    fun messagesFlow(uid: String, chatId: String): Flow<List<Message>> = callbackFlow {
        val reg = chats(uid).document(chatId).collection("messages").orderBy("createdAt").addSnapshotListener { snap, _ ->
            if (snap != null) trySend(snap.documents.map { it.toMessage() })
        }
        awaitClose { reg.remove() }
    }

    suspend fun createChat(uid: String, title: String): String {
        val id = UUID.randomUUID().toString()
        chats(uid).document(id).set(mapOf("title" to title, "updatedAt" to System.currentTimeMillis())).await()
        return id
    }

    suspend fun getChat(uid: String, id: String): Chat? = chats(uid).document(id).get().await().takeIf { it.exists() }?.toChat()

    suspend fun rename(uid: String, id: String, title: String) {
        chats(uid).document(id).update("title", title).await()
    }

    suspend fun setProject(uid: String, id: String, sourceJson: String?, planJson: String?) {
        chats(uid).document(id).update(mapOf("sourceJson" to sourceJson, "planJson" to planJson, "updatedAt" to System.currentTimeMillis())).await()
    }

    suspend fun addMessage(uid: String, chatId: String, m: Message) {
        chats(uid).document(chatId).collection("messages").document(m.id).set(messageMap(m)).await()
        chats(uid).document(chatId).update("updatedAt", System.currentTimeMillis()).await()
    }

    suspend fun updateMessage(uid: String, chatId: String, m: Message) {
        chats(uid).document(chatId).collection("messages").document(m.id).set(messageMap(m)).await()
    }

    private fun messageMap(m: Message) = mapOf(
        "role" to m.role, "text" to m.text, "createdAt" to m.createdAt, "status" to m.status, "model" to m.model,
        "attachments" to AppJson.encodeToString(ListSerializer(Attachment.serializer()), m.attachments),
    )

    suspend fun messagesOnce(uid: String, chatId: String): List<Message> =
        chats(uid).document(chatId).collection("messages").orderBy("createdAt").get().await().documents.map { it.toMessage() }

    suspend fun deleteChat(uid: String, chatId: String) {
        val msgs = chats(uid).document(chatId).collection("messages").get().await().documents
        msgs.chunked(400).forEach { chunk ->
            val b = db.batch(); chunk.forEach { b.delete(it.reference) }; b.commit().await()
        }
        chats(uid).document(chatId).delete().await()
    }

    suspend fun deleteAll(uid: String) {
        chats(uid).get().await().documents.forEach { deleteChat(uid, it.id) }
    }
}
