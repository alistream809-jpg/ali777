package com.motionai.app.data

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

class AuthRepo {
    private val auth get() = FirebaseAuth.getInstance()

    val userFlow: Flow<FirebaseUser?> = callbackFlow {
        val l = FirebaseAuth.AuthStateListener { trySend(it.currentUser) }
        FirebaseAuth.getInstance().addAuthStateListener(l)
        awaitClose { FirebaseAuth.getInstance().removeAuthStateListener(l) }
    }

    suspend fun signInWithGoogle(activity: Activity) {
        val id = activity.resources.getIdentifier("default_web_client_id", "string", activity.packageName)
        if (id == 0) throw IllegalStateException("Google Sign-In is not set up: enable Google in Firebase Authentication, add your SHA-1, and use the new google-services.json.")
        val option = GetGoogleIdOption.Builder().setFilterByAuthorizedAccounts(false).setServerClientId(activity.getString(id)).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val cred = CredentialManager.create(activity).getCredential(activity, request).credential
        if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val g = GoogleIdTokenCredential.createFrom(cred.data)
            auth.signInWithCredential(GoogleAuthProvider.getCredential(g.idToken, null)).await()
        } else throw IllegalStateException("Unexpected credential type.")
    }

    suspend fun signUp(email: String, password: String) {
        val r = auth.createUserWithEmailAndPassword(email.trim(), password).await()
        runCatching { r.user?.sendEmailVerification()?.await() }
    }

    suspend fun signIn(email: String, password: String) { auth.signInWithEmailAndPassword(email.trim(), password).await() }
    suspend fun resetPassword(email: String) { auth.sendPasswordResetEmail(email.trim()).await() }
    fun signOut() = auth.signOut()
    suspend fun deleteUser() { auth.currentUser?.delete()?.await() }

    companion object {
        fun friendly(e: Throwable): String = when (e) {
            is GetCredentialCancellationException -> "Sign-in was cancelled."
            is GetCredentialException -> "Google sign-in failed: ${e.message ?: "no Google account available"}"
            is FirebaseAuthUserCollisionException -> "An account with this email already exists."
            is FirebaseAuthInvalidUserException -> "No account found for this email."
            is FirebaseAuthInvalidCredentialsException -> if (e.errorCode == "ERROR_INVALID_EMAIL") "That email address is not valid." else "Wrong email or password."
            is FirebaseAuthRecentLoginRequiredException -> "For security, please sign out, sign in again, and retry."
            is FirebaseNetworkException -> "Network problem. Check your connection."
            is FirebaseAuthException -> when (e.errorCode) {
                "ERROR_WEAK_PASSWORD" -> "Password is too weak (use at least 6 characters)."
                "ERROR_TOO_MANY_REQUESTS" -> "Too many attempts. Try again later."
                else -> e.message ?: "Authentication failed."
            }
            else -> e.message ?: "Something went wrong."
        }
    }
}
