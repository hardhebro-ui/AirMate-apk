package com.example.authentication

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.lifecycleScope
import com.example.R
import com.example.common.ErrorBanner
import com.example.common.SaathBrandMark
import com.example.ui.theme.SaathAvailableGreen
import com.example.ui.theme.SaathNavy
import com.example.ui.theme.SaathTeal
import com.example.ui.theme.SaathTealLight
import kotlinx.coroutines.launch

private enum class AuthScreenMode {
    OVERVIEW,
    EMAIL_SIGN_IN,
    EMAIL_SIGN_UP,
    FORGOT_PASSWORD
}

@Composable
fun AuthScreen(
    onAuthSuccess: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val signInScope = remember(context, scope) {
        (context.findActivity() as? ComponentActivity)?.lifecycleScope ?: scope
    }
    val currentOnAuthSuccess by rememberUpdatedState(onAuthSuccess)
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var mode by remember { mutableStateOf(AuthScreenMode.OVERVIEW) }
    var isLoading by remember { mutableStateOf(false) }
    var isAutoChecking by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var showCollisionGoogleHint by remember { mutableStateOf(false) }

    // Email form state
    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }

    var displayNameError by remember { mutableStateOf<String?>(null) }
    var emailError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var confirmPasswordError by remember { mutableStateOf<String?>(null) }

    fun clearFeedback() {
        errorMessage = null
        infoMessage = null
        showCollisionGoogleHint = false
        displayNameError = null
        emailError = null
        passwordError = null
        confirmPasswordError = null
    }

    fun switchMode(next: AuthScreenMode) {
        clearFeedback()
        password = ""
        confirmPassword = ""
        passwordVisible = false
        confirmPasswordVisible = false
        mode = next
    }

    fun launchGoogleSignIn(useGoogleIdFlow: Boolean) {
        clearFeedback()
        isLoading = true
        onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = {
                isLoading = false
                currentOnAuthSuccess()
            },
            onAuthError = { msg ->
                isLoading = false
                errorMessage = msg
            },
            scope = signInScope,
            onAuthCancelled = { detail ->
                isLoading = false
                errorMessage = detail
            },
            useGoogleIdFlow = useGoogleIdFlow
        )
    }

    fun submitEmailSignIn() {
        if (isLoading) return
        clearFeedback()
        val emailCheck = AuthValidation.validateEmail(email)
        val passCheck = AuthValidation.validateLoginPassword(password)
        emailError = emailCheck.error
        passwordError = passCheck.error
        if (!emailCheck.isValid || !passCheck.isValid) return

        isLoading = true
        signInScope.launch {
            val result = EmailAuthManager.signInWithEmail(email, password)
            isLoading = false
            when (result) {
                is EmailAuthResult.Success -> currentOnAuthSuccess()
                is EmailAuthResult.AccountCollision -> {
                    errorMessage = result.message
                    showCollisionGoogleHint = true
                }
                is EmailAuthResult.Error -> errorMessage = result.message
            }
        }
    }

    fun submitEmailSignUp() {
        if (isLoading) return
        clearFeedback()
        val nameCheck = AuthValidation.validateDisplayName(displayName)
        val emailCheck = AuthValidation.validateEmail(email)
        val passCheck = AuthValidation.validateNewPassword(password)
        val confirmCheck = AuthValidation.validateConfirmPassword(password, confirmPassword)
        displayNameError = nameCheck.error
        emailError = emailCheck.error
        passwordError = passCheck.error
        confirmPasswordError = confirmCheck.error
        if (!nameCheck.isValid || !emailCheck.isValid || !passCheck.isValid || !confirmCheck.isValid) return

        isLoading = true
        signInScope.launch {
            val result = EmailAuthManager.registerWithEmail(displayName, email, password)
            isLoading = false
            when (result) {
                is EmailAuthResult.Success -> currentOnAuthSuccess()
                is EmailAuthResult.AccountCollision -> {
                    errorMessage = result.message
                    showCollisionGoogleHint = true
                }
                is EmailAuthResult.Error -> errorMessage = result.message
            }
        }
    }

    fun submitPasswordReset() {
        if (isLoading) return
        clearFeedback()
        val emailCheck = AuthValidation.validateEmail(email)
        emailError = emailCheck.error
        if (!emailCheck.isValid) return

        isLoading = true
        signInScope.launch {
            val result = EmailAuthManager.sendPasswordReset(email)
            isLoading = false
            result.fold(
                onSuccess = {
                    infoMessage = "If an account exists for ${AuthValidation.normalizeEmail(email)}, a password reset link has been sent."
                },
                onFailure = { err ->
                    errorMessage = err.message ?: "Could not send password reset email."
                }
            )
        }
    }

    BackHandler(enabled = mode != AuthScreenMode.OVERVIEW && !isLoading) {
        if (mode == AuthScreenMode.FORGOT_PASSWORD) {
            switchMode(AuthScreenMode.EMAIL_SIGN_IN)
        } else {
            switchMode(AuthScreenMode.OVERVIEW)
        }
    }

    LaunchedEffect(Unit) {
        attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = {
                isAutoChecking = false
                onAuthSuccess()
            },
            onUnauthenticated = {
                isAutoChecking = false
            },
            scope = scope
        )
    }

    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = SaathTeal,
        unfocusedBorderColor = Color.White.copy(alpha = 0.28f),
        focusedLabelColor = SaathTealLight,
        unfocusedLabelColor = Color.White.copy(alpha = 0.72f),
        cursorColor = SaathTeal,
        focusedLeadingIconColor = SaathTealLight,
        unfocusedLeadingIconColor = Color.White.copy(alpha = 0.65f),
        focusedTrailingIconColor = Color.White.copy(alpha = 0.85f),
        unfocusedTrailingIconColor = Color.White.copy(alpha = 0.60f),
        errorBorderColor = Color(0xFFFF8A80),
        errorLabelColor = Color(0xFFFFB4AB),
        errorSupportingTextColor = Color(0xFFFFB4AB)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SaathNavy)
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_sample_rooftop),
            contentDescription = "Community gathering backdrop",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = if (mode == AuthScreenMode.OVERVIEW) {
                            listOf(
                                SaathNavy.copy(alpha = 0.50f),
                                SaathNavy.copy(alpha = 0.84f),
                                SaathNavy.copy(alpha = 0.98f)
                            )
                        } else {
                            listOf(
                                SaathNavy.copy(alpha = 0.88f),
                                SaathNavy.copy(alpha = 0.94f),
                                SaathNavy.copy(alpha = 0.99f)
                            )
                        }
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp)
                .widthIn(max = 520.dp)
                .align(Alignment.Center),
            verticalArrangement = if (mode == AuthScreenMode.OVERVIEW) {
                Arrangement.SpaceBetween
            } else {
                Arrangement.Top
            }
        ) {
            // Top Brand Identity / Back header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) {
                if (mode != AuthScreenMode.OVERVIEW) {
                    IconButton(
                        onClick = {
                            if (mode == AuthScreenMode.FORGOT_PASSWORD) {
                                switchMode(AuthScreenMode.EMAIL_SIGN_IN)
                            } else {
                                switchMode(AuthScreenMode.OVERVIEW)
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.testTag("auth_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }
                SaathBrandMark(size = 40.dp)
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "AirMate",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "Discover. Meet. Connect.",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaathTealLight.copy(alpha = 0.9f)
                    )
                }
            }

            if (mode != AuthScreenMode.OVERVIEW) {
                Spacer(modifier = Modifier.height(24.dp))
            } else {
                Spacer(modifier = Modifier.height(48.dp))
            }

            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                },
                label = "auth_mode_content"
            ) { activeMode ->
                when (activeMode) {
                    AuthScreenMode.OVERVIEW -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Discover.\nMeet. Connect.",
                                style = MaterialTheme.typography.displayLarge,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Find local events, spontaneous hangouts, and genuine company in your city.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = Color.White.copy(alpha = 0.80f)
                            )

                            Spacer(modifier = Modifier.height(22.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                FeaturePill(Icons.Rounded.Explore, "Live Map", Modifier.weight(1f))
                                FeaturePill(Icons.Rounded.Celebration, "Events", Modifier.weight(1f))
                                FeaturePill(Icons.Rounded.Group, "Company", Modifier.weight(1f))
                            }

                            Spacer(modifier = Modifier.height(28.dp))

                            errorMessage?.let { msg ->
                                SelectionContainer {
                                    ErrorBanner(
                                        message = msg,
                                        onDismiss = { errorMessage = null },
                                        modifier = Modifier.padding(bottom = 14.dp)
                                    )
                                }
                            }

                            Button(
                                onClick = { launchGoogleSignIn(useGoogleIdFlow = false) },
                                enabled = !isLoading && !isAutoChecking,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SaathTeal,
                                    contentColor = SaathNavy
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .testTag("google_sign_in_button")
                            ) {
                                if (isLoading || isAutoChecking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = SaathNavy,
                                        strokeWidth = 2.5.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = if (isAutoChecking) "Checking session..." else "Signing in...",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.AccountCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Continue with Google",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            OutlinedButton(
                                onClick = { switchMode(AuthScreenMode.EMAIL_SIGN_IN) },
                                enabled = !isLoading && !isAutoChecking,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("email_sign_in_nav_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Email,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Sign in with Email",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "New to AirMate?",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.72f)
                                )
                                TextButton(
                                    onClick = { switchMode(AuthScreenMode.EMAIL_SIGN_UP) },
                                    enabled = !isLoading && !isAutoChecking,
                                    modifier = Modifier.testTag("email_sign_up_nav_button")
                                ) {
                                    Text(
                                        text = "Create account",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = SaathTealLight,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            if (errorMessage != null && !isLoading && !isAutoChecking) {
                                OutlinedButton(
                                    onClick = { launchGoogleSignIn(useGoogleIdFlow = true) },
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("google_sign_in_alt_button")
                                ) {
                                    Text(
                                        text = "Try Alternative Google Sign-In",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Privacy-first location: your exact GPS coordinates and private details are never shared.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.62f)
                            )
                        }
                    }

                    AuthScreenMode.EMAIL_SIGN_IN -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            color = Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "Welcome back",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Sign in with your AirMate email and password.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.72f)
                                )

                                errorMessage?.let { msg ->
                                    ErrorBanner(
                                        message = msg,
                                        onDismiss = { errorMessage = null }
                                    )
                                }

                                OutlinedTextField(
                                    value = email,
                                    onValueChange = {
                                        email = it
                                        emailError = null
                                        errorMessage = null
                                    },
                                    label = { Text("Email address") },
                                    leadingIcon = { Icon(Icons.Rounded.Email, contentDescription = null) },
                                    singleLine = true,
                                    isError = emailError != null,
                                    supportingText = emailError?.let { m -> { Text(m) } },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Next
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_login_email_input")
                                )

                                OutlinedTextField(
                                    value = password,
                                    onValueChange = {
                                        password = it
                                        passwordError = null
                                        errorMessage = null
                                    },
                                    label = { Text("Password") },
                                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                                    trailingIcon = {
                                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                            Icon(
                                                imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = if (passwordVisible) "Hide password" else "Show password"
                                            )
                                        }
                                    },
                                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    singleLine = true,
                                    isError = passwordError != null,
                                    supportingText = passwordError?.let { m -> { Text(m) } },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { submitEmailSignIn() }),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_login_password_input")
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = { switchMode(AuthScreenMode.FORGOT_PASSWORD) },
                                        enabled = !isLoading,
                                        modifier = Modifier.testTag("auth_forgot_password_button")
                                    ) {
                                        Text(
                                            text = "Forgot password?",
                                            color = SaathTealLight,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }

                                Button(
                                    onClick = { submitEmailSignIn() },
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SaathTeal,
                                        contentColor = SaathNavy
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("auth_login_submit_button")
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = SaathNavy,
                                            strokeWidth = 2.5.dp
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text("Signing in...")
                                    } else {
                                        Text("Sign In", fontWeight = FontWeight.Bold)
                                    }
                                }

                                HorizontalDivider(color = Color.White.copy(alpha = 0.14f))

                                OutlinedButton(
                                    onClick = { launchGoogleSignIn(useGoogleIdFlow = false) },
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                    modifier = Modifier.fillMaxWidth().height(48.dp)
                                ) {
                                    Icon(Icons.Rounded.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Continue with Google")
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Don't have an account?",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.72f)
                                    )
                                    TextButton(onClick = { switchMode(AuthScreenMode.EMAIL_SIGN_UP) }) {
                                        Text("Sign up", color = SaathTealLight, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }

                    AuthScreenMode.EMAIL_SIGN_UP -> {
                        val strength = remember(password) { AuthValidation.passwordStrengthLabel(password) }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            color = Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "Create account",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Join AirMate to discover real meetups and events nearby.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.72f)
                                )

                                errorMessage?.let { msg ->
                                    ErrorBanner(
                                        message = msg,
                                        onDismiss = {
                                            errorMessage = null
                                            showCollisionGoogleHint = false
                                        }
                                    )
                                }

                                if (showCollisionGoogleHint) {
                                    OutlinedButton(
                                        onClick = { launchGoogleSignIn(useGoogleIdFlow = false) },
                                        enabled = !isLoading,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, SaathTealLight),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SaathTealLight),
                                        modifier = Modifier.fillMaxWidth().height(48.dp)
                                    ) {
                                        Icon(Icons.Rounded.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Continue with Google instead")
                                    }
                                }

                                OutlinedTextField(
                                    value = displayName,
                                    onValueChange = {
                                        displayName = it.take(AuthValidation.MAX_DISPLAY_NAME_LENGTH)
                                        displayNameError = null
                                    },
                                    label = { Text("Display name") },
                                    leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                                    singleLine = true,
                                    isError = displayNameError != null,
                                    supportingText = displayNameError?.let { m -> { Text(m) } },
                                    keyboardOptions = KeyboardOptions(
                                        capitalization = KeyboardCapitalization.Words,
                                        imeAction = ImeAction.Next
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_signup_name_input")
                                )

                                OutlinedTextField(
                                    value = email,
                                    onValueChange = {
                                        email = it
                                        emailError = null
                                        errorMessage = null
                                        showCollisionGoogleHint = false
                                    },
                                    label = { Text("Email address") },
                                    leadingIcon = { Icon(Icons.Rounded.Email, contentDescription = null) },
                                    singleLine = true,
                                    isError = emailError != null,
                                    supportingText = emailError?.let { m -> { Text(m) } },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Next
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_signup_email_input")
                                )

                                OutlinedTextField(
                                    value = password,
                                    onValueChange = {
                                        password = it
                                        passwordError = null
                                    },
                                    label = { Text("Password") },
                                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                                    trailingIcon = {
                                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                            Icon(
                                                imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = if (passwordVisible) "Hide password" else "Show password"
                                            )
                                        }
                                    },
                                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    singleLine = true,
                                    isError = passwordError != null,
                                    supportingText = {
                                        Text(
                                            text = passwordError
                                                ?: if (strength.isNotEmpty()) "Strength: $strength (min 6 characters)"
                                                else "Use at least 6 characters (8+ recommended)."
                                        )
                                    },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Next
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_signup_password_input")
                                )

                                OutlinedTextField(
                                    value = confirmPassword,
                                    onValueChange = {
                                        confirmPassword = it
                                        confirmPasswordError = null
                                    },
                                    label = { Text("Confirm password") },
                                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                                    trailingIcon = {
                                        IconButton(onClick = { confirmPasswordVisible = !confirmPasswordVisible }) {
                                            Icon(
                                                imageVector = if (confirmPasswordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = if (confirmPasswordVisible) "Hide password" else "Show password"
                                            )
                                        }
                                    },
                                    visualTransformation = if (confirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    singleLine = true,
                                    isError = confirmPasswordError != null,
                                    supportingText = confirmPasswordError?.let { m -> { Text(m) } },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { submitEmailSignUp() }),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_signup_confirm_password_input")
                                )

                                Button(
                                    onClick = { submitEmailSignUp() },
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SaathTeal,
                                        contentColor = SaathNavy
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("auth_signup_submit_button")
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = SaathNavy,
                                            strokeWidth = 2.5.dp
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text("Creating account...")
                                    } else {
                                        Text("Create Account", fontWeight = FontWeight.Bold)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Already have an account?",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.72f)
                                    )
                                    TextButton(onClick = { switchMode(AuthScreenMode.EMAIL_SIGN_IN) }) {
                                        Text("Sign in", color = SaathTealLight, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }

                    AuthScreenMode.FORGOT_PASSWORD -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            color = Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "Reset password",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Enter the email linked to your AirMate account and we'll send a password reset link.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.72f)
                                )

                                errorMessage?.let { msg ->
                                    ErrorBanner(message = msg, onDismiss = { errorMessage = null })
                                }

                                infoMessage?.let { msg ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = SaathAvailableGreen.copy(alpha = 0.18f),
                                        border = BorderStroke(1.dp, SaathAvailableGreen.copy(alpha = 0.5f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = SaathAvailableGreen,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = msg,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = email,
                                    onValueChange = {
                                        email = it
                                        emailError = null
                                        errorMessage = null
                                    },
                                    label = { Text("Email address") },
                                    leadingIcon = { Icon(Icons.Rounded.Email, contentDescription = null) },
                                    singleLine = true,
                                    isError = emailError != null,
                                    supportingText = emailError?.let { m -> { Text(m) } },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { submitPasswordReset() }),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = textFieldColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_reset_email_input")
                                )

                                Button(
                                    onClick = { submitPasswordReset() },
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SaathTeal,
                                        contentColor = SaathNavy
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("auth_reset_submit_button")
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = SaathNavy,
                                            strokeWidth = 2.5.dp
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text("Sending link...")
                                    } else {
                                        Text("Send Reset Link", fontWeight = FontWeight.Bold)
                                    }
                                }

                                TextButton(
                                    onClick = { switchMode(AuthScreenMode.EMAIL_SIGN_IN) },
                                    modifier = Modifier.align(Alignment.CenterHorizontally)
                                ) {
                                    Text("Back to Sign In", color = SaathTealLight)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeaturePill(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = Color.White.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = SaathTealLight,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1
            )
        }
    }
}
