package com.motionai.app.vm

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.motionai.app.data.AuthRepo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AuthViewModel : ViewModel() {
    private val repo = AuthRepo()
    val user: StateFlow<FirebaseUser?> = repo.userFlow.stateIn(viewModelScope, SharingStarted.Eagerly, FirebaseAuth.getInstance().currentUser)
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val info = MutableStateFlow<String?>(null)

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            loading.value = true; error.value = null; info.value = null
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { error.value = AuthRepo.friendly(e) }
            loading.value = false
        }
    }

    fun google(activity: Activity) = run { repo.signInWithGoogle(activity) }

    fun email(isSignUp: Boolean, email: String, password: String) {
        if (email.isBlank() || password.isBlank()) { error.value = "Enter your email and password."; return }
        run { if (isSignUp) repo.signUp(email, password) else repo.signIn(email, password) }
    }

    fun reset(email: String) {
        if (email.isBlank()) { error.value = "Enter your email first."; return }
        run { repo.resetPassword(email); info.value = "Password reset email sent. Check your inbox." }
    }

    fun clearMessages() { error.value = null; info.value = null }
    fun signOut() = repo.signOut()
}
