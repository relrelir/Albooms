package com.familytv.phone.family

import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.JoinRequest
import com.familytv.shared.FirestoreNames.Member
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.tasks.await

/**
 * The family list (members/) and requests to join it (joinRequests/). Anyone signed in with Google
 * who is not in the list asks to join; the admin approves (adds them) or declines.
 */
object Family {

    data class Person(val uid: String, val name: String, val email: String?, val isAdmin: Boolean)

    data class Request(val uid: String, val name: String, val email: String)

    private val db get() = Firebase.firestore

    /** By name. Family members only. */
    suspend fun members(): List<Person> = db.collection(FirestoreNames.MEMBERS).get().await().documents
        .map {
            Person(
                uid = it.id,
                name = it.getString(Member.NAME).orEmpty(),
                email = it.getString(Member.EMAIL),
                isAdmin = it.getString(Member.ROLE) == Member.ROLE_ADMIN,
            )
        }
        .sortedBy { it.name }

    /** Admin only. */
    suspend fun requests(): List<Request> = db.collection(FirestoreNames.JOIN_REQUESTS).get().await().documents
        .map { Request(it.id, it.getString(JoinRequest.NAME).orEmpty(), it.getString(JoinRequest.EMAIL).orEmpty()) }
        .sortedBy { it.name }

    /** Someone not in the family list asks to join. Their Google name and email go to the admin. */
    suspend fun askToJoin(user: FirebaseUser) {
        val email = user.email ?: return
        val name = (user.displayName?.trim()?.ifEmpty { null } ?: email.substringBefore('@')).take(MAX_NAME)
        db.collection(FirestoreNames.JOIN_REQUESTS).document(user.uid).set(
            mapOf(
                JoinRequest.NAME to name,
                JoinRequest.EMAIL to email,
                JoinRequest.CREATED_AT to FieldValue.serverTimestamp(),
            ),
        ).await()
    }

    /** Admin: adds the person to the family and removes the request, in one write. */
    suspend fun approve(request: Request, name: String, colorIndex: Int) {
        val batch = db.batch()
        batch.set(
            db.collection(FirestoreNames.MEMBERS).document(request.uid),
            mapOf(
                Member.NAME to name.trim().take(MAX_MEMBER_NAME).ifEmpty { request.name.take(MAX_MEMBER_NAME) },
                Member.EMAIL to request.email,
                Member.COLOR to COLORS[colorIndex % COLORS.size],
                Member.ROLE to Member.ROLE_MEMBER,
            ),
        )
        batch.delete(db.collection(FirestoreNames.JOIN_REQUESTS).document(request.uid))
        batch.commit().await()
    }

    /** Admin: declines a request. The person can ask again by opening the app. */
    suspend fun decline(uid: String) {
        db.collection(FirestoreNames.JOIN_REQUESTS).document(uid).delete().await()
    }

    /** Admin: takes someone out of the family list (not the admin). Their photos stay. */
    suspend fun remove(uid: String) {
        db.collection(FirestoreNames.MEMBERS).document(uid).delete().await()
    }

    /** As in firestore.rules. */
    private const val MAX_NAME = 60
    const val MAX_MEMBER_NAME = 40

    /** Each member's color, as in scripts/firestore-admin.mjs. */
    private val COLORS = listOf("#E57373", "#64B5F6", "#81C784", "#FFB74D", "#BA68C8", "#4DB6AC")
}
