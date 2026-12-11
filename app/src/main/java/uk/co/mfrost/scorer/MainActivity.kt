package uk.co.mfrost.scorer

import android.accounts.Account
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import uk.co.mfrost.scorer.ui.AppViewModel
import uk.co.mfrost.scorer.ui.EditorScreen
import uk.co.mfrost.scorer.ui.LibraryScreen
import uk.co.mfrost.scorer.ui.theme.ScorerTheme

class MainActivity : ComponentActivity() {
    /** A MusicXML file handed to us via "Open with" or share, waiting to be imported. */
    private var incoming by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) incoming = fileFrom(intent)
        setContent {
            val vm: AppViewModel = viewModel()
            val dark = vm.themeMode.isDark()
            // Status and navigation bar icons follow the app's theme, not the system's.
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
                )
                onDispose {}
            }
            ScorerTheme(darkTheme = dark) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppRoot(incoming = incoming, onIncomingConsumed = { incoming = null }, vm = vm)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incoming = fileFrom(intent)
    }

    private fun fileFrom(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND ->
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        else -> null
    }
}

/**
 * Drive access is granted in two steps: the system account picker chooses a
 * Google account, then [uk.co.mfrost.scorer.sync.DriveSync.authorize] requests
 * drive.file consent for it (shown only if not already granted).
 */
@Composable
private fun AppRoot(incoming: Uri?, onIncomingConsumed: () -> Unit, vm: AppViewModel) {
    val scope = rememberCoroutineScope()
    var pendingAccount by remember { mutableStateOf<Account?>(null) }

    LaunchedEffect(incoming) {
        val uri = incoming ?: return@LaunchedEffect
        onIncomingConsumed()
        vm.import(uri)
    }

    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val account = pendingAccount
        pendingAccount = null
        when {
            account == null -> Unit
            result.resultCode != Activity.RESULT_OK -> vm.onDriveAuthorizationFailed(cancelled = true)
            vm.drive.finishAuthorization(account, result.data) -> vm.onDriveAuthorized()
            else -> vm.onDriveAuthorizationFailed()
        }
    }

    val accountPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val account = vm.drive.accountFromPickerResult(result.data)
        if (account == null) {
            vm.onDriveAuthorizationFailed(cancelled = true)
            return@rememberLauncherForActivityResult
        }
        pendingAccount = account
        scope.launch {
            val consent = try {
                vm.drive.authorize(account)
            } catch (e: Exception) {
                pendingAccount = null
                vm.onDriveAuthorizationFailed(e)
                return@launch
            }
            if (consent != null) {
                consentLauncher.launch(IntentSenderRequest.Builder(consent.intentSender).build())
            } else {
                pendingAccount = null
                vm.onDriveAuthorized()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(uri)
    }

    val editor = vm.editor
    if (editor == null) {
        LibraryScreen(
            vm = vm,
            onImport = { importLauncher.launch(arrayOf("*/*")) },
            onSignIn = { accountPickerLauncher.launch(vm.drive.accountPickerIntent()) },
        )
    } else {
        BackHandler { vm.close() }
        EditorScreen(vm = vm, editor = editor)
    }
}

/** The scrims [enableEdgeToEdge] uses by default for three-button navigation. */
private val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
