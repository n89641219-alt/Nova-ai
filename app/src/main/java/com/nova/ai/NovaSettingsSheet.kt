    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var isFetching by remember { mutableStateOf(false) }
    var fetchStatus by remember { mutableStateOf("") }
    var confirmWipe by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("NOVA Configuration", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close", tint = TextMuted) }
            }

            Text("Chat AI Provider (BYOK)", color = AccentBlue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AiProvider.entries) { item ->
                    FilterChip(
                        selected = provider == item,
                        onClick = {
                            provider = item
                            apiKey = storage.loadKeyForProvider(item)
                            model = storage.loadModelForProvider(item)
                            baseUrl = storage.loadBaseUrlForProvider(item)
                            fetchedModels = emptyList()
                            fetchStatus = ""
                        },
                        label = { Text(item.label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentBlue.copy(alpha = 0.25f), selectedLabelColor = TextPrimary)
                    )
                }
            }

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("${provider.label} API Key (Encrypted)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Text(
                        text = if (revealKey) "Hide" else "Show",
                        color = AccentBlue,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { revealKey = !revealKey }.padding(end = 12.dp)
                    )
                }
            )

            if (provider == AiProvider.INFERWAY || provider == AiProvider.CUSTOM) {
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL (e.g. https://.../v1)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedButton(
                    onClick = {
                        isFetching = true
                        fetchStatus = ""
                        scope.launch {
                            val res = AiClient.fetchAvailableModels(baseUrl, apiKey)
                            isFetching = false
                            res.onSuccess { list ->
                                fetchedModels = list
                                if (model.isBlank() && list.isNotEmpty()) model = list.first()
                                fetchStatus = "${list.size} models loaded — tap a chip below."
                            }.onFailure { err ->
                                fetchStatus = err.message ?: "Failed to load models."
                            }
                        }
                    },
                    enabled = !isFetching,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isFetching) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AccentBlue)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (isFetching) "Fetching Models..." else "Fetch Models")
                }
                if (fetchStatus.isNotBlank()) {
                    Text(fetchStatus, color = if (fetchedModels.isNotEmpty()) AccentBlue else DangerRed, fontSize = 12.sp)
                }
                if (fetchedModels.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(fetchedModels.take(40)) { m ->
                            FilterChip(
                                selected = model == m,
                                onClick = { model = m },
                                label = { Text(m, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            } else if (provider == AiProvider.GEMINI) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")) { preset ->
                        FilterChip(selected = model == preset, onClick = { model = preset }, label = { Text(preset, fontSize = 12.sp) })
                    }
                }
            }

            OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

            HorizontalDivider(color = Color(0xFF232938), modifier = Modifier.padding(vertical = 4.dp))
            Text("Voice Engine", color = AccentViolet, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(VoiceEngine.entries) { engine ->
                    FilterChip(
                        selected = voiceEngine == engine,
                        onClick = { voiceEngine = engine },
                        label = { Text(engine.label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentViolet.copy(alpha = 0.25f), selectedLabelColor = TextPrimary)
                    )
                }
            }

            if (voiceEngine == VoiceEngine.ELEVENLABS) {
                OutlinedTextField(
                    value = elevenKey,
                    onValueChange = { elevenKey = it },
                    label = { Text("ElevenLabs API Key (Encrypted)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = if (revealElevenKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Text(
                            text = if (revealElevenKey) "Hide" else "Show",
                            color = AccentViolet,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable { revealElevenKey = !revealElevenKey }.padding(end = 12.dp)
                        )
                    }
                )
                OutlinedTextField(value = elevenVoiceId, onValueChange = { elevenVoiceId = it }, label = { Text("ElevenLabs Voice ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = elevenModelId, onValueChange = { elevenModelId = it }, label = { Text("ElevenLabs Model ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Text("Auto-fallback: Android TTS plays if ElevenLabs fails.", color = TextMuted, fontSize = 11.sp)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf("Neutral", "Male", "Female")) { style ->
                        FilterChip(
                            selected = voiceStyle == style,
                            onClick = { voiceStyle = style },
                            label = { Text(style) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentViolet.copy(alpha = 0.25f), selectedLabelColor = TextPrimary)
                        )
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF232938), modifier = Modifier.padding(vertical = 4.dp))
            Text("Persona & Security", color = TextMuted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            OutlinedTextField(value = assistantName, onValueChange = { assistantName = it }, label = { Text("Assistant Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(value = personality, onValueChange = { personality = it }, label = { Text("Personality & Tone") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)

            HorizontalDivider(color = Color(0xFF232938), modifier = Modifier.padding(vertical = 4.dp))
            NovaAccessibilitySettingsSection() // <-- Yahan jodi hai ye line

            TextButton(
                onClick = {
                    if (!confirmWipe) confirmWipe = true
                    else {
                        storage.wipeAllKeys()
                        apiKey = ""
                        elevenKey = ""
                        confirmWipe = false
                        fetchStatus = "All saved API keys wiped."
                        onWipeKeys()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.DeleteForever, contentDescription = null, tint = DangerRed, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (confirmWipe) "Tap again to confirm wiping all keys" else "Wipe All Saved Keys", color = DangerRed, fontSize = 13.sp)
            }

            Button(
                onClick = {
                    onSave(
                        initialConfig.copy(
                            provider = provider,
                            apiKey = apiKey,
                            model = model,
                            customBaseUrl = baseUrl,
                            assistantName = assistantName,
                            personality = personality,
                            voiceStyle = voiceStyle,
                            voiceEngine = voiceEngine,
                            elevenLabsApiKey = elevenKey,
                            elevenLabsVoiceId = elevenVoiceId,
                            elevenLabsModelId = elevenModelId
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
            ) {
                Text("Save Settings", fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}
