package com.sanchar.meshline.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sanchar.meshline.data.AppGraph
import com.sanchar.meshline.data.AttachmentStore
import com.sanchar.meshline.data.MessageEntity
import com.sanchar.meshline.data.ProfileEntity
import com.sanchar.meshline.data.UserProfile
import com.sanchar.meshline.mesh.BleMeshService
import com.sanchar.meshline.mesh.MeshState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Composable
fun ProfileSetupScreen(
    permissionMessage: String,
    onCreateProfile: (String, String) -> Unit
) {
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var validation by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF101C2B), Color(0xFF0B1019), Color(0xFF090D14))
                )
            )
            .padding(horizontal = 24.dp, vertical = 30.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier.size(58.dp),
                shape = RoundedCornerShape(19.dp),
                color = Color(0xFF1B3445),
                border = BorderStroke(1.dp, Color(0xFF3B7288))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("M", color = Color(0xFF8CEBFA), fontSize = 31.sp, fontWeight = FontWeight.Black)
                }
            }
            Spacer(Modifier.height(24.dp))
            Text("MESHLINE", color = Color(0xFF8CEBFA), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            Spacer(Modifier.height(9.dp))
            Text(
                "A public room.\nNo internet required.",
                color = Color(0xFFF1F6FC),
                fontSize = 31.sp,
                lineHeight = 37.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(11.dp))
            Text(
                "Messages move directly between nearby Meshline phones using Bluetooth and peer-to-peer Wi-Fi. No internet connection or manual pairing is needed. Google Play services is required.",
                color = Color(0xFFAAB8C9),
                fontSize = 14.sp,
                lineHeight = 21.sp
            )
            Spacer(Modifier.height(30.dp))
            Text("YOUR USERNAME", color = Color(0xFFB8C8D9), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it.filter { char -> char.isLetterOrDigit() || char == '_' }.take(20) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Text("@", color = Color(0xFF7ADCF2), fontWeight = FontWeight.Bold) },
                placeholder = { Text("your_unique_name") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.None),
                colors = fieldColors(),
                shape = RoundedCornerShape(15.dp)
            )
            Spacer(Modifier.height(7.dp))
            Text("3–20 characters · letters, numbers and underscores", color = Color(0xFF8293A7), fontSize = 11.sp)
            Spacer(Modifier.height(20.dp))
            Text("DISPLAY NAME", color = Color(0xFFB8C8D9), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it.take(32) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.PersonOutline, contentDescription = null, tint = Color(0xFF7ADCF2)) },
                placeholder = { Text("How people see you") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                colors = fieldColors(),
                shape = RoundedCornerShape(15.dp)
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                color = Color(0xFF172331),
                shape = RoundedCornerShape(13.dp),
                border = BorderStroke(1.dp, Color(0xFF28394B))
            ) {
                Row(modifier = Modifier.padding(13.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Default.Bolt, contentDescription = null, tint = Color(0xFF8CEBFA), modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(9.dp))
                    Text(
                        "Your username is permanent and cannot be changed after setup. Your display name can be edited later.",
                        color = Color(0xFFB4C2D1),
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
            if (validation.isNotBlank() || permissionMessage.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(validation.ifBlank { permissionMessage }, color = Color(0xFFFFA0A8), fontSize = 12.sp)
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = {
                    validation = when {
                        !username.matches(Regex("^[a-zA-Z0-9_]{3,20}$")) -> "Enter a valid username."
                        displayName.trim().length !in 2..32 -> "Display name must be 2–32 characters."
                        else -> ""
                    }
                    if (validation.isBlank()) onCreateProfile(username, displayName)
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7ADCF2), contentColor = Color(0xFF08212A))
            ) {
                Text("Create profile & join", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            Spacer(Modifier.height(13.dp))
            Text("One public room · Local database · Phone-to-phone relays", color = Color(0xFF728398), fontSize = 11.sp)
        }
    }
}

@Composable
fun ChatScreen(
    profile: UserProfile,
    meshState: MeshState,
    permissionMessage: String,
    onRequestMesh: () -> Unit,
    onProfileUpdated: (UserProfile) -> Unit
) {
    val context = LocalContext.current
    val messages by AppGraph.repository.messages.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var draft by rememberSaveable { mutableStateOf("") }
    var selectedProfile by remember { mutableStateOf<ProfileEntity?>(null) }
    var pendingDelete by remember { mutableStateOf<MessageEntity?>(null) }
    var pendingAttachmentId by rememberSaveable { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf("") }
    var initialScrollDone by rememberSaveable { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                errorText = "Preparing image…"
                val attachment = withContext(Dispatchers.IO) { AttachmentStore.importImage(context, uri) }
                if (attachment == null) {
                    errorText = "Could not prepare that image. Try a smaller photo."
                } else {
                    pendingAttachmentId = attachment.id
                    errorText = ""
                }
            }
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            val lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val shouldFollowNewMessages = !initialScrollDone || lastVisibleIndex >= messages.size - 3
            if (shouldFollowNewMessages) listState.scrollToItem(messages.lastIndex)
            initialScrollDone = true
        }
    }
    LaunchedEffect(profile.userId, profile.displayName, profile.bio) {
        AppGraph.repository.saveProfile(profile.toEntity())
    }

    fun sendMessage() {
        val body = draft.trim()
        val attachmentId = pendingAttachmentId
        if (body.isEmpty() && attachmentId == null) return
        if (body.length > 320) {
            errorText = "Messages are limited to 320 characters."
            return
        }
        val message = MessageEntity(
            id = UUID.randomUUID().toString(),
            authorId = profile.userId,
            username = profile.username,
            displayName = profile.displayName,
            body = body,
            createdAt = System.currentTimeMillis(),
            hopsLeft = 64,
            attachmentId = attachmentId,
            attachmentType = if (attachmentId != null) AttachmentStore.IMAGE_MIME else null,
            attachmentReady = attachmentId != null
        )
        draft = ""
        pendingAttachmentId = null
        errorText = ""
        scope.launch {
            try {
                val inserted = AppGraph.repository.addMessage(message)
                if (inserted) {
                    // Persist first. The service sends immediately when linked and also
                    // includes this message in its next peer catch-up sync.
                    BleMeshService.sendMessage(context, message)
                    attachmentId?.let { id ->
                        BleMeshService.sendAttachment(context, id, AttachmentStore.IMAGE_MIME)
                    }
                    if (meshState.connectedPeers == 0) {
                        Toast.makeText(
                            context,
                            "Saved on this phone. Waiting for a nearby Meshline data link to sync it.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    draft = body
                    pendingAttachmentId = attachmentId
                    errorText = "The message was not saved. Please try again."
                }
            } catch (error: Exception) {
                draft = body
                pendingAttachmentId = attachmentId
                errorText = "Could not save message: ${error.localizedMessage ?: "storage error"}"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B1019))
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF101A27))
                .padding(start = 19.dp, end = 13.dp, top = 15.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(41.dp),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1B3445),
                border = BorderStroke(1.dp, Color(0xFF35677A))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("M", color = Color(0xFF8CEBFA), fontWeight = FontWeight.Black, fontSize = 23.sp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Meshline", color = Color(0xFFF0F5FB), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("THE OPEN PUBLIC ROOM", color = Color(0xFF8C9DB1), fontSize = 9.sp, letterSpacing = 1.7.sp, fontWeight = FontWeight.Bold)
            }
            Surface(
                onClick = {
                    selectedProfile = profile.toEntity()
                },
                shape = CircleShape,
                color = Color(0xFF1C2A3A),
                border = BorderStroke(1.dp, Color(0xFF34495E))
            ) {
                Box(modifier = Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    Text(profile.displayName.take(1).uppercase(), color = Color(0xFF8CEBFA), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            color = if (meshState.active) Color(0xFF122B2F) else Color(0xFF211F2B),
            shape = RoundedCornerShape(15.dp),
            border = BorderStroke(1.dp, if (meshState.active) Color(0xFF28636A) else Color(0xFF51404A))
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (meshState.active) Icons.Default.WifiTethering else Icons.Default.Bolt,
                    contentDescription = null,
                    tint = if (meshState.active) Color(0xFF82E9D2) else Color(0xFFFFC47B),
                    modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (meshState.active) "MESH ACTIVE · ${meshState.nearbyPeers} NEARBY · ${meshState.connectedPeers} LINKED" else "MESH NOT CONNECTED",
                        color = if (meshState.active) Color(0xFF9DEBD9) else Color(0xFFFFCB8C),
                        fontSize = 10.sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        meshState.status,
                        color = Color(0xFFACB9C7),
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (!meshState.active) {
                    TextButton(onClick = onRequestMesh) {
                        Text("Connect", color = Color(0xFF8CEBFA), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (permissionMessage.isNotBlank()) {
            Text(permissionMessage, color = Color(0xFFFFA0A8), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 3.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 19.dp, end = 19.dp, top = 3.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = Color(0xFF7ADCF2), modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("PUBLIC LOUNGE", color = Color(0xFFD7E3EF), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
            Spacer(Modifier.weight(1f))
            Text("${messages.size} stored", color = Color(0xFF718399), fontSize = 10.sp)
        }

        if (messages.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(30.dp)) {
                    Surface(shape = CircleShape, color = Color(0xFF172638), modifier = Modifier.size(68.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = Color(0xFF7ADCF2), modifier = Modifier.size(29.dp))
                        }
                    }
                    Spacer(Modifier.height(15.dp))
                    Text("The room is quiet.", color = Color(0xFFE8F0F7), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(7.dp))
                    Text(
                        "Send the first message. Nearby Meshline phones can receive it and pass it along to other phones they meet.",
                        color = Color(0xFF92A3B7),
                        fontSize = 13.sp,
                        lineHeight = 20.sp
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    MessageBubble(
                        message = message,
                        isMine = message.authorId == profile.userId,
                        onProfileClick = {
                            scope.launch {
                                selectedProfile = AppGraph.repository.getProfile(message.authorId)
                                    ?: ProfileEntity(
                                        userId = message.authorId,
                                        username = message.username,
                                        displayName = message.displayName,
                                        bio = "",
                                        lastSeenAt = message.createdAt
                                    )
                            }
                        },
                        onDelete = { pendingDelete = message }
                    )
                }
            }
        }

        if (errorText.isNotBlank()) {
            Text(errorText, color = Color(0xFFFFA0A8), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 17.dp, vertical = 3.dp))
        }
        Surface(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            color = Color(0xFF101A27),
            tonalElevation = 5.dp
        ) {
            Column {
                if (pendingAttachmentId != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = Color(0xFF8CEBFA), modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Photo ready · will be shared over the mesh", color = Color(0xFFB8C8D8), fontSize = 11.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { pendingAttachmentId = null }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Remove photo", tint = Color(0xFF9AABBD), modifier = Modifier.size(17.dp))
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    IconButton(onClick = { imagePicker.launch("image/*") }, modifier = Modifier.size(46.dp)) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Attach image", tint = Color(0xFF8CEBFA), modifier = Modifier.size(23.dp))
                    }
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(320); errorText = "" },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Write to everyone…", color = Color(0xFF788CA2), fontSize = 13.sp) },
                        shape = RoundedCornerShape(17.dp),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        colors = fieldColors(),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color(0xFFEAF2FA))
                    )
                    Spacer(Modifier.width(8.dp))
                    val canSend = draft.trim().isNotEmpty() || pendingAttachmentId != null
                    Surface(
                        onClick = ::sendMessage,
                        enabled = canSend,
                        shape = RoundedCornerShape(16.dp),
                        color = if (canSend) Color(0xFF7ADCF2) else Color(0xFF263545)
                    ) {
                        Box(modifier = Modifier.size(50.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Send, contentDescription = "Send message", tint = if (canSend) Color(0xFF08212A) else Color(0xFF74879B), modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }

    selectedProfile?.let { target ->
        ProfileDialog(
            target = target,
            isMine = target.userId == profile.userId,
            onDismiss = { selectedProfile = null },
            onSave = { displayName, bio ->
                val updated = AppGraph.profileStore.updateProfile(displayName, bio)
                if (updated != null) {
                    onProfileUpdated(updated)
                    scope.launch { AppGraph.repository.saveProfile(updated.toEntity()) }
                    BleMeshService.publishProfile(context)
                    selectedProfile = null
                    Toast.makeText(context, "Profile saved successfully.", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Color(0xFF142131),
            title = { Text("Delete your message?", color = Color(0xFFEAF2FA), fontWeight = FontWeight.Bold) },
            text = { Text("This removes your message from the public room and sends a deletion notice through the mesh. Offline phones will receive it when they reconnect.", color = Color(0xFFB3C1D0)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        val deletion = AppGraph.repository.deleteOwnMessage(target.id, profile.userId)
                        if (deletion != null) {
                            BleMeshService.sendDeletion(context, deletion)
                            Toast.makeText(context, "Message deleted.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("Delete message", color = Color(0xFFFF929C), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = Color(0xFF9AACBF)) }
            }
        )
    }
}

@Composable
private fun MessageBubble(
    message: MessageEntity,
    isMine: Boolean,
    onProfileClick: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    var showActions by remember(message.id) { mutableStateOf(false) }
    val bubbleColor = if (isMine) Color(0xFF173344) else Color(0xFF151F2D)
    val borderColor = if (isMine) Color(0xFF28566A) else Color(0xFF28394B)
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = if (isMine) Alignment.End else Alignment.Start) {
        Card(
            modifier = Modifier.fillMaxWidth(0.91f),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isMine) 16.dp else 5.dp,
                bottomEnd = if (isMine) 5.dp else 16.dp
            ),
            colors = CardDefaults.cardColors(containerColor = bubbleColor),
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = onProfileClick,
                        shape = CircleShape,
                        color = if (isMine) Color(0xFF22566A) else Color(0xFF273A50),
                        modifier = Modifier.size(26.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(message.displayName.take(1).uppercase(), color = Color(0xFF9DEBFA), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        TextButton(onClick = onProfileClick, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text(message.displayName, color = Color(0xFFE1EDF7), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(5.dp))
                            Text("@${message.username}", color = Color(0xFF7ADCF2), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(formatTime(message.createdAt), color = Color(0xFF7F91A6), fontSize = 9.sp)
                    if (isMine) {
                        Box {
                            IconButton(onClick = { showActions = true }, modifier = Modifier.size(27.dp)) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Message actions", tint = Color(0xFF91A5B9), modifier = Modifier.size(17.dp))
                            }
                            DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                                DropdownMenuItem(
                                    text = { Text("Delete message") },
                                    leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null) },
                                    onClick = { showActions = false; onDelete() }
                                )
                            }
                        }
                    }
                }
                if (message.body.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    ClickableMessageText(message.body)
                }
                val currentAttachmentId = message.attachmentId
                if (currentAttachmentId != null) {
                    val bitmap by produceState<android.graphics.Bitmap?>(
                        initialValue = null,
                        currentAttachmentId,
                        message.attachmentReady
                    ) {
                        value = withContext(Dispatchers.IO) {
                            AttachmentStore.decodeBitmap(context, currentAttachmentId)
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = "Shared image",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Text("Receiving photo…", color = Color(0xFF91A5B9), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClickableMessageText(body: String) {
    val context = LocalContext.current
    val annotated = remember(body) {
        buildAnnotatedString {
            val linkPattern = Regex("(?i)(?:https?://|www\\.)[^\\s<>]+|(?:[a-z0-9-]+\\.)+[a-z]{2,}(?:/[^\\s<>]*)?")
            var cursor = 0
            linkPattern.findAll(body).forEach { match ->
                if (match.range.first > cursor) append(body.substring(cursor, match.range.first))
                val raw = match.value
                val clean = raw.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')
                val trailing = raw.substring(clean.length)
                val url = if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
                    clean
                } else "https://$clean"
                pushStringAnnotation(tag = "URL", annotation = url)
                withStyle(SpanStyle(color = Color(0xFF7ADCF2), textDecoration = TextDecoration.Underline)) {
                    append(clean)
                }
                pop()
                append(trailing)
                cursor = match.range.last + 1
            }
            if (cursor < body.length) append(body.substring(cursor))
        }
    }
    ClickableText(
        text = annotated,
        style = TextStyle(color = Color(0xFFEDF3F9), fontSize = 14.sp, lineHeight = 20.sp),
        onClick = { offset ->
            annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let { annotation ->
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(annotation.item)))
                }.onFailure {
                    Toast.makeText(context, "No app can open this link.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    )
}

@Composable
private fun ProfileDialog(
    target: ProfileEntity,
    isMine: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var displayName by remember(target.userId, target.displayName) { mutableStateOf(target.displayName) }
    var bio by remember(target.userId, target.bio) { mutableStateOf(target.bio) }
    var validation by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF142131),
        titleContentColor = Color(0xFFEAF2FA),
        textContentColor = Color(0xFFB3C1D0),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = Color(0xFF24465A), modifier = Modifier.size(38.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(target.displayName.take(1).uppercase(), color = Color(0xFF9DEBFA), fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.width(11.dp))
                Column {
                    Text(target.displayName, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("@${target.username}", color = Color(0xFF7ADCF2), fontSize = 12.sp)
                }
            }
        },
        text = {
            Column {
                Text(if (isMine) "YOUR PUBLIC PROFILE" else "PUBLIC PROFILE", color = Color(0xFF8094AA), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                Spacer(Modifier.height(14.dp))
                Text("Username · permanent", color = Color(0xFF8799AC), fontSize = 11.sp)
                Text("@${target.username}", color = Color(0xFFEAF2FA), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.height(14.dp))
                if (isMine) {
                    Text("Display name", color = Color(0xFFB6C5D5), fontSize = 11.sp)
                    Spacer(Modifier.height(5.dp))
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it.take(32) },
                        singleLine = true,
                        placeholder = { Text("Display name") },
                        colors = fieldColors(),
                        shape = RoundedCornerShape(13.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("About", color = Color(0xFFB6C5D5), fontSize = 11.sp)
                    Spacer(Modifier.height(5.dp))
                    OutlinedTextField(
                        value = bio,
                        onValueChange = { bio = it.take(100) },
                        placeholder = { Text("A little about you (optional)") },
                        maxLines = 3,
                        colors = fieldColors(),
                        shape = RoundedCornerShape(13.dp)
                    )
                    if (validation.isNotBlank()) {
                        Spacer(Modifier.height(7.dp))
                        Text(validation, color = Color(0xFFFFA0A8), fontSize = 11.sp)
                    }
                } else {
                    Text("Display name", color = Color(0xFF8799AC), fontSize = 11.sp)
                    Text(target.displayName, color = Color(0xFFEAF2FA), fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    Text("About", color = Color(0xFF8799AC), fontSize = 11.sp)
                    Text(target.bio.ifBlank { "No bio added." }, color = Color(0xFFEAF2FA), fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    Text("Meshline ID", color = Color(0xFF8799AC), fontSize = 11.sp)
                    Text(target.userId.take(16), color = Color(0xFF9FAFC0), fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            if (isMine) {
                TextButton(onClick = {
                    if (displayName.trim().length !in 2..32) validation = "Display name must be 2–32 characters."
                    else {
                        onSave(displayName, bio)
                    }
                }) { Text("Save profile", color = Color(0xFF7ADCF2), fontWeight = FontWeight.Bold) }
            } else {
                TextButton(onClick = onDismiss) { Text("Close", color = Color(0xFF7ADCF2)) }
            }
        },
        dismissButton = {
            if (isMine) TextButton(onClick = onDismiss) { Text("Done", color = Color(0xFF9AACBF)) }
        }
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color(0xFFEAF2FA),
    unfocusedTextColor = Color(0xFFEAF2FA),
    focusedBorderColor = Color(0xFF62CBE3),
    unfocusedBorderColor = Color(0xFF34465B),
    focusedLabelColor = Color(0xFF7ADCF2),
    unfocusedLabelColor = Color(0xFF8FA1B5),
    cursorColor = Color(0xFF7ADCF2),
    focusedContainerColor = Color(0xFF111B28),
    unfocusedContainerColor = Color(0xFF111B28)
)

private fun UserProfile.toEntity() = ProfileEntity(
    userId = userId,
    username = username,
    displayName = displayName,
    bio = bio,
    lastSeenAt = System.currentTimeMillis()
)

private fun formatTime(timestamp: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
