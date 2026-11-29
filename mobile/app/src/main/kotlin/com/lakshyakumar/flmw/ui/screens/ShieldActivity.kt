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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lakshyakumar.flmw.FlmwApplication
import com.lakshyakumar.flmw.data.ThemeMode
import com.lakshyakumar.flmw.service.FlmwVpnService
import com.lakshyakumar.flmw.ui.components.StatusPill
import com.lakshyakumar.flmw.ui.theme.FlmwTheme
import com.lakshyakumar.flmw.ui.theme.LocalFlmwColors
import kotlinx.coroutines.launch

/**
 * Full-screen editorial "403 · Not Allowed" shield displayed when a blocked app or website opens.
 * Intercepts Back navigation and routes straight to Home so the blocked app is never revealed.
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
            val dark = when (state.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            BackHandler(enabled = true) {
                exitToHome()
            }

            LaunchedEffect(state.active, state.endsAtMillis, state.indefinite) {
                if (!state.isEffectivelyActive()) {
                    finishAndRemoveTask()
                }
            }

            FlmwTheme(darkTheme = dark) {
                ShieldContent(
                    blockedLabel = blockedLabelState,
                    isWebsite = blockedTypeState == TYPE_WEBSITE,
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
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
    onBackToWork: () -> Unit,
    onForceUnlock: () -> Unit
) {
    val ext = LocalFlmwColors.current
    var showFrictionInput by remember { mutableStateOf(false) }
    var phrase by remember { mutableStateOf("") }
    val kindLabel = if (isWebsite) "website" else "app"

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            StatusPill(text = "403 · $blockedLabel blocked", active = true)
            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "403",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 56.sp,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Not allowed.",
                style = MaterialTheme.typography.displayLarge,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "You asked flmw to block this $kindLabel ($blockedLabel) during focus mode. Finish what you started.",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.muted,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(28.dp))
            Button(
                onClick = onBackToWork,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                Text("  Back to work")
            }

            Spacer(modifier = Modifier.height(40.dp))
            HorizontalDivider(color = ext.hairline)
            Spacer(modifier = Modifier.height(16.dp))

            TextButton(onClick = { showFrictionInput = !showFrictionInput }) {
                Text(
                    text = "Okay, unblock me. I really want to do it. I'm free from work. Turn it off.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.muted,
                    textAlign = TextAlign.Center
                )
            }

            if (showFrictionInput) {
                Spacer(modifier = Modifier.height(12.dp))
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
