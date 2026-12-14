package com.azsaidi.shasha.ui

import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.painterResource
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Cloud
import com.azsaidi.shasha.data.CloudDevice
import com.azsaidi.shasha.data.CloudStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** The app's own icon. */
@Composable
internal fun AppLogo(modifier: Modifier) {
    Image(painterResource(R.drawable.ic_app_logo), contentDescription = null, modifier = modifier)
}

/** Opens the Shasha account: its page, or signing in. */
internal val LocalOpenProfile = staticCompositionLocalOf<() -> Unit> { {} }

/** Whether the account is signed in and syncing (its button is coloured then). */
internal val cloudSignedIn: Boolean get() = Cloud.email != null && Cloud.status != CloudStatus.ENDED

/** TV: the Shasha account, at the top right of every page. */
@Composable
internal fun ProfileButton() {
    val open = LocalOpenProfile.current
    IconButton(onClick = open, modifier = Modifier.focusRing(CircleShape)) {
        Icon(
            Icons.Filled.AccountCircle,
            contentDescription = stringResource(R.string.cloud_account),
            tint = if (cloudSignedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The account page behind the profile button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(onBack: () -> Unit, onCloud: (signUp: Boolean) -> Unit, onCloudPage: (route: String) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.focusRing(CircleShape)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AppLogo(Modifier.size(72.dp).align(Alignment.CenterHorizontally))
                Text(
                    stringResource(R.string.cloud_account),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                CloudSettings(onCloud, onCloudPage)
                CloudDevices()
            }
        }
    }
}

/** Everywhere the account is signed in; pressing another device signs it out. */
@Composable
private fun CloudDevices() {
    if (!cloudSignedIn) return
    LaunchedEffect(Cloud.email) { Cloud.loadDevices() }
    val devices = Cloud.devices ?: return
    val context = LocalContext.current
    // Not this screen's scope: it goes on when the page is closed.
    val scope = remember { kotlinx.coroutines.MainScope() }
    var leaving by remember { mutableStateOf<CloudDevice?>(null) }
    var leavingAll by remember { mutableStateOf(false) }

    fun signOut(id: String?) {
        scope.launch {
            val message = try {
                Cloud.signOutDevice(id)
                context.getString(R.string.cloud_device_done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Cloud.friendly(context, e)
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    Text(
        stringResource(R.string.cloud_devices),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp),
    )
    val shape = RoundedCornerShape(16.dp)
    for (device in devices) {
        Row(
            Modifier
                .fillMaxWidth()
                .focusRing(shape)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                // (This device can be reached with the remote too, so the list scrolls.)
                .clickable { if (!device.isThis) leaving = device }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                when (device.kind) {
                    "tv" -> Icons.Filled.Tv
                    "tablet" -> Icons.Filled.TabletAndroid
                    "computer" -> Icons.Filled.Computer
                    else -> Icons.Filled.PhoneAndroid
                },
                contentDescription = null,
                tint = if (device.isThis) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(deviceName(device), style = MaterialTheme.typography.titleSmall)
                Text(
                    if (device.isThis) {
                        stringResource(R.string.cloud_this_device)
                    } else {
                        stringResource(
                            R.string.cloud_device_seen,
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(device.seenAt)),
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (device.isThis) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!device.isThis) {
                Icon(
                    Icons.AutoMirrored.Filled.Logout,
                    contentDescription = stringResource(R.string.cloud_sign_out),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (devices.count { !it.isThis } > 1) {
        SoftButton(onClick = { leavingAll = true }, danger = true, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
            Text(stringResource(R.string.cloud_devices_out))
        }
    }

    leaving?.let { device ->
        ConfirmDialog(
            title = stringResource(R.string.cloud_device_out, deviceName(device)),
            body = stringResource(if (device.version == null) R.string.cloud_device_out_old else R.string.cloud_device_out_body),
            confirm = stringResource(R.string.cloud_sign_out),
            onConfirm = { signOut(device.id) },
            onDismiss = { leaving = null },
        )
    }
    if (leavingAll) {
        ConfirmDialog(
            title = stringResource(R.string.cloud_devices_out),
            body = stringResource(R.string.cloud_devices_out_body),
            confirm = stringResource(R.string.cloud_sign_out),
            onConfirm = { signOut(null) },
            onDismiss = { leavingAll = false },
        )
    }
}

@Composable
private fun deviceName(device: CloudDevice): String = device.name ?: stringResource(
    when (device.kind) {
        "android" -> R.string.cloud_device_android
        "computer" -> R.string.cloud_device_windows
        else -> R.string.cloud_device_iphone
    },
)

private enum class CloudMode { SIGN_IN, SIGN_UP, FORGOT, CODE, CHANGE }

/** Sign in to a Shasha account, create one, or choose a new password. [changing]: the signed-in account gets a new one. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CloudScreen(signUp: Boolean, onBack: () -> Unit, onDone: () -> Unit, changing: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableStateOf(if (changing) CloudMode.CHANGE else if (signUp) CloudMode.SIGN_UP else CloudMode.SIGN_IN) }
    var email by rememberSaveable { mutableStateOf(Cloud.email.orEmpty()) }
    var current by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val isTv = rememberIsTv()

    fun signedIn() {
        Toast.makeText(context, context.getString(if (changing) R.string.cloud_password_changed else R.string.cloud_signed_in), Toast.LENGTH_LONG).show()
        onDone()
    }

    fun show(next: CloudMode, message: String? = null) {
        mode = next
        note = message
        error = null
    }

    fun submit() {
        if (busy) return
        val address = email.trim()
        error = when {
            '@' !in address -> context.getString(if (mode == CloudMode.FORGOT) R.string.cloud_err_email else R.string.cloud_err_fill)
            mode == CloudMode.FORGOT -> null
            mode == CloudMode.CODE && code.isBlank() -> context.getString(R.string.cloud_err_code)
            mode == CloudMode.CHANGE && current.isEmpty() -> context.getString(R.string.cloud_err_current)
            password.isEmpty() && !changing -> context.getString(R.string.cloud_err_fill)
            mode != CloudMode.SIGN_IN && password.length < 8 -> context.getString(R.string.cloud_err_weak)
            mode == CloudMode.CHANGE && password == current -> context.getString(R.string.cloud_err_same)
            else -> null
        }
        if (error != null) return
        busy = true
        scope.launch {
            try {
                val finished = when (mode) {
                    CloudMode.SIGN_IN -> {
                        Cloud.signIn(address, password)
                        true
                    }
                    CloudMode.SIGN_UP -> Cloud.signUp(address, password).also {
                        if (!it) show(CloudMode.SIGN_IN, context.getString(R.string.cloud_confirm_mail))
                    }
                    CloudMode.FORGOT -> {
                        Cloud.sendResetCode(address)
                        password = ""
                        show(CloudMode.CODE, context.getString(R.string.cloud_code_sent, address))
                        false
                    }
                    CloudMode.CODE -> {
                        Cloud.resetPassword(address, code.trim(), password)
                        true
                    }
                    CloudMode.CHANGE -> {
                        Cloud.changePassword(current, password)
                        true
                    }
                }
                if (finished) signedIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = Cloud.friendly(context, e)
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (changing) R.string.cloud_change_password else R.string.cloud_account)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.focusRing(CircleShape)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Row(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            if (isTv && (mode == CloudMode.SIGN_IN || mode == CloudMode.SIGN_UP)) {
                PhoneCloudPanel(
                    onSignedIn = { signedIn() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val field = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                val shape = RoundedCornerShape(14.dp)
                AppLogo(Modifier.size(72.dp))
                Text(
                    note ?: stringResource(
                        when (mode) {
                            CloudMode.FORGOT -> R.string.cloud_forgot_body
                            CloudMode.CHANGE -> R.string.cloud_change_body
                            else -> R.string.cloud_intro
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = field,
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.cloud_email)) },
                    singleLine = true,
                    enabled = mode != CloudMode.CODE && !changing,
                    shape = shape,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = if (mode == CloudMode.FORGOT) ImeAction.Done else ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = field,
                )
                if (mode == CloudMode.CODE) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text(stringResource(R.string.cloud_code)) },
                        singleLine = true,
                        shape = shape,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                        modifier = field,
                    )
                }
                @Composable
                fun PasswordField(value: String, onChange: (String) -> Unit, label: Int, action: ImeAction) = OutlinedTextField(
                    value = value,
                    onValueChange = onChange,
                    label = { Text(stringResource(label)) },
                    singleLine = true,
                    shape = shape,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }, modifier = Modifier.focusRing(CircleShape)) {
                            Icon(
                                if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = stringResource(if (showPassword) R.string.hide_password else R.string.show_password),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = action),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = field,
                )
                if (mode == CloudMode.CHANGE) {
                    PasswordField(current, { current = it }, R.string.cloud_current_password, ImeAction.Next)
                }
                if (mode != CloudMode.FORGOT) {
                    val label = if (mode == CloudMode.SIGN_IN) R.string.password else R.string.cloud_new_password
                    PasswordField(password, { password = it }, label, ImeAction.Done)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = field) }
                Button(
                    onClick = { submit() },
                    enabled = !busy,
                    shape = shape,
                    modifier = field
                        .height(52.dp)
                        .focusRing(shape),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        Text(
                            stringResource(
                                when (mode) {
                                    CloudMode.SIGN_IN -> R.string.cloud_sign_in
                                    CloudMode.SIGN_UP -> R.string.cloud_sign_up
                                    CloudMode.FORGOT -> R.string.cloud_send_code
                                    CloudMode.CODE, CloudMode.CHANGE -> R.string.cloud_set_password
                                },
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                FlowRow(modifier = field, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode == CloudMode.SIGN_IN) {
                        TextButton(onClick = { show(CloudMode.SIGN_UP) }, modifier = Modifier.focusRing(ButtonShape)) {
                            Text(stringResource(R.string.cloud_sign_up))
                        }
                    }
                    if (mode == CloudMode.SIGN_IN || mode == CloudMode.CHANGE) {
                        TextButton(onClick = { show(CloudMode.FORGOT) }, modifier = Modifier.focusRing(ButtonShape)) {
                            Text(stringResource(R.string.cloud_forgot))
                        }
                    } else if (!changing) {
                        TextButton(onClick = { show(CloudMode.SIGN_IN) }, modifier = Modifier.focusRing(ButtonShape)) {
                            Text(stringResource(R.string.cloud_have_account))
                        }
                    }
                }
                if (mode == CloudMode.SIGN_UP) {
                    Text(
                        stringResource(R.string.cloud_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = field,
                    )
                }
            }
        }
    }
}

/** Offers the optional account where there's no playlist yet; its playlists open by themselves. */
@Composable
internal fun CloudIntroCard(onOpen: (signUp: Boolean) -> Unit, modifier: Modifier = Modifier) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppLogo(Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.cloud_account), style = MaterialTheme.typography.titleMedium)
            }
            val signedIn = cloudSignedIn
            Text(
                if (signedIn) Cloud.email.orEmpty() else stringResource(R.string.cloud_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!signedIn) CloudSignInButtons(onOpen)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudSignInButtons(onOpen: (signUp: Boolean) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onOpen(false) }, modifier = Modifier.focusRing(ButtonShape)) { Text(stringResource(R.string.cloud_sign_in)) }
        SoftButton(onClick = { onOpen(true) }, modifier = Modifier.focusRing(ButtonShape)) { Text(stringResource(R.string.cloud_sign_up)) }
    }
}

/** The Shasha account: who's signed in, syncing, signing out. In Settings (under its heading) and on its own page. */
@Composable
internal fun CloudSettings(onOpen: (signUp: Boolean) -> Unit, onCloudPage: (route: String) -> Unit) {
    val context = LocalContext.current
    // Not this screen's scope: signing out may close it halfway.
    val scope = remember { kotlinx.coroutines.MainScope() }
    var signingOut by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    val email = Cloud.email
    if (email == null || Cloud.status == CloudStatus.ENDED) {
        Text(
            if (email == null) stringResource(R.string.cloud_intro) else "$email · " + stringResource(R.string.cloud_ended),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CloudSignInButtons(onOpen)
        if (email == null) return
    } else {
        Text(email, style = MaterialTheme.typography.titleSmall)
        SoftButton(
            onClick = {
                scope.launch {
                    try {
                        Cloud.syncNow()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Toast.makeText(context, Cloud.friendly(context, e), Toast.LENGTH_LONG).show()
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().focusRing(ButtonShape),
        ) {
            Icon(
                when (Cloud.status) {
                    CloudStatus.SYNCING -> Icons.Filled.Sync
                    CloudStatus.OFFLINE -> Icons.Filled.CloudOff
                    else -> Icons.Filled.CloudDone
                },
                contentDescription = null,
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.cloud_sync_now))
        }
        Text(
            when {
                Cloud.status == CloudStatus.SYNCING -> stringResource(R.string.cloud_syncing)
                Cloud.status == CloudStatus.OFFLINE -> stringResource(R.string.cloud_offline)
                Cloud.lastSync > 0 -> stringResource(
                    R.string.cloud_synced,
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(Cloud.lastSync)),
                )
                else -> ""
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val canScan = remember { !context.isTelevision() && context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
        if (canScan) {
            SoftButton(onClick = { onCloudPage("cloudTv") }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cloud_tv))
            }
        }
        SoftButton(onClick = { onCloudPage("cloudPassword") }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
            Icon(Icons.Filled.Key, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.cloud_change_password))
        }
    }
    SoftButton(onClick = { signingOut = true }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.cloud_sign_out))
    }
    if (Cloud.status != CloudStatus.ENDED) {
        SoftButton(
            onClick = { deleting = true },
            danger = true,
            modifier = Modifier.fillMaxWidth().focusRing(ButtonShape),
        ) { Text(stringResource(R.string.cloud_delete)) }
    }

    if (signingOut) {
        fun signOut(removeData: Boolean) {
            signingOut = false
            scope.launch { Cloud.signOut(removeData) }
        }
        AlertDialog(
            onDismissRequest = { signingOut = false },
            title = { Text(stringResource(R.string.cloud_sign_out)) },
            text = { Text(stringResource(R.string.cloud_sign_out_body)) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { signOut(false) }, modifier = Modifier.focusRing(ButtonShape)) {
                        Text(stringResource(R.string.cloud_keep_here))
                    }
                    TextButton(
                        onClick = { signOut(true) },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.focusRing(ButtonShape),
                    ) { Text(stringResource(R.string.cloud_remove_here)) }
                    TextButton(onClick = { signingOut = false }, modifier = Modifier.focusRing(ButtonShape)) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            },
        )
    }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.cloud_delete),
            body = stringResource(R.string.cloud_delete_body),
            confirm = stringResource(R.string.cloud_delete),
            onConfirm = {
                scope.launch {
                    val message = try {
                        Cloud.deleteAccount()
                        context.getString(R.string.cloud_deleted)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Cloud.friendly(context, e)
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { deleting = false },
        )
    }
}
