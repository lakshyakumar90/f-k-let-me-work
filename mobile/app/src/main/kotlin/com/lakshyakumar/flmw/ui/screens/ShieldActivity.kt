package com.lakshyakumar.flmw.ui.screens

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lakshyakumar.flmw.FlmwApplication
import com.lakshyakumar.flmw.data.FocusState
import com.lakshyakumar.flmw.data.ThemeMode
import com.lakshyakumar.flmw.service.FlmwVpnService
import com.lakshyakumar.flmw.ui.components.StatusPill
import com.lakshyakumar.flmw.ui.theme.FlmwTheme
import com.lakshyakumar.flmw.ui.theme.LocalFlmwColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen immersive "403 · Not Allowed" shield displayed when a blocked app or website opens.
 * Shows a live "Come back in ..." countdown timer and intercepts Back navigation straight to Home.
 */
class ShieldActivity : ComponentActivity() {

    private var blockedLabelState by mutableStateOf("Distraction")
    private var blockedTypeState by mutableStateOf(TYPE_APP)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        enterImmersiveFullScreen()
        applyIntent(intent)

        // Intercept system Back button/gesture so finishing this overlay never flashes the blocked app.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                exitToHome()
            }
        })

        val repo = (application as FlmwApplication).repository

        setContent {
            val state by repo.focusState.collectAsStateWithLifecycle()
            val scope = rememberCoroutineScope()
            var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

            LaunchedEffect(Unit) {
                while (true) {
                    nowMillis = System.currentTimeMillis()
                    delay(1_000L)
                }
            }

            val dark = when (state.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            BackHandler(enabled = true) {
                exitToHome()
            }

            LaunchedEffect(state.active, state.endsAtMillis, state.indefinite, nowMillis) {
                if (!state.isEffectivelyActive(nowMillis)) {
                    finishAndRemoveTask()
                }
            }

            FlmwTheme(darkTheme = dark) {
                ShieldContent(
                    blockedLabel = blockedLabelState,
                    isWebsite = blockedTypeState == TYPE_WEBSITE,
                    focusState = state,
                    nowMillis = nowMillis,
                    onBackToWork = { exitToHome() },
                    onForceUnlock = {
                        scope.launch {
                            repo.stopFocus()
                            FlmwVpnService.stop(applicationContext)
                            finishAndRemoveTask()
                        }
                    }
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveFullScreen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
        enterImmersiveFullScreen()
    }

    private fun enterImmersiveFullScreen() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun applyIntent(sourceIntent: Intent?) {
        blockedLabelState = sourceIntent?.getStringExtra(EXTRA_BLOCKED_LABEL)
            ?.takeIf { it.isNotBlank() }
            ?: "Distraction"
        blockedTypeState = sourceIntent?.getStringExtra(EXTRA_BLOCKED_TYPE)
            ?.takeIf { it == TYPE_WEBSITE || it == TYPE_APP }
            ?: TYPE_APP
    }

    private fun exitToHome() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
        }
        startActivity(home)
        finishAndRemoveTask()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_BLOCKED_LABEL = "extra_blocked_label"
        const val EXTRA_BLOCKED_TARGET = "extra_blocked_target"
        const val EXTRA_BLOCKED_TYPE = "extra_blocked_type"
        const val TYPE_APP = "app"
        const val TYPE_WEBSITE = "website"
    }
}

@Composable
private fun ShieldContent(
    blockedLabel: String,
    isWebsite: Boolean,
    focusState: FocusState,
    nowMillis: Long,
    onBackToWork: () -> Unit,
    onForceUnlock: () -> Unit
) {
    val ext = LocalFlmwColors.current
    var showFrictionInput by remember { mutableStateOf(false) }
    var phrase by remember { mutableStateOf("") }
    val kindLabel = if (isWebsite) "website" else "app"

    val remainingMs = remember(focusState.endsAtMillis, focusState.indefinite, nowMillis) {
        val end = focusState.endsAtMillis
        if (focusState.indefinite || end == null) null
        else (end - nowMillis).coerceAtLeast(0L)
    }

    val progress = remember(remainingMs, focusState.totalDurationMillis) {
        if (remainingMs == null || focusState.totalDurationMillis <= 0L) null
        else (1f - (remainingMs.toFloat() / focusState.totalDurationMillis.toFloat())).coerceIn(0f, 1f)
    }

    val unlockTimeText = remember(focusState.endsAtMillis) {
        focusState.endsAtMillis?.let { end ->
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(end))
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            StatusPill(text = "403 · $blockedLabel blocked", active = true)
            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "403",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 54.sp,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Not allowed.",
                style = MaterialTheme.typography.displayLarge,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "This $kindLabel ($blockedLabel) is locked while you focus.",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.muted,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Prominent "Come back in ..." countdown card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, ext.hairline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (remainingMs != null) {
                        Text(
                            text = "COME BACK IN",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.muted,
                            letterSpacing = 1.4.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = formatCountdown(remainingMs),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 36.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        if (unlockTimeText != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Available again at $unlockTimeText",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.muted
                            )
                        }
                        if (progress != null) {
                            Spacer(modifier = Modifier.height(14.dp))
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = ext.hairline
                            )
                        }
                    } else {
                        Text(
                            text = "COME BACK LATER",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.muted,
                            letterSpacing = 1.4.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Until you end focus",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onBackToWork,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                Text("  Back to work")
            }

            Spacer(modifier = Modifier.height(32.dp))
            HorizontalDivider(color = ext.hairline)
            Spacer(modifier = Modifier.height(12.dp))

            TextButton(onClick = { showFrictionInput = !showFrictionInput }) {
                Text(
                    text = "Okay, unblock me. I really want to do it. I'm free from work. Turn it off.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.muted,
                    textAlign = TextAlign.Center
                )
            }

            if (showFrictionInput) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = phrase,
                    onValueChange = { phrase = it },
                    placeholder = { Text("Type: i am done working", fontFamily = FontFamily.Monospace) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onForceUnlock,
                    enabled = phrase.trim().equals("i am done working", ignoreCase = true),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Confirm unlock")
                }
            }
        }
    }
}

private fun formatCountdown(remainingMs: Long): String {
    val totalSeconds = (remainingMs + 999L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
