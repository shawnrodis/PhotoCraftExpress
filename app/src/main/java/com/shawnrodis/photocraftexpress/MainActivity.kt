package com.shawnrodis.photocraftexpress

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.shawnrodis.photocraftexpress.ui.Accent
import com.shawnrodis.photocraftexpress.ui.AppBg
import com.shawnrodis.photocraftexpress.ui.BitmapBridge
import com.shawnrodis.photocraftexpress.ui.CollageScreen
import com.shawnrodis.photocraftexpress.ui.Diagnostics
import com.shawnrodis.photocraftexpress.ui.EditorScreen
import com.shawnrodis.photocraftexpress.ui.HomeScreen
import com.shawnrodis.photocraftexpress.ui.PhotoItem
import com.shawnrodis.photocraftexpress.ui.PhotoCraftExpressTheme
import com.shawnrodis.photocraftexpress.ui.PhotoRepository
import com.shawnrodis.photocraftexpress.ui.SamplePhoto
import com.shawnrodis.photocraftexpress.ui.Screenshots
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.shawnrodis.photocraftexpress.ui.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        Diagnostics.setForeground(true)
        Diagnostics.log(
            "lifecycle",
            "foreground, network=${Diagnostics.networkSummary(this)}"
        )
    }

    override fun onPause() {
        Diagnostics.setForeground(false)
        Diagnostics.log("lifecycle", "background")
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Diagnostics.log("lifecycle", "trim memory level=$level")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Diagnostics.error("lifecycle", "low memory")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Diagnostics first, so the crash handler is in place and the
        // startup line (version, device, Android version) is written
        // before anything else can fail.
        Diagnostics.init(this, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        // Rollback-watch ordering (v0.2.11 patch, like Toolbox):
        // promote a pending install and arm the first-launch crash
        // watch, then settle the watch for this opening —
        // synchronously, before the cold-start jitter and before
        // any network fetch. Previously promotion only happened
        // inside decide() after a successful fetch, so a build
        // that crash-looped before its first check (or offline)
        // was never watched. Both calls are prefs/package reads.
        UpdateChecker.promotePending(this, BuildConfig.VERSION_NAME)
        val firstLaunch = UpdateChecker.checkFirstLaunch(this)
        // The app chrome is dark at every API level, so keep the system-bar
        // icons light, and draw edge-to-edge: the root layout in AppRoot
        // applies the safe-drawing insets itself (see below).
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            PhotoCraftExpressTheme {
                // One inset gate for the whole app (field report, v0.1.0:
                // the editor's top bar rendered underneath the status bar
                // and camera cutout). The window is edge-to-edge, so every
                // screen lives inside this padded box: nothing interactive
                // can render under the status bar, the display cutout or
                // the gesture/navigation bar, on Home, in the Editor, or on
                // the loading screen. The box paints AppBg full-bleed so
                // the strips behind the system bars match the app chrome.
                // (The export ModalBottomSheet is a separate window and
                // handles its own navigation-bar padding.)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(AppBg)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    AppRoot(firstLaunch)
                }
            }
        }
    }
}

private fun mediaPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasMediaPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, mediaPermission()) == PackageManager.PERMISSION_GRANTED

// v0.2.7: GPS EXIF is redacted from content:// reads on API 29+ unless
// the app holds ACCESS_MEDIA_LOCATION (a dangerous permission, so it
// needs a runtime request like the media permission).
private fun locationPermission(): String? =
    if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACCESS_MEDIA_LOCATION else null

private fun hasLocationPermission(context: Context): Boolean =
    locationPermission()?.let {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    } ?: true

@Composable
private fun AppRoot(firstLaunch: UpdateChecker.FirstLaunchAction) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("photocraft_express", Context.MODE_PRIVATE) }

    // In-app updates: fleet auto-update (below) plus a manual check
    // and Reinstall / patch from the About dialog, which bypass the
    // auto deferrals. The check compares version and APK asset
    // fingerprint, so a same-version patched build is offered too.
    var editingUri by remember { mutableStateOf<Uri?>(null) }
    var collageUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var updateInfo by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    var updateIsPatch by remember { mutableStateOf(false) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    // Visible updating banner (2026-12-24 patch): auto-update used to
    // download silently, so the system installer seemed to appear from
    // nowhere. This non-blocking banner shows on every screen while an
    // update downloads / waits / is ready.
    var updatingBanner by remember { mutableStateOf<String?>(null) }
    // Fleet auto-update: check on opening (after cold-start jitter)
    // and periodically while open, backoff+jitter on failure. An
    // available update/patch downloads, verifies, and goes straight
    // to the system installer with no in-app press — Android's own
    // install confirmation is the one prompt no sideloaded app can
    // skip. No staged-rollout wait and no deferral: the
    // download/verify run as soon as a build is detected, even
    // while editing or in fullscreen — silent, no
    // focus steal. Only presenting the installer waits out
    // fullscreen (and 24 h after an auto-presentation).
    // Manual check (About) bypasses all deferrals.
    var changelog by remember {
        mutableStateOf(UpdateChecker.pendingChangelog(context, BuildConfig.VERSION_NAME))
    }
    // Warm-resume recheck signal: ON_RESUME more than ~1 h after
    // the last check attempt wakes the periodic/backoff wait
    // below. Only once a check has been attempted this process —
    // the cold-start check is already coming, and a stale signal
    // buffered from the first resume must not double it.
    val resumeRecheck = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    var checkAttempted by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val activity = context as? ComponentActivity
        val observer = object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                if (checkAttempted && UpdateChecker.shouldRecheckOnResume(
                        System.currentTimeMillis(),
                        UpdateChecker.lastCheckAt(context)
                    )
                ) {
                    resumeRecheck.tryEmit(Unit)
                }
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        // First-launch crash watch, armed and settled in onCreate
        // before jitter/network: a new build that crash-loops
        // rolls back automatically (same-version patch only —
        // Android refuses downgrades); a healthy launch clears it
        // and the retained update APKs with it.
        when (firstLaunch) {
            UpdateChecker.FirstLaunchAction.ROLLBACK -> {
                if (UpdateChecker.canRollback(context) &&
                    context.packageManager.canRequestPackageInstalls()
                ) {
                    UpdateChecker.recordStatus(
                        context,
                        "this build kept crashing on launch; rolling back to the previous build"
                    )
                    UpdateChecker.installRollback(context)
                } else {
                    UpdateChecker.recordStatus(
                        context,
                        "this build kept crashing on launch; Android will not install the previous build over it, so it cannot roll back automatically (see About > Diagnostics)"
                    )
                }
            }
            UpdateChecker.FirstLaunchAction.WATCHING -> {
                val watchFp = UpdateChecker.firstLaunchWatchFingerprint(context)
                launch {
                    delay(15_000L)
                    if (UpdateChecker.firstLaunchWatchFingerprint(context) == watchFp) {
                        UpdateChecker.clearFirstLaunch(context)
                        // Healthy install: the verified download
                        // and the rollback stash have no job left.
                        withContext(Dispatchers.IO) {
                            UpdateChecker.cleanupRetainedApks(
                                context, BuildConfig.VERSION_NAME,
                                healthyConfirmed = true
                            )
                        }
                    }
                }
            }
            UpdateChecker.FirstLaunchAction.NONE -> {
                // No watch: still sweep provably-useless retained
                // APKs (older downloads, a stash Android could
                // never install). A usable stash stays for the
                // manual rollback in About.
                launch(Dispatchers.IO) {
                    UpdateChecker.cleanupRetainedApks(
                        context, BuildConfig.VERSION_NAME,
                        healthyConfirmed = false
                    )
                }
            }
        }
        val seed = UpdateChecker.deviceSeed(context)
        delay(UpdateChecker.initialDelayMs(seed))
        // Periodic/backoff waits end early on a warm-resume
        // recheck signal (see above).
        suspend fun waitForNextCheck(ms: Long) {
            withTimeoutOrNull(ms) { resumeRecheck.first() }
        }
        var failures = 0
        while (true) {
            checkAttempted = true
            val latest = UpdateChecker.fetchLatest(context)
            if (latest == null) {
                failures++
                UpdateChecker.recordStatus(
                    context, "check failed; retrying with backoff (attempt $failures)"
                )
                waitForNextCheck(UpdateChecker.backoffDelayMs(failures, seed))
                continue
            }
            failures = 0
            when (UpdateChecker.decide(context, BuildConfig.VERSION_NAME, latest, manual = false)) {
                UpdateChecker.Decision.AVAILABLE,
                UpdateChecker.Decision.PATCH_AVAILABLE -> {
                    val (lastFp, lastAt) = UpdateChecker.lastAutoPresented(context)
                    // Presentation gate only: fullscreen, or the
                    // app not being in front (e.g. a fullscreen
                    // game in another app) defer the installer
                    // prompt — never the download, and no
                    // schedule/editing wait.
                    fun presentationAction(): UpdateChecker.AutoAction {
                        val activity = context as? ComponentActivity
                        val fullscreen = Build.VERSION.SDK_INT >= 30 &&
                            activity?.window?.decorView?.rootWindowInsets
                                ?.isVisible(android.view.WindowInsets.Type.statusBars()) == false
                        val resumed = activity?.lifecycle?.currentState?.isAtLeast(
                            androidx.lifecycle.Lifecycle.State.RESUMED
                        ) == true
                        return UpdateChecker.autoAction(
                            System.currentTimeMillis(),
                            busy = fullscreen || !resumed,
                            fingerprint = latest.fingerprint,
                            lastPresentedFingerprint = lastFp,
                            lastPresentedAtMs = lastAt
                        )
                    }
                    if (presentationAction() ==
                        UpdateChecker.AutoAction.DEFER_COOLDOWN
                    ) {
                        UpdateChecker.recordStatus(
                            context, "${latest.versionName} was already presented; will offer again tomorrow (manual check bypasses)"
                        )
                        waitForNextCheck(UpdateChecker.periodicDelayMs(seed))
                    } else {
                        // Download and verify right away, even while
                        // editing/fullscreen: silent, no focus steal.
                        UpdateChecker.recordStatus(
                            context, "downloading ${latest.versionName} automatically"
                        )
                        updatingBanner =
                            UpdateChecker.updatingBannerText(latest.versionName, "downloading")
                        var downloadError: String? = null
                        val file = UpdateChecker.downloadApk(context, latest) {
                            downloadError = it
                        }
                        if (file == null) {
                            failures++
                            updatingBanner = null
                            Toast.makeText(context, "Update download failed; will retry.", Toast.LENGTH_LONG).show()
                            UpdateChecker.recordStatus(
                                context,
                                "download failed (${downloadError ?: "unknown"}); will retry"
                            )
                            waitForNextCheck(UpdateChecker.backoffDelayMs(failures, seed))
                        } else {
                            withContext(Dispatchers.IO) {
                                UpdateChecker.stashCurrentApk(
                                    context, BuildConfig.VERSION_NAME
                                )
                            }
                            // Verified build in hand; only the
                            // installer prompt waits for a safe
                            // moment.
                            var waitAction = presentationAction()
                            var lastWaitAction: UpdateChecker.AutoAction? = null
                            while (waitAction != UpdateChecker.AutoAction.PRESENT) {
                                if (waitAction != lastWaitAction) {
                                    lastWaitAction = waitAction
                                    updatingBanner =
                                        UpdateChecker.updatingBannerText(latest.versionName, "waiting")
                                    UpdateChecker.recordStatus(
                                        context,
                                        "${latest.versionName} downloaded; waiting for fullscreen to end to present the installer"
                                    )
                                }
                                delay(30_000L)
                                waitAction = presentationAction()
                            }
                            UpdateChecker.recordPendingInstall(context, latest.fingerprint)
                            UpdateChecker.recordPendingChangelog(context, latest)
                            if (UpdateChecker.installApk(context, file)) {
                                // Cooldown starts only once the
                                // installer really presented: a
                                // permission-blocked attempt must
                                // not silence this build for a day.
                                UpdateChecker.recordAutoPresented(context, latest.fingerprint)
                                updatingBanner =
                                    UpdateChecker.updatingBannerText(latest.versionName, "ready")
                                UpdateChecker.recordStatus(
                                    context,
                                    "${latest.versionName} ready — confirm in the system installer"
                                )
                            } else {
                                UpdateChecker.clearPendingInstall(context)
                                UpdateChecker.clearChangelog(context)
                                updatingBanner =
                                    UpdateChecker.updatingBannerText(latest.versionName, "permission")
                                UpdateChecker.recordStatus(
                                    context,
                                    "${latest.versionName} downloaded; allow installing unknown apps to finish"
                                )
                                updateIsPatch =
                                    !UpdateChecker.isNewer(latest.tag, BuildConfig.VERSION_NAME)
                                updateInfo = latest
                            }
                            waitForNextCheck(UpdateChecker.periodicDelayMs(seed))
                        }
                    }
                }
                UpdateChecker.Decision.DISMISSED -> {
                    UpdateChecker.recordStatus(context, "up to date (${latest.versionName} dismissed)")
                    waitForNextCheck(UpdateChecker.periodicDelayMs(seed))
                }
                UpdateChecker.Decision.OLDER -> {
                    UpdateChecker.recordStatus(
                        context, "latest release ${latest.versionName} is older; not downgrading"
                    )
                    waitForNextCheck(UpdateChecker.periodicDelayMs(seed))
                }
                UpdateChecker.Decision.BLOCKED_DOWNGRADE -> {
                    // Universal asset over this arm64 split install:
                    // Android would refuse it as a downgrade, so it
                    // is never downloaded or presented — no loop.
                    // The next release (or the split asset
                    // reappearing) is offered normally.
                    UpdateChecker.recordStatus(
                        context, "latest release ${latest.versionName} has no arm64 build; the universal build cannot install over this one, waiting for the next release"
                    )
                    waitForNextCheck(UpdateChecker.periodicDelayMs(seed))
                }
                UpdateChecker.Decision.UP_TO_DATE -> {
                    UpdateChecker.recordStatus(context, "up to date (${BuildConfig.VERSION_NAME})")
                    waitForNextCheck(UpdateChecker.periodicDelayMs(seed))
                }
            }
        }
    }

    // Reinstall / patch: install the latest release over this copy,
    // even when it is the same version. Refuses an older release.
    fun reinstallPatch() {
        scope.launch {
            val latest = UpdateChecker.fetchLatest(context)
            when {
                latest == null -> Toast.makeText(
                    context, "Couldn't check for the latest release.", Toast.LENGTH_SHORT
                ).show()
                UpdateChecker.isDowngradeAsset(
                    BuildConfig.VERSION_NAME,
                    UpdateChecker.currentVersionCode(context),
                    latest.versionName, latest.assetName
                ) -> Toast.makeText(
                    context,
                    "The latest release has no arm64 build, and the universal build can't install over this one.",
                    Toast.LENGTH_LONG
                ).show()
                UpdateChecker.isNewer(BuildConfig.VERSION_NAME, latest.tag) ->
                    Toast.makeText(
                        context,
                        "Latest release ${latest.versionName} is older than this copy — not downgrading.",
                        Toast.LENGTH_LONG
                    ).show()
                else -> { updateIsPatch = false; updateInfo = latest }
            }
        }
    }

    // Capture all sections: walks Screenshots.TOUR (home, the
    // editor once per tool tab, collage) showing the built-in
    // sample photo instead of the real library, saving each stop
    // to Downloads under a stable name. The tour only overrides
    // what is on screen — the photo/collage underneath is left
    // exactly as it was and comes back when the tour ends.
    var tourStep by remember { mutableStateOf<Int?>(null) }
    var tourSaved by remember { mutableStateOf(0) }
    var tourPrepared by remember { mutableStateOf<BitmapBridge.PreparedEditor?>(null) }
    var tourPhotos by remember { mutableStateOf<List<PhotoItem>>(emptyList()) }
    var tourThumbs by remember {
        mutableStateOf<Map<Uri, android.graphics.Bitmap>>(emptyMap())
    }
    var tourCollage by remember {
        mutableStateOf<List<android.graphics.Bitmap>>(emptyList())
    }

    fun captureAllSections() {
        if (tourStep != null) return
        scope.launch {
            val data = withContext(Dispatchers.Default) {
                val demoPhotos = (0 until 12).map { i ->
                    PhotoItem(
                        i.toLong(),
                        Uri.parse("photocraft-sample://photo/$i"),
                        "Sample ${i + 1}.jpg"
                    )
                }
                ScreenshotTourData(
                    prepared = BitmapBridge.prepareEditorOpen(SamplePhoto.paint()),
                    photos = demoPhotos,
                    thumbs = demoPhotos.mapIndexed { i, item ->
                        item.uri to BitmapBridge.toBitmap(
                            SamplePhoto.paint(480, 480, variant = i)
                        )
                    }.toMap(),
                    collage = (0 until 4).map { i ->
                        BitmapBridge.toBitmap(
                            SamplePhoto.paint(720, 540, variant = i + 1)
                        )
                    }
                )
            }
            val prepared = data.prepared
            val demoPhotos = data.photos
            val thumbs = data.thumbs
            val collage = data.collage
            tourPrepared = prepared
            tourPhotos = demoPhotos
            tourThumbs = thumbs
            tourCollage = collage
            Diagnostics.log("screenshot", "capture-all started")
            tourSaved = 0
            tourStep = 0
        }
    }

    LaunchedEffect(tourStep) {
        val step = tourStep ?: return@LaunchedEffect
        val plan = Screenshots.TOUR[step]
        val activity = context as? android.app.Activity
        val ok = activity != null &&
            Screenshots.captureScreen(activity, plan.fileName, plan.settleMs)
        if (ok) tourSaved++
        Diagnostics.log(
            "screenshot",
            "capture-all ${plan.section} ${if (ok) "saved" else "failed"}"
        )
        if (step + 1 < Screenshots.TOUR.size) {
            tourStep = step + 1
        } else {
            tourStep = null
            Toast.makeText(
                context,
                "Saved $tourSaved of ${Screenshots.TOUR.size} screenshots to Downloads.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun manualUpdateCheck() {
        Diagnostics.log("update", "manual check requested")
        scope.launch {
            val latest = UpdateChecker.fetchLatest(context)
            when {
                latest == null -> Toast.makeText(
                    context, "Couldn't check for updates.", Toast.LENGTH_SHORT
                ).show()
                else -> when (UpdateChecker.decide(context, BuildConfig.VERSION_NAME, latest, manual = true)) {
                    UpdateChecker.Decision.AVAILABLE -> { updateIsPatch = false; updateInfo = latest }
                    UpdateChecker.Decision.PATCH_AVAILABLE -> { updateIsPatch = true; updateInfo = latest }
                    UpdateChecker.Decision.OLDER -> Toast.makeText(
                        context,
                        "Latest release ${latest.versionName} is older than this copy — not downgrading.",
                        Toast.LENGTH_LONG
                    ).show()
                    UpdateChecker.Decision.BLOCKED_DOWNGRADE -> Toast.makeText(
                        context,
                        "The latest release has no arm64 build, and the universal build can't install over this one.",
                        Toast.LENGTH_LONG
                    ).show()
                    else -> Toast.makeText(
                        context, "You're up to date.", Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    var permissionGranted by remember { mutableStateOf(hasMediaPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        Diagnostics.log("permission", "media permission granted=$granted")
        permissionGranted = granted
    }
    LaunchedEffect(Unit) {
        if (!permissionGranted) permissionLauncher.launch(mediaPermission())
    }

    // v0.2.7: ask for the location permission once at startup, same
    // pattern as the media permission. The result is intentionally not
    // stored in state: exports check it at read time, and a denial
    // simply means GPS is left out of the export (everything else
    // still copies). A denial re-asks on the next cold start unless
    // the user chose "don't ask again", which the system then honors.
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        // No state: read at export time. Result logged only.
        Diagnostics.log("permission", "media-location permission granted=$granted")
    }
    LaunchedEffect(Unit) {
        val loc = locationPermission()
        if (loc != null && !hasLocationPermission(context)) locationPermissionLauncher.launch(loc)
    }

    var photos by remember { mutableStateOf<List<PhotoItem>>(emptyList()) }
    LaunchedEffect(permissionGranted) {
        if (permissionGranted) {
            photos = withContext(Dispatchers.IO) { PhotoRepository.queryPhotos(context) }
        }
    }

    var lastPhotoUri by remember {
        mutableStateOf(prefs.getString("last_photo_uri", null)?.let { Uri.parse(it) })
    }

    var editorSource by remember { mutableStateOf<BitmapBridge.PreparedEditor?>(null) }

    fun openPhoto(uri: Uri) {
        Diagnostics.log("image", "open requested")
        try {
            context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // MediaStore URIs don't need (or allow) a persisted grant; the
            // media permission covers them.
        }
        prefs.edit().putString("last_photo_uri", uri.toString()).apply()
        lastPhotoUri = uri
        editorSource = null
        editingUri = uri
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) openPhoto(uri) }

    val collagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(9)
    ) { uris -> if (uris.isNotEmpty()) { Diagnostics.log("image", "collage open ${uris.size} photos"); collageUris = uris } }

    LaunchedEffect(editingUri) {
        val uri = editingUri ?: return@LaunchedEffect
        // Load and prepare (source bitmap + preview/thumbnail
        // downscales) off the main thread; the loading screen
        // covers this, and first editor composition does no
        // full-size bitmap work.
        val startedAt = System.currentTimeMillis()
        val loaded = withContext(Dispatchers.IO) {
            BitmapBridge.loadImage(context, uri, maxLongEdge = 1600, logLabel = "open")
        }
        editorSource = loaded?.let {
            withContext(Dispatchers.Default) { BitmapBridge.prepareEditorOpen(it) }
        }
        if (editorSource != null) {
            Diagnostics.log(
                "image",
                "editor ready in ${System.currentTimeMillis() - startedAt}ms"
            )
        } else {
            Diagnostics.error(
                "image",
                "editor open failed after ${System.currentTimeMillis() - startedAt}ms"
            )
        }
    }

    when {
        collageUris.isNotEmpty() -> {
            CollageScreen(
                uris = collageUris,
                onBack = { collageUris = emptyList() }
            )
        }

        editingUri != null && editorSource != null -> {
            val uri = editingUri!!
            EditorScreen(
                prepared = editorSource!!,
                sourceUri = uri,
                onBack = { editingUri = null },
                onCheckForUpdates = { manualUpdateCheck() },
                onReinstall = { reinstallPatch() },
                onCaptureAll = { captureAllSections() }
            )
        }

        editingUri != null -> {
            Box(
                modifier = Modifier.fillMaxSize().background(AppBg),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(12.dp))
                    Text("Loading photo…", color = Color(0xFFBDBDBD))
                }
            }
        }

        else -> HomeScreen(
            photos = photos,
            permissionGranted = permissionGranted,
            lastPhotoUri = lastPhotoUri,
            onRequestPermission = { permissionLauncher.launch(mediaPermission()) },
            onPickPhoto = {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onPickCollage = {
                collagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onOpenPhoto = { openPhoto(it) },
            onCheckForUpdates = { manualUpdateCheck() },
            onReinstall = { reinstallPatch() },
            onCaptureAll = { captureAllSections() }
        )
    }

    // Capture-all overlay: drawn over the real screen, which
    // stays composed underneath so an edit in progress (history,
    // tool, panel state) survives the tour untouched. Every tour
    // surface paints the full window opaque, so captures show the
    // tour only.
    if (tourStep != null) {
        Box(
            modifier = Modifier.fillMaxSize().background(AppBg)
        ) {
            val step = Screenshots.TOUR[tourStep!!]
            when {
                step.section == "home" -> HomeScreen(
                    photos = tourPhotos,
                    permissionGranted = true,
                    lastPhotoUri = tourPhotos.firstOrNull()?.uri,
                    onRequestPermission = {},
                    onPickPhoto = {},
                    onPickCollage = {},
                    onOpenPhoto = {},
                    demoThumbnails = tourThumbs
                )
                step.tool != null -> {
                    // Fresh editor per stop so the tool really is
                    // the one the stop names.
                    key(step.section) {
                        EditorScreen(
                            prepared = tourPrepared!!,
                            sourceUri = Uri.parse("photocraft-sample://photo/0"),
                            onBack = {},
                            initialTool = step.tool!!
                        )
                    }
                }
                else -> CollageScreen(
                    uris = emptyList(),
                    onBack = {},
                    demoBitmaps = tourCollage
                )
            }
        }
    }

    // Visible updating banner on every screen (home/editor/collage).
    val banner = updatingBanner
    if (banner != null && tourStep == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(
                modifier = Modifier.padding(top = 8.dp, start = 16.dp, end = 16.dp)
                    .background(Accent, RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) { Text(banner, color = Color.White) }
        }
    }

    // Dismissible changelog note, shown once after an update lands.
    val notes = changelog
    if (notes != null && tourStep == null) {
        AlertDialog(
            onDismissRequest = {
                UpdateChecker.clearChangelog(context)
                changelog = null
            },
            title = { Text("Updated to ${notes.version}") },
            text = {
                Text(
                    notes.notes.ifBlank { "PhotoCraft Express was updated." }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    UpdateChecker.clearChangelog(context)
                    changelog = null
                }) { Text("OK") }
            }
        )
    }

    // Update dialog (manual check / reinstall, or auto-download
    // blocked on the unknown-apps permission).
    val info = updateInfo
    if (info != null && tourStep == null) {
        AlertDialog(
            onDismissRequest = {
                if (!downloadingUpdate) {
                    UpdateChecker.recordDismissed(context, info.fingerprint)
                    updateInfo = null
                }
            },
            title = {
                Text(
                    when {
                        UpdateChecker.isNewer(info.tag, BuildConfig.VERSION_NAME) ->
                            "Update available: ${info.versionName}"
                        updateIsPatch -> "Patch available: ${info.versionName}"
                        else -> "Reinstall / patch: ${info.versionName}"
                    }
                )
            },
            text = {
                Text(
                    when {
                        updateIsPatch ->
                            "A patched build of ${info.versionName} is available — same version, newer build." +
                                if (info.notes.isNotBlank()) "\n\n${info.notes}" else ""
                        info.notes.isNotBlank() -> info.notes
                        else -> "A newer version of PhotoCraft Express is available."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !downloadingUpdate,
                    onClick = {
                        val apkUrl = info.apkUrl
                        if (apkUrl == null) {
                            Toast.makeText(
                                context,
                                "This release has no APK attached.",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@TextButton
                        }
                        downloadingUpdate = true
                        updatingBanner = UpdateChecker.updatingBannerText(info.versionName, "downloading")
                        scope.launch {
                            var downloadError: String? = null
                            val file = UpdateChecker.downloadApk(context, info) { downloadError = it }
                            downloadingUpdate = false
                            updatingBanner = null
                            if (file == null) {
                                Toast.makeText(
                                    context, downloadError ?: "Download failed.", Toast.LENGTH_LONG
                                ).show()
                            } else {
                                // Verified download about to go to the
                                // system installer: record it as pending,
                                // witnessed by the package's
                                // lastUpdateTime. It only becomes the
                                // installed baseline on a later launch
                                // if the package actually changed — a
                                // cancelled installer prompt must not
                                // baseline the patch away.
                                withContext(Dispatchers.IO) {
                                    UpdateChecker.stashCurrentApk(
                                        context, BuildConfig.VERSION_NAME
                                    )
                                }
                                UpdateChecker.recordPendingInstall(context, info.fingerprint)
                                UpdateChecker.recordPendingChangelog(context, info)
                                if (!UpdateChecker.installApk(context, file)) {
                                    UpdateChecker.clearPendingInstall(context)
                                    UpdateChecker.clearChangelog(context)
                                    Toast.makeText(
                                        context,
                                        "Allow installing unknown apps, then tap Download again.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                            updateInfo = null
                        }
                    }
                ) { Text(if (downloadingUpdate) "Downloading…" else "Download") }
            },
            dismissButton = {
                TextButton(
                    enabled = !downloadingUpdate,
                    onClick = {
                        // Dismissal is per asset: silent checks stay
                        // quiet for this exact asset; a newer version
                        // or re-patched asset asks again, and a manual
                        // check always shows it.
                        UpdateChecker.recordDismissed(context, info.fingerprint)
                        updateInfo = null
                    }
                ) { Text("Later") }
            }
        )
    }
}

/** Everything the capture-all tour paints before it starts. */
private class ScreenshotTourData(
    val prepared: BitmapBridge.PreparedEditor,
    val photos: List<PhotoItem>,
    val thumbs: Map<Uri, android.graphics.Bitmap>,
    val collage: List<android.graphics.Bitmap>
)
