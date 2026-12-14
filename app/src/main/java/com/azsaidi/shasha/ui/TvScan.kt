@file:Suppress("DEPRECATION")

package com.azsaidi.shasha.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Camera
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.azsaidi.shasha.R
import com.azsaidi.shasha.data.Cloud
import com.azsaidi.shasha.data.TvSignIn
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Signs a TV in to this phone's account by scanning the code on it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvScanScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var refused by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<TvSignIn.Tv?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    // The same code isn't tried again and again while the camera still sees it.
    var tried by remember { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        refused = !it
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    // (It may have been allowed in the phone's settings meanwhile.)
    LifecycleResumeEffect(Unit) {
        allowed = granted()
        onPauseOrDispose {}
    }

    fun run(action: suspend () -> Unit) {
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = Cloud.friendly(context, e)
            } finally {
                busy = false
            }
        }
    }

    fun seen(code: String) {
        if (busy || found != null || code == tried) return
        tried = code
        val address = TvSignIn.address(code)
        if (address == null) message = context.getString(R.string.cloud_tv_wrong) else run { found = TvSignIn.find(address) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.cloud_tv)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(if (allowed) R.string.cloud_tv_body else R.string.cloud_tv_camera),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (allowed) {
                val upright = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
                val onCode by rememberUpdatedState(::seen)
                Box(contentAlignment = Alignment.Center) {
                    AndroidView(
                        factory = { QrCamera(it) { code -> onCode(code) } },
                        modifier = Modifier
                            .widthIn(max = 420.dp)
                            .fillMaxWidth()
                            .aspectRatio(if (upright) 3f / 4 else 4f / 3),
                    )
                    if (busy) CircularProgressIndicator()
                }
            } else {
                Button(
                    onClick = {
                        // Once refused, Android may not ask again: only its settings help then.
                        if (refused) {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        } else {
                            ask.launch(Manifest.permission.CAMERA)
                        }
                    },
                ) { Text(stringResource(R.string.cloud_tv_allow)) }
            }
            message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                SoftButton(
                    onClick = {
                        message = null
                        tried = null
                    },
                ) { Text(stringResource(R.string.try_again)) }
            }
        }
    }

    found?.let { tv ->
        ConfirmDialog(
            title = stringResource(R.string.cloud_tv_confirm, tv.name),
            body = stringResource(R.string.cloud_tv_confirm_body),
            confirm = stringResource(R.string.cloud_sign_in),
            onConfirm = {
                run {
                    Cloud.signInTv(tv)
                    Toast.makeText(context, context.getString(R.string.cloud_tv_done, tv.name), Toast.LENGTH_LONG).show()
                    onBack()
                }
            },
            onDismiss = { found = null },
        )
    }
}

/** The camera's picture. [onCode] gets the text of every QR code it sees, on the main thread. */
@SuppressLint("ViewConstructor")
private class QrCamera(context: Context, private val onCode: (String) -> Unit) : SurfaceView(context), SurfaceHolder.Callback {
    private var thread: HandlerThread? = null
    private var camera: Camera? = null
    private val reader = QRCodeReader()

    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // Opening the camera and reading its pictures both take a moment: not on the main thread.
        val thread = HandlerThread("qr-camera").also { it.start() }
        this.thread = thread
        val rotation = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
        Handler(thread.looper).post {
            try {
                open(holder, rotation)
            } catch (e: Exception) {
                Log.w("Shasha", "camera: ${e.message}")
            }
        }
    }

    private fun open(holder: SurfaceHolder, rotation: Int) {
        val info = Camera.CameraInfo()
        val id = (0 until Camera.getNumberOfCameras()).firstOrNull {
            Camera.getCameraInfo(it, info)
            info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
        } ?: 0
        Camera.getCameraInfo(id, info)
        val camera = Camera.open(id)
        this.camera = camera
        val turned = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        camera.setDisplayOrientation(
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) (info.orientation - turned + 360) % 360
            else (720 - info.orientation - turned) % 360,
        )
        val settings = camera.parameters
        // The view is 4:3.
        val size = settings.supportedPreviewSizes
            .filter { abs(it.width * 3 - it.height * 4) < 16 && it.width <= 1600 }
            .maxByOrNull { it.width } ?: settings.previewSize
        settings.setPreviewSize(size.width, size.height)
        settings.supportedFocusModes.orEmpty().let { modes ->
            listOf(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE, Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)
                .firstOrNull { it in modes }?.let { settings.focusMode = it }
        }
        camera.parameters = settings
        camera.setPreviewDisplay(holder)
        camera.addCallbackBuffer(ByteArray(size.width * size.height * 3 / 2))
        camera.setPreviewCallbackWithBuffer { picture, source ->
            read(picture, size.width, size.height)?.let { code -> post { onCode(code) } }
            source.addCallbackBuffer(picture)
        }
        camera.startPreview()
    }

    private fun read(picture: ByteArray, width: Int, height: Int): String? = try {
        val light = PlanarYUVLuminanceSource(picture, width, height, 0, 0, width, height, false)
        reader.decode(BinaryBitmap(HybridBinarizer(light))).text
    } catch (e: ReaderException) {
        null
    } finally {
        reader.reset()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val thread = thread ?: return
        this.thread = null
        Handler(thread.looper).post {
            camera?.setPreviewCallbackWithBuffer(null)
            camera?.stopPreview()
            camera?.release()
            camera = null
        }
        thread.quitSafely()
        // The surface must not be used after this.
        thread.join(2_000)
    }
}
