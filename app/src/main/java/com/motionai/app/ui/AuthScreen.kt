package com.motionai.app.ui

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motionai.app.vm.AuthViewModel

@Composable
fun AuthScreen(vm: AuthViewModel) {
    val activity = LocalContext.current as Activity
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val info by vm.info.collectAsState()
    var emailMode by remember { mutableStateOf(false) }
    var signUp by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val btn = Modifier.fillMaxWidth().height(54.dp)

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Text("MOTION AI", fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
        Spacer(Modifier.height(8.dp))
        Text("Your personal AI editing assistant.", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(44.dp))

        if (!emailMode) {
            Button(onClick = { vm.google(activity) }, enabled = !loading, modifier = btn, shape = RoundedCornerShape(16.dp)) { Text("Continue with Google", fontWeight = FontWeight.SemiBold) }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { vm.clearMessages(); emailMode = true }, enabled = !loading, modifier = btn, shape = RoundedCornerShape(16.dp)) { Text("Continue with Email") }
        } else {
            OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), shape = RoundedCornerShape(14.dp))
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), shape = RoundedCornerShape(14.dp))
            Spacer(Modifier.height(16.dp))
            Button(onClick = { vm.email(signUp, email, password) }, enabled = !loading, modifier = btn, shape = RoundedCornerShape(16.dp)) {
                Text(if (signUp) "Create account" else "Sign in", fontWeight = FontWeight.SemiBold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { signUp = !signUp; vm.clearMessages() }) { Text(if (signUp) "I have an account" else "Create account") }
                if (!signUp) TextButton(onClick = { vm.reset(email) }) { Text("Forgot password?") }
            }
            TextButton(onClick = { vm.clearMessages(); emailMode = false }) { Text("Back") }
        }
        Spacer(Modifier.height(16.dp))
        if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, fontSize = 13.sp) }
        info?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, fontSize = 13.sp) }
    }
}
