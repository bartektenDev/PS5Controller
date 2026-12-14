package com.ps5controller.android

import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.ps5controller.protocol.Autoloader
import com.ps5controller.protocol.FanController
import com.ps5controller.protocol.FtpBrowser
import kotlinx.coroutines.CompletableDeferred
import java.io.File

enum class MainScreen { Menu, Scan, Uploader, Autoloader, Essentials, Controller, Ftp, Fan }

/** The app's root: background plus whichever screen is showing. */
@Composable
fun MainShell() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asking?.complete(it); asking = null }
    val link = remember {
        Link(scope, { wifiIPv4(context) }) {
            // Android 17 asks before the first socket; below that there is nothing to ask.
            if (Build.VERSION.SDK_INT < 37 ||
                context.checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED) true
            else (asking ?: CompletableDeferred<Boolean>().also { asking = it; launcher.launch(LOCAL_NETWORK_PERMISSION) }).await()   // one dialog for all callers
        }
    }
    val loader = remember { Autoloader(File(context.filesDir, "Autoload"), scope) }   // lives here so a run survives leaving the screen
    var ftp by remember { mutableStateOf<FtpBrowser?>(null) }   // made on first use; lives here so settings and the open folder are kept
    val fan = remember { FanController(scope) }   // lives here so a change finishes after the screen is left
    val adding = remember { mutableStateOf(false) }   // picked files still being read
    // Leaving the foreground removes the virtual controller on the PS5; coming back listens again.
    // Rotation does not stop the activity (configChanges), so it never disconnects.
    val lifecycle = (context as ComponentActivity).lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { loader.stop(); link.stop() } else if (event == Lifecycle.Event.ON_START) link.start()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var screen by remember { mutableStateOf(MainScreen.Menu) }
    BackHandler(screen != MainScreen.Menu) { screen = MainScreen.Menu }
    val haptic = LocalHapticFeedback.current
    val running by loader.isRunning.collectAsState()
    val view = LocalView.current
    val transferring = ftp?.transferName?.collectAsState()?.value != null
    DisposableEffect(running || transferring) {
        view.keepScreenOn = running || transferring   // don't let the phone sleep mid-run or mid-transfer
        onDispose { view.keepScreenOn = false }
    }
    val runsEnded by loader.runsEnded.collectAsState()
    LaunchedEffect(runsEnded) {
        if (runsEnded == 0) return@LaunchedEffect
        if (Autoloader.Step.Failed in loader.steps.value.values) haptic.performHapticFeedback(HapticFeedbackType.Reject)
        else if (loader.message.value?.startsWith("Done.") == true) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
    }

    Box(Modifier.fillMaxSize()) {
        Background(paused = screen != MainScreen.Menu)
        AnimatedContent(screen, label = "screen", transitionSpec = {
            if (targetState == MainScreen.Menu) fadeIn() togetherWith (slideOutHorizontally { it } + fadeOut())
            else (slideInHorizontally { it } + fadeIn()) togetherWith fadeOut()
        }) { current ->
            when (current) {
                MainScreen.Menu -> MainMenuScreen(link) { tile ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    when (tile) {
                        MenuTile.Scan -> screen = MainScreen.Scan
                        MenuTile.ElfUploader -> screen = MainScreen.Uploader
                        MenuTile.Autoloader -> screen = MainScreen.Autoloader
                        MenuTile.Essentials -> screen = MainScreen.Essentials
                        MenuTile.Remote -> screen = MainScreen.Controller
                        MenuTile.Ftp -> { if (ftp == null) ftp = ftpBrowser(context, scope); screen = MainScreen.Ftp }
                        MenuTile.Fan -> { if (ftp == null) ftp = ftpBrowser(context, scope); screen = MainScreen.Fan }   // for the FTP port and login
                    }
                }
                MainScreen.Scan -> ScanScreen(link) { screen = MainScreen.Menu }
                MainScreen.Uploader -> ELFUploaderScreen(link) { screen = MainScreen.Menu }
                MainScreen.Autoloader -> AutoloaderScreen(link, loader, scope, adding) { screen = MainScreen.Menu }
                MainScreen.Essentials -> EssentialsScreen(link) { screen = MainScreen.Menu }
                MainScreen.Controller -> ControllerScreen(link) { screen = MainScreen.Menu }
                MainScreen.Ftp -> FtpScreen(link, ftp!!, scope) { screen = MainScreen.Menu }
                MainScreen.Fan -> FanScreen(link, fan, ftp!!, scope, { screen = MainScreen.Scan }) { screen = MainScreen.Menu }
            }
        }
    }
}
