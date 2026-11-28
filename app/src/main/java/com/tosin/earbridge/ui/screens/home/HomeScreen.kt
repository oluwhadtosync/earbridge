package com.tosin.earbridge.ui.screens.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionDisabled
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.tosin.earbridge.data.model.AudioOutputRoute
import com.tosin.earbridge.data.model.HybridSource
import com.tosin.earbridge.data.model.LanguageCatalog
import com.tosin.earbridge.data.model.MessageDirection
import com.tosin.earbridge.data.model.SupportedLanguage
import com.tosin.earbridge.data.model.TranslationLine
import com.tosin.earbridge.data.model.TranslationSession
import com.tosin.earbridge.di.AppContainer
import com.tosin.earbridge.ui.components.AudioRouteChip
import com.tosin.earbridge.ui.components.HybridBadgeChip
import com.tosin.earbridge.ui.components.LanguagePairSelector
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    container: AppContainer,
    onNavigateToEngine: () -> Unit,
    onNavigateToHistory: () -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    // Preferences & Audio State
    val settings by container.userPreferencesRepository.settingsFlow.collectAsState(
        initial = com.tosin.earbridge.data.local.UserSettings()
    )
    val audioRoute by container.audioRouteMonitor.currentRoute.collectAsState()
    val isListening by container.speechEngine.isListening.collectAsState()
    val partialText by container.speechEngine.partialText.collectAsState()
    val captionOnly by container.voiceOut.captionOnlyMode.collectAsState()
    val lastNotice by container.voiceOut.lastNotice.collectAsState()

    // Session State
    var srcLanguage by remember(settings.defaultSrcLang) {
        mutableStateOf(LanguageCatalog.findByCode(settings.defaultSrcLang))
    }
    var tgtLanguage by remember(settings.defaultTgtLang) {
        mutableStateOf(LanguageCatalog.findByCode(settings.defaultTgtLang))
    }
    val currentSessionLines = remember { mutableStateListOf<TranslationLine>() }
    var currentSessionId by remember { mutableStateOf(UUID.randomUUID().toString()) }

    var isReplyingMode by remember { mutableStateOf(false) }

    // Permission launcher for audio recording
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            container.speechEngine.startListening(srcLanguage.code)
        }
    }

    // Collect speech recognition final utterances
    LaunchedEffect(Unit) {
        container.speechEngine.finalUtterance.collect { utterance ->
            if (utterance.isBlank()) return@collect

            val recentContext = currentSessionLines.takeLast(2).map { it.original }

            if (isReplyingMode) {
                // Reply mode: Me -> Them (I spoke English, translate to their language and speak aloud)
                val result = container.translationRouter.translate(
                    text = utterance,
                    srcLangCode = tgtLanguage.code, // My language
                    srcLangName = tgtLanguage.name,
                    tgtLangCode = srcLanguage.code, // Their language
                    tgtLangName = srcLanguage.name,
                    recentContext = recentContext,
                    localPolicyOverride = settings.routingPolicyOverride
                )

                val line = TranslationLine(
                    direction = MessageDirection.REPLY,
                    original = utterance,
                    translated = result.translatedText,
                    srcLang = tgtLanguage.code,
                    tgtLang = srcLanguage.code,
                    inferenceSource = result.source,
                    latencyMs = result.latencyMs,
                    routeReason = result.reason,
                    isOffline = result.isOffline
                )
                currentSessionLines.add(line)

                // Speak out loud through phone speaker for other person
                container.voiceOut.speakReplyAloud(result.translatedText, srcLanguage.code)

                // Persist line
                container.historyRepository.addLineToSession(currentSessionId, line)
            } else {
                // Listen mode: Them -> Me (They spoke their language, translate to mine and speak in earbuds)
                val result = container.translationRouter.translate(
                    text = utterance,
                    srcLangCode = srcLanguage.code,
                    srcLangName = srcLanguage.name,
                    tgtLangCode = tgtLanguage.code,
                    tgtLangName = tgtLanguage.name,
                    recentContext = recentContext,
                    localPolicyOverride = settings.routingPolicyOverride
                )

                val line = TranslationLine(
                    direction = MessageDirection.LISTEN,
                    original = utterance,
                    translated = result.translatedText,
                    srcLang = srcLanguage.code,
                    tgtLang = tgtLanguage.code,
                    inferenceSource = result.source,
                    latencyMs = result.latencyMs,
                    routeReason = result.reason,
                    isOffline = result.isOffline
                )
                currentSessionLines.add(line)

                // Speak translation into earbuds or speaker
                container.voiceOut.speakListen(result.translatedText, tgtLanguage.code)

                // Persist line
                container.historyRepository.addLineToSession(currentSessionId, line)
            }

            scope.launch {
                if (currentSessionLines.isNotEmpty()) {
                    listState.animateScrollToItem(currentSessionLines.size - 1)
                }
            }
        }
    }

    // Auto-scroll when new line appears
    LaunchedEffect(currentSessionLines.size) {
        if (currentSessionLines.isNotEmpty()) {
            listState.animateScrollToItem(currentSessionLines.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "EarBridge",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        AudioRouteChip(route = audioRoute)
                    }
                },
                actions = {
                    IconButton(onClick = onNavigateToEngine) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Engine Status"
                        )
                    }
                    IconButton(onClick = onNavigateToHistory) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = "History"
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Partial utterance live speech bubble
                AnimatedVisibility(visible = partialText.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Hearing: \"$partialText\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Caption-only quick toggle
                    IconButton(
                        onClick = { container.voiceOut.setCaptionOnly(!captionOnly) }
                    ) {
                        Icon(
                            imageVector = if (captionOnly) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionDisabled,
                            contentDescription = "Toggle Caption Mode",
                            tint = if (captionOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Primary Start/Stop continuous listening button
                    Button(
                        onClick = {
                            if (isListening) {
                                container.speechEngine.stopListening()
                                // Save session summary to Firestore
                                if (currentSessionLines.isNotEmpty()) {
                                    scope.launch {
                                        val session = TranslationSession(
                                            id = currentSessionId,
                                            createdAt = System.currentTimeMillis(),
                                            srcLang = srcLanguage.code,
                                            tgtLang = tgtLanguage.code,
                                            title = "${srcLanguage.name} → ${tgtLanguage.name}",
                                            deviceLines = currentSessionLines.count { it.inferenceSource == HybridSource.ON_DEVICE },
                                            cloudLines = currentSessionLines.count { it.inferenceSource == HybridSource.IN_CLOUD },
                                            lines = currentSessionLines.toList()
                                        )
                                        container.historyRepository.saveSession(session)
                                        currentSessionId = UUID.randomUUID().toString()
                                    }
                                }
                            } else {
                                val hasAudioPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED

                                if (hasAudioPerm) {
                                    container.speechEngine.startListening(srcLanguage.code)
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isListening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (isListening) Icons.Default.Stop else Icons.Default.Mic,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = if (isListening) "Pause Listening" else "Start Listening")
                    }

                    // Hold / Tap to Reply button (Me -> Them via speaker)
                    FilledTonalButton(
                        onClick = {
                            isReplyingMode = !isReplyingMode
                            if (isReplyingMode) {
                                container.speechEngine.startListening(tgtLanguage.code)
                            } else {
                                container.speechEngine.startListening(srcLanguage.code)
                            }
                        },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (isReplyingMode) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = if (isReplyingMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isReplyingMode) "Replying..." else "Reply Aloud",
                            fontWeight = if (isReplyingMode) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Speaker warning notice if earbuds not connected
            if (audioRoute is AudioOutputRoute.BuiltinSpeaker) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "No earbuds connected. Playing on phone speaker.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // Notice banner (e.g. no TTS voice for this language)
            if (lastNotice != null) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = lastNotice!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }
            }

            // Language pair selectors
            LanguagePairSelector(
                srcLanguage = srcLanguage,
                tgtLanguage = tgtLanguage,
                onSrcLanguageChanged = { newSrc ->
                    srcLanguage = newSrc
                    if (isListening && !isReplyingMode) {
                        container.speechEngine.startListening(newSrc.code)
                    }
                },
                onTgtLanguageChanged = { newTgt ->
                    tgtLanguage = newTgt
                },
                onSwapLanguages = {
                    val temp = srcLanguage
                    srcLanguage = tgtLanguage
                    tgtLanguage = temp
                    if (isListening) {
                        container.speechEngine.startListening(tgtLanguage.code)
                    }
                }
            )

            // Transcript LazyColumn
            if (currentSessionLines.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(64.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Pick the languages, put in your earbuds, and tap Start.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Speech is transcribed and translated live into your ear.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(currentSessionLines, key = { it.id }) { line ->
                        TranscriptBubble(line = line)
                    }
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun TranscriptBubble(line: TranslationLine) {
    val isReply = line.direction == MessageDirection.REPLY

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isReply) Alignment.End else Alignment.Start
    ) {
        Card(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isReply) 16.dp else 4.dp,
                bottomEnd = if (isReply) 4.dp else 16.dp
            ),
            colors = CardDefaults.cardColors(
                containerColor = if (isReply) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth(0.92f)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                // Speaker role label
                Text(
                    text = if (isReply) "You (Spoken Aloud)" else "Speaker (${line.srcLang.uppercase()})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    fontWeight = FontWeight.SemiBold
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Original utterance (small font)
                Text(
                    text = line.original,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Translated utterance (large prominent font)
                Text(
                    text = line.translated,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Hybrid inference badge chip
                HybridBadgeChip(
                    source = line.inferenceSource,
                    latencyMs = line.latencyMs,
                    routeReason = line.routeReason,
                    isOffline = line.isOffline
                )
            }
        }
    }
}
