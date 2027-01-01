                        modifier = Modifier.fillMaxWidth().background(BgDark).navigationBarsPadding().imePadding().padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        NovaKillSwitchBar(
                            killSwitchActive = killSwitchActive,
                            onTriggerKill = { triggerKillSwitch() },
                            onResetKill = {
                                NovaAgentState.resetKillSwitch()
                                killSwitchActive = false
                                statusBanner = ""
                            }
                        )
                        if (statusBanner.isNotBlank()) {
                            Text(statusBanner, color = DangerRed, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp, start = 4.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Ask ${config.assistantName}...", color = TextMuted) },
                                shape = RoundedCornerShape(24.dp),
                                maxLines = 4,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { submitPrompt(inputText) }),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = SurfaceDark,
                                    unfocusedContainerColor = SurfaceDark,
                                    focusedBorderColor = AccentBlue,
                                    unfocusedBorderColor = Color(0xFF262D3D),
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                )
                            )
                            if (isSpeaking || isThinking || isListening) {
                                Box(
                                    modifier = Modifier.size(48.dp).clip(CircleShape).background(DangerRed).clickable { stopAllVoiceAndJobs() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = Color.White)
                                }
                            }
                            val showSend = inputText.isNotBlank() && !isListening
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(if (isListening) listOf(DangerRed, AccentViolet) else listOf(AccentBlue, AccentViolet)))
                                    .clickable { if (showSend) submitPrompt(inputText) else requestMic() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (showSend) Icons.AutoMirrored.Rounded.Send else Icons.Rounded.Mic,
                                    contentDescription = if (showSend) "Send" else "Voice",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                if (messages.isEmpty()) {
                    NovaOrbEmptyState(
                        assistantName = config.assistantName,
                        isActive = isListening || isThinking || isSpeaking,
                        hasApiKey = config.apiKey.isNotBlank(),
                        onOrbClick = { requestMic(enterLive = true, forceInterrupt = true) },
                        onOpenSettings = { showSettings = true },
                        modifier = Modifier.fillMaxSize().padding(innerPadding)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(innerPadding),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(messages, key = { it.id }) { message -> ChatBubble(message = message, assistantName = config.assistantName) }
                        if (isThinking) {
                            item {
                                Text("${config.assistantName} is thinking...", color = AccentBlue, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                            }
                        }
                    }
                }
            }
        }

        if (isLiveMode) {
            NovaLiveVoiceOverlay(
                assistantName = config.assistantName,
                isListening = isListening,
                isThinking = isThinking,
                isSpeaking = isSpeaking,
                isMuted = isLiveMuted,
                speakerEnabled = config.speakerEnabled,
                liveText = inputText,
                lastReply = messages.lastOrNull { it.role == "assistant" }?.content.orEmpty(),
                onOrbTap = {
                    isLiveMuted = false
                    requestMic(enterLive = true, forceInterrupt = true)
                },
                onToggleMute = {
                    isLiveMuted = !isLiveMuted
                    if (isLiveMuted) voiceManager.stopListeningOnly() else requestMic(enterLive = true, forceInterrupt = true)
                },
                onToggleSpeaker = {
                    val next = config.copy(speakerEnabled = !config.speakerEnabled)
                    config = next
                    storage.saveConfig(next)
                    if (!next.speakerEnabled) voiceManager.stopSpeakingAndPending()
                },
                onEndCall = {
                    isLiveMode = false
                    isLiveMuted = false
                    stopAllVoiceAndJobs()
                }
            )
        }

        if (showSettings) {
            NovaSettingsSheet(
                initialConfig = config,
                storage = storage,
                onDismiss = { showSettings = false },
                onSave = { updated ->
                    config = updated
                    storage.saveConfig(updated)
                    statusBanner = ""
                    showSettings = false
                },
                onWipeKeys = {
                    config = config.copy(apiKey = "", elevenLabsApiKey = "")
                    statusBanner = "All saved API keys wiped."
                }
            )
        }

        pendingAction?.let { action ->
            NovaActionConfirmDialog(
                action = action,
                accessibilityConnected = NovaAccessibilityService.getInstance() != null,
                onConfirm = {
                    pendingAction = null
                    val exec = NovaAgentEngine.execute(context, action)
                    exec.onSuccess { msg ->
                        statusBanner = msg
                        messages.add(ChatMessage(role = "assistant", content = "Done: $msg"))
                        persistCurrentSession()
                    }.onFailure { err ->
                        val errMsg = err.message ?: "Action failed."
                        statusBanner = errMsg
                        messages.add(ChatMessage(role = "assistant", content = "Action failed: $errMsg"))
                        persistCurrentSession()
                    }
                },
                onCancel = {
                    pendingAction = null
                    statusBanner = "Action cancelled."
                },
                onOpenAccessibilitySettings = {
                    NovaAccessibilityService.openAccessibilitySettings(context)
                }
            )
        }
    }
}
