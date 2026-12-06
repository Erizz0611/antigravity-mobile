package com.erizz.antigravity;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Full-screen GeckoView host activity for Google Antigravity. */
public class MainActivity extends AppCompatActivity {

    private static final String HOME_URL = "https://antigravity.google.com/";
    private static final String PREFS_NAME = "antigravity_prefs";
    private static final String KEY_DESKTOP_MODE = "desktop_mode";

    private static final Set<String> IN_APP_EXACT_HOSTS = new HashSet<>(Arrays.asList(
            "antigravity.google.com",
            "antigravity.google",
            "accounts.google.com",
            "accounts.youtube.com",
            "myaccount.google.com",
            "gds.google.com",
            "oauth2.googleapis.com",
            "ssl.gstatic.com",
            "www.gstatic.com",
            "apis.google.com",
            "consent.google.com",
            "usercontent.google.com",
            "github.com",
            "login.microsoftonline.com",
            "login.live.com",
            "appleid.apple.com"
    ));

    private View rootContainer;
    private GeckoView geckoView;
    private GeckoView popupGeckoView;
    private View popupContainer;
    private TextView popupTitle;
    private LinearProgressIndicator progressBar;
    private View splashOverlay;
    private View errorOverlay;
    private TextView errorDetail;
    private ImageButton menuFab;

    private GeckoRuntime runtime;
    private GeckoSession mainSession;
    private GeckoSession popupSession;
    private final Deque<GeckoSession> popupStack = new ArrayDeque<>();

    private boolean canGoBack = false;
    private boolean popupCanGoBack = false;
    private boolean desktopMode = false;
    private boolean isForeground = false;
    private boolean needsRecoverOnResume = false;
    private String currentUrl = HOME_URL;
    private long lastBackPressMs = 0L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService uploadExecutor = Executors.newSingleThreadExecutor();
    private final UpdateManager updateManager = new UpdateManager();
    private UpdateManager.UpdateInfo availableUpdate;
    private UpdateManager.UpdateInfo pendingInstallUpdate;
    private boolean startupUpdatePromptShown = false;
    private boolean splashDismissed = false;

    private GeckoSession.PromptDelegate.FilePrompt pendingFilePrompt;
    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> pendingFileResult;
    private GeckoSession.PermissionDelegate.Callback pendingPermissionCallback;
    private GeckoResult<Intent> pendingActivityDelegateResult;

    private ActivityResultLauncher<Intent> filePickerLauncher;
    private ActivityResultLauncher<String[]> permissionLauncher;
    private ActivityResultLauncher<IntentSenderRequest> intentSenderLauncher;
    private ActivityResultLauncher<Intent> installPermissionLauncher;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureSystemBars();
        setContentView(R.layout.activity_main);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        desktopMode = prefs.getBoolean(KEY_DESKTOP_MODE, false);

        UpdateManager.cleanupOldApks(this);
        cleanupOldUploads();
        bindViews();
        applyWindowInsets();
        registerLaunchers();
        setupBackNavigation();
        setupDraggableMenuPill();

        runtime = AntigravityApp.getRuntime(this);
        runtime.setActivityDelegate(this::launchPendingIntentForResult);
        initMainSession();

        String initialUrl = extractLaunchUrl(getIntent());
        currentUrl = initialUrl;
        mainSession.loadUri(initialUrl);

        // Safety fallback in case onFirstContentfulPaint fires late on slow networks.
        mainHandler.postDelayed(this::hideSplash, 8000L);
        mainHandler.postDelayed(() -> checkUpdates(false), 3000L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isForeground = true;
        if (needsRecoverOnResume) {
            needsRecoverOnResume = false;
            recoverSession(false);
        } else if (mainSession != null && mainSession.isOpen()) {
            mainSession.setActive(true);
        }
        if (popupSession != null && popupSession.isOpen()) {
            popupSession.setActive(true);
        }
    }

    @Override
    protected void onPause() {
        isForeground = false;
        if (mainSession != null && mainSession.isOpen()) {
            mainSession.setActive(false);
        }
        if (popupSession != null && popupSession.isOpen()) {
            popupSession.setActive(false);
        }
        super.onPause();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (menuFab != null) {
            menuFab.setVisibility(View.VISIBLE);
        }
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null && mainSession != null) {
            String target = intent.getData().toString();
            currentUrl = target;
            mainSession.loadUri(target);
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (splashOverlay != null) {
            splashOverlay.animate().cancel();
        }
        if (runtime != null) {
            runtime.setActivityDelegate(null);
        }
        settlePendingRequests();
        closeAllPopups();
        if (mainSession != null) {
            geckoView.releaseSession();
            mainSession.close();
            mainSession = null;
        }
        downloadExecutor.shutdownNow();
        uploadExecutor.shutdownNow();
        updateManager.shutdown();
        super.onDestroy();
    }

    private void configureSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
    }

    private void bindViews() {
        rootContainer = findViewById(R.id.root_container);
        geckoView = findViewById(R.id.gecko_view);
        popupGeckoView = findViewById(R.id.popup_gecko_view);
        popupContainer = findViewById(R.id.popup_container);
        popupTitle = findViewById(R.id.popup_title);
        progressBar = findViewById(R.id.progress_bar);
        splashOverlay = findViewById(R.id.splash_overlay);
        errorOverlay = findViewById(R.id.error_overlay);
        errorDetail = findViewById(R.id.error_detail);
        menuFab = findViewById(R.id.menu_fab);

        ImageButton popupCloseBtn = findViewById(R.id.popup_close_btn);
        popupCloseBtn.setOnClickListener(v -> closePopupSession());

        MaterialButton retryBtn = findViewById(R.id.retry_btn);
        retryBtn.setOnClickListener(v -> {
            errorOverlay.setVisibility(View.GONE);
            if (mainSession != null) {
                mainSession.loadUri(currentUrl != null ? currentUrl : HOME_URL);
            }
        });
    }

    private void applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.ime()
                            | WindowInsetsCompat.Type.displayCutout()
            );
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        rootContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> clampMenuFabY());
    }

    private void registerLaunchers() {
        filePickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    GeckoSession.PromptDelegate.FilePrompt prompt = pendingFilePrompt;
                    GeckoResult<GeckoSession.PromptDelegate.PromptResponse> deferred = pendingFileResult;
                    pendingFilePrompt = null;
                    pendingFileResult = null;

                    if (prompt == null || deferred == null) {
                        return;
                    }

                    if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
                        deferred.complete(prompt.dismiss());
                        return;
                    }

                    Intent data = result.getData();
                    List<Uri> uris = new ArrayList<>();
                    ClipData clipData = data.getClipData();
                    if (clipData != null && clipData.getItemCount() > 0) {
                        for (int i = 0; i < clipData.getItemCount(); i++) {
                            Uri uri = clipData.getItemAt(i).getUri();
                            if (uri != null) {
                                uris.add(uri);
                            }
                        }
                    } else if (data.getData() != null) {
                        uris.add(data.getData());
                    }

                    if (uris.isEmpty()) {
                        deferred.complete(prompt.dismiss());
                        return;
                    }

                    uploadExecutor.execute(() -> {
                        List<Uri> fileUris = new ArrayList<>();
                        for (Uri uri : uris) {
                            Uri resolved = copyUploadUriToCache(uri);
                            if (resolved != null) {
                                fileUris.add(resolved);
                            }
                        }
                        mainHandler.post(() -> {
                            if (isUiUnavailable()) {
                                deferred.complete(prompt.dismiss());
                                return;
                            }
                            if (fileUris.isEmpty()) {
                                Toast.makeText(
                                        MainActivity.this,
                                        R.string.file_picker_failed,
                                        Toast.LENGTH_SHORT).show();
                                deferred.complete(prompt.dismiss());
                            } else if (prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.SINGLE) {
                                deferred.complete(prompt.confirm(MainActivity.this, fileUris.get(0)));
                            } else {
                                deferred.complete(prompt.confirm(
                                        MainActivity.this, fileUris.toArray(new Uri[0])));
                            }
                        });
                    });
                }
        );

        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                grantResults -> {
                    GeckoSession.PermissionDelegate.Callback callback = pendingPermissionCallback;
                    pendingPermissionCallback = null;
                    if (callback == null) {
                        return;
                    }
                    boolean allGranted = !grantResults.isEmpty();
                    for (Boolean granted : grantResults.values()) {
                        if (granted == null || !granted) {
                            allGranted = false;
                            break;
                        }
                    }
                    if (allGranted) {
                        callback.grant();
                    } else {
                        callback.reject();
                    }
                }
        );

        intentSenderLauncher = registerForActivityResult(
                new ActivityResultContracts.StartIntentSenderForResult(),
                result -> {
                    GeckoResult<Intent> pending = pendingActivityDelegateResult;
                    pendingActivityDelegateResult = null;
                    if (pending == null) {
                        return;
                    }
                    if (result.getResultCode() == Activity.RESULT_OK) {
                        pending.complete(result.getData());
                    } else {
                        pending.completeExceptionally(new CancellationException("Activity cancelled"));
                    }
                }
        );

        installPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    UpdateManager.UpdateInfo info = pendingInstallUpdate;
                    pendingInstallUpdate = null;
                    if (info != null && getPackageManager().canRequestPackageInstalls()) {
                        startApkDownloadAndInstall(info);
                    }
                }
        );
    }

    @NonNull
    private GeckoResult<Intent> launchPendingIntentForResult(@NonNull PendingIntent pendingIntent) {
        if (pendingActivityDelegateResult != null) {
            pendingActivityDelegateResult.completeExceptionally(
                    new CancellationException("Superseded by new request"));
            pendingActivityDelegateResult = null;
        }
        GeckoResult<Intent> result = new GeckoResult<>();
        pendingActivityDelegateResult = result;
        try {
            IntentSenderRequest request =
                    new IntentSenderRequest.Builder(pendingIntent.getIntentSender()).build();
            intentSenderLauncher.launch(request);
        } catch (Exception ex) {
            pendingActivityDelegateResult = null;
            result.completeExceptionally(ex);
        }
        return result;
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (popupContainer.getVisibility() == View.VISIBLE) {
                    if (popupCanGoBack && popupSession != null) {
                        popupSession.goBack();
                    } else {
                        closePopupSession();
                    }
                    return;
                }
                if (canGoBack && mainSession != null) {
                    mainSession.goBack();
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackPressMs < 2000L) {
                    finish();
                } else {
                    lastBackPressMs = now;
                    Toast.makeText(MainActivity.this, R.string.press_back_again, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupDraggableMenuPill() {
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float[] downRawY = {0f};
        final float[] startY = {0f};
        final boolean[] isDragging = {false};

        menuFab.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l > 0 && b - t > 0) {
                ViewCompat.setSystemGestureExclusionRects(
                        v, Collections.singletonList(new Rect(0, 0, r - l, b - t)));
            }
        });

        menuFab.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawY[0] = event.getRawY();
                    startY[0] = v.getY();
                    isDragging[0] = false;
                    v.setAlpha(0.85f);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dy = event.getRawY() - downRawY[0];
                    if (Math.abs(dy) > touchSlop) {
                        isDragging[0] = true;
                    }
                    if (isDragging[0]) {
                        float maxY = Math.max(0f, rootContainer.getHeight() - v.getHeight());
                        float nextY = Math.max(0f, Math.min(maxY, startY[0] + dy));
                        v.setY(nextY);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    v.setAlpha(0.45f);
                    if (!isDragging[0]) {
                        showQuickMenu();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.setAlpha(0.45f);
                    return true;
                default:
                    return false;
            }
        });
    }

    private void clampMenuFabY() {
        if (menuFab == null || rootContainer == null) {
            return;
        }
        int parentHeight = rootContainer.getHeight() - rootContainer.getPaddingTop() - rootContainer.getPaddingBottom();
        if (parentHeight <= 0 || menuFab.getHeight() <= 0) {
            return;
        }
        float maxY = Math.max(0f, parentHeight - menuFab.getHeight());
        if (menuFab.getY() > maxY) {
            menuFab.setY(maxY);
        } else if (menuFab.getY() < 0f) {
            menuFab.setY(0f);
        }
    }

    private GeckoSessionSettings createSessionSettings() {
        return new GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .displayMode(GeckoSessionSettings.DISPLAY_MODE_STANDALONE)
                .userAgentMode(desktopMode
                        ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                        : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(desktopMode
                        ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                        : GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build();
    }

    private void initMainSession() {
        mainSession = new GeckoSession(createSessionSettings());
        attachDelegates(mainSession, false);
        mainSession.open(runtime);
        mainSession.setActive(true);
        geckoView.setSession(mainSession);
    }

    private void attachDelegates(@NonNull GeckoSession session, boolean isPopup) {
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public void onLocationChange(
                    @NonNull GeckoSession s,
                    @Nullable String url,
                    @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                    @NonNull Boolean hasUserGesture) {
                if (!isPopup && url != null && url.startsWith("http")) {
                    currentUrl = url;
                }
            }

            @Override
            public void onCanGoBack(@NonNull GeckoSession s, boolean canGoBackFlag) {
                if (isPopup) {
                    popupCanGoBack = canGoBackFlag;
                } else {
                    canGoBack = canGoBackFlag;
                }
            }

            @Nullable
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(
                    @NonNull GeckoSession s,
                    @NonNull LoadRequest request) {
                String uri = request.uri;
                if (uri.toLowerCase(Locale.ROOT).startsWith("javascript:")) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                if (!isHttpOrInternalUri(uri)) {
                    openExternally(uri);
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                if (request.target == TARGET_WINDOW_NEW && !isInAppUrl(uri)) {
                    openExternally(uri);
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW);
            }

            @Nullable
            @Override
            public GeckoResult<GeckoSession> onNewSession(
                    @NonNull GeckoSession s,
                    @NonNull String uri) {
                if (isAntigravityHost(uri)) {
                    if (mainSession != null) {
                        currentUrl = uri;
                        mainSession.loadUri(uri);
                    }
                    return GeckoResult.fromValue(null);
                }
                if (!isInAppUrl(uri)) {
                    openExternally(uri);
                    return GeckoResult.fromValue(null);
                }

                if (s == popupSession && popupSession != null) {
                    // Nested popup inside an active OAuth popup: preserve parent on stack.
                    popupGeckoView.releaseSession();
                    popupSession.setActive(false);
                    popupStack.push(popupSession);
                    popupSession = null;
                } else {
                    closeAllPopups();
                }

                // Return an unopened GeckoSession; GeckoView opens and loads it internally.
                GeckoSession nextPopup = new GeckoSession(createSessionSettings());
                attachDelegates(nextPopup, true);
                popupSession = nextPopup;
                popupCanGoBack = false;
                popupGeckoView.setSession(nextPopup);
                popupTitle.setText(R.string.popup_default_title);
                popupContainer.setVisibility(View.VISIBLE);
                return GeckoResult.fromValue(nextPopup);
            }

            @Nullable
            @Override
            public GeckoResult<String> onLoadError(
                    @NonNull GeckoSession s,
                    @Nullable String uri,
                    @NonNull WebRequestError error) {
                if (isPopup) {
                    progressBar.setVisibility(View.GONE);
                    Toast.makeText(MainActivity.this, R.string.error_title, Toast.LENGTH_SHORT).show();
                } else {
                    hideSplash();
                    errorDetail.setText(formatLoadError(error));
                    errorOverlay.setVisibility(View.VISIBLE);
                }
                return null;
            }
        });

        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(@NonNull GeckoSession s, @NonNull String url) {
                if (!isPopup) {
                    errorOverlay.setVisibility(View.GONE);
                }
                progressBar.setProgress(10);
                progressBar.setVisibility(View.VISIBLE);
            }

            @Override
            public void onProgressChange(@NonNull GeckoSession s, int progress) {
                progressBar.setProgressCompat(progress, true);
            }

            @Override
            public void onPageStop(@NonNull GeckoSession s, boolean success) {
                progressBar.setVisibility(View.GONE);
                if (!isPopup) {
                    hideSplash();
                }
            }
        });

        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(@NonNull GeckoSession s, @Nullable String title) {
                if (isPopup && title != null && !title.trim().isEmpty()) {
                    popupTitle.setText(title);
                }
            }

            @Override
            public void onFirstContentfulPaint(@NonNull GeckoSession s) {
                if (!isPopup) {
                    hideSplash();
                }
            }

            @Override
            public void onCloseRequest(@NonNull GeckoSession s) {
                if (isPopup) {
                    if (s == popupSession) {
                        closePopupSession();
                    } else if (popupStack.remove(s)) {
                        s.close();
                    }
                }
            }

            @Override
            public void onCrash(@NonNull GeckoSession s) {
                recoverSession(isPopup);
            }

            @Override
            public void onKill(@NonNull GeckoSession s) {
                recoverSession(isPopup);
            }

            @Override
            public void onExternalResponse(
                    @NonNull GeckoSession s,
                    @NonNull WebResponse response) {
                handleDownload(response);
            }
        });

        session.setPromptDelegate(new GeckoSession.PromptDelegate() {
            @Nullable
            @Override
            public GeckoResult<PromptResponse> onFilePrompt(
                    @NonNull GeckoSession s,
                    @NonNull FilePrompt prompt) {
                if (pendingFileResult != null && pendingFilePrompt != null) {
                    pendingFileResult.complete(pendingFilePrompt.dismiss());
                }
                pendingFilePrompt = prompt;
                pendingFileResult = new GeckoResult<>();

                Intent intent = buildFilePickerIntent(Intent.ACTION_GET_CONTENT, prompt);
                try {
                    filePickerLauncher.launch(intent);
                } catch (Exception ex) {
                    try {
                        filePickerLauncher.launch(
                                buildFilePickerIntent(Intent.ACTION_OPEN_DOCUMENT, prompt));
                    } catch (Exception fallbackEx) {
                        GeckoResult<PromptResponse> failed = pendingFileResult;
                        pendingFilePrompt = null;
                        pendingFileResult = null;
                        Toast.makeText(MainActivity.this, R.string.file_picker_failed, Toast.LENGTH_SHORT).show();
                        failed.complete(prompt.dismiss());
                    }
                }
                return pendingFileResult;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onAlertPrompt(
                    @NonNull GeckoSession s,
                    @NonNull AlertPrompt prompt) {
                if (isUiUnavailable()) {
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                GeckoResult<PromptResponse> result = new GeckoResult<>();
                new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : getString(R.string.app_name))
                        .setMessage(prompt.message != null ? prompt.message : "")
                        .setPositiveButton(R.string.ok, (d, w) -> result.complete(prompt.dismiss()))
                        .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                        .show();
                return result;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onButtonPrompt(
                    @NonNull GeckoSession s,
                    @NonNull ButtonPrompt prompt) {
                if (isUiUnavailable()) {
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                GeckoResult<PromptResponse> result = new GeckoResult<>();
                new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : getString(R.string.app_name))
                        .setMessage(prompt.message != null ? prompt.message : "")
                        .setPositiveButton(R.string.ok, (d, w) ->
                                result.complete(prompt.confirm(ButtonPrompt.Type.POSITIVE)))
                        .setNegativeButton(R.string.cancel, (d, w) ->
                                result.complete(prompt.confirm(ButtonPrompt.Type.NEGATIVE)))
                        .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                        .show();
                return result;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onTextPrompt(
                    @NonNull GeckoSession s,
                    @NonNull TextPrompt prompt) {
                if (isUiUnavailable()) {
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                GeckoResult<PromptResponse> result = new GeckoResult<>();
                EditText input = new EditText(MainActivity.this);
                input.setInputType(InputType.TYPE_CLASS_TEXT);
                if (prompt.defaultValue != null) {
                    input.setText(prompt.defaultValue);
                }
                int pad = (int) (20 * getResources().getDisplayMetrics().density);
                FrameLayout container = new FrameLayout(MainActivity.this);
                container.setPadding(pad, pad / 2, pad, 0);
                container.addView(input);

                new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : getString(R.string.app_name))
                        .setMessage(prompt.message != null ? prompt.message : "")
                        .setView(container)
                        .setPositiveButton(R.string.ok, (d, w) ->
                                result.complete(prompt.confirm(input.getText().toString())))
                        .setNegativeButton(R.string.cancel, (d, w) ->
                                result.complete(prompt.dismiss()))
                        .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                        .show();
                return result;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onChoicePrompt(
                    @NonNull GeckoSession s,
                    @NonNull ChoicePrompt prompt) {
                if (prompt.choices.length == 0 || isUiUnavailable()) {
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                GeckoResult<PromptResponse> result = new GeckoResult<>();
                String[] labels = new String[prompt.choices.length];
                boolean[] checked = new boolean[prompt.choices.length];
                for (int i = 0; i < prompt.choices.length; i++) {
                    labels[i] = prompt.choices[i].label;
                    checked[i] = prompt.choices[i].selected;
                }

                MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : getString(R.string.app_name))
                        .setOnCancelListener(d -> result.complete(prompt.dismiss()));

                if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
                    builder.setMultiChoiceItems(labels, checked, (d, which, isChecked) ->
                                    checked[which] = isChecked)
                            .setPositiveButton(R.string.ok, (d, w) -> {
                                List<String> selectedIds = new ArrayList<>();
                                for (int i = 0; i < prompt.choices.length; i++) {
                                    if (checked[i]) {
                                        selectedIds.add(prompt.choices[i].id);
                                    }
                                }
                                result.complete(prompt.confirm(selectedIds.toArray(new String[0])));
                            })
                            .setNegativeButton(R.string.cancel, (d, w) -> result.complete(prompt.dismiss()));
                } else {
                    builder.setItems(labels, (d, which) ->
                            result.complete(prompt.confirm(prompt.choices[which].id)));
                }
                builder.show();
                return result;
            }
        });

        session.setPermissionDelegate(new GeckoSession.PermissionDelegate() {
            @Override
            public void onAndroidPermissionsRequest(
                    @NonNull GeckoSession s,
                    @Nullable String[] permissions,
                    @NonNull Callback callback) {
                if (permissions == null || permissions.length == 0) {
                    callback.grant();
                    return;
                }
                boolean allGranted = true;
                for (String p : permissions) {
                    if (ContextCompat.checkSelfPermission(MainActivity.this, p)
                            != PackageManager.PERMISSION_GRANTED) {
                        allGranted = false;
                        break;
                    }
                }
                if (allGranted) {
                    callback.grant();
                    return;
                }
                if (pendingPermissionCallback != null) {
                    pendingPermissionCallback.reject();
                }
                pendingPermissionCallback = callback;
                permissionLauncher.launch(permissions);
            }

            @Nullable
            @Override
            public GeckoResult<Integer> onContentPermissionRequest(
                    @NonNull GeckoSession s,
                    @NonNull ContentPermission perm) {
                switch (perm.permission) {
                    case PERMISSION_PERSISTENT_STORAGE:
                    case PERMISSION_DESKTOP_NOTIFICATION:
                    case PERMISSION_AUTOPLAY_AUDIBLE:
                    case PERMISSION_AUTOPLAY_INAUDIBLE:
                    case PERMISSION_STORAGE_ACCESS:
                        return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW);
                    default:
                        return GeckoResult.fromValue(ContentPermission.VALUE_DENY);
                }
            }

            @Override
            public void onMediaPermissionRequest(
                    @NonNull GeckoSession s,
                    @NonNull String uri,
                    @Nullable MediaSource[] video,
                    @Nullable MediaSource[] audio,
                    @NonNull MediaCallback callback) {
                String videoId = (video != null && video.length > 0) ? video[0].id : null;
                String audioId = (audio != null && audio.length > 0) ? audio[0].id : null;
                if (videoId != null || audioId != null) {
                    callback.grant(videoId, audioId);
                } else {
                    callback.reject();
                }
            }
        });
    }

    private void recoverSession(boolean isPopup) {
        if (isPopup) {
            closePopupSession();
            return;
        }
        settlePendingRequests();
        if (!isForeground) {
            needsRecoverOnResume = true;
            return;
        }
        if (mainSession != null) {
            geckoView.releaseSession();
            if (!mainSession.isOpen()) {
                mainSession.open(runtime);
            }
            mainSession.setActive(true);
            geckoView.setSession(mainSession);
            mainSession.loadUri(currentUrl != null ? currentUrl : HOME_URL);
        }
    }

    private void closePopupSession() {
        if (popupSession != null) {
            popupGeckoView.releaseSession();
            popupSession.close();
            popupSession = null;
        }
        if (!popupStack.isEmpty()) {
            popupSession = popupStack.pop();
            popupCanGoBack = false;
            popupGeckoView.setSession(popupSession);
            if (popupSession.isOpen()) {
                popupSession.setActive(isForeground);
            }
            popupContainer.setVisibility(View.VISIBLE);
        } else {
            popupCanGoBack = false;
            popupContainer.setVisibility(View.GONE);
        }
    }

    private void closeAllPopups() {
        if (popupSession != null) {
            popupGeckoView.releaseSession();
            popupSession.close();
            popupSession = null;
        }
        while (!popupStack.isEmpty()) {
            popupStack.pop().close();
        }
        popupCanGoBack = false;
        popupContainer.setVisibility(View.GONE);
    }

    private void settlePendingRequests() {
        if (pendingFileResult != null && pendingFilePrompt != null) {
            pendingFileResult.complete(pendingFilePrompt.dismiss());
        }
        pendingFilePrompt = null;
        pendingFileResult = null;

        if (pendingPermissionCallback != null) {
            pendingPermissionCallback.reject();
            pendingPermissionCallback = null;
        }
        if (pendingActivityDelegateResult != null) {
            pendingActivityDelegateResult.completeExceptionally(
                    new CancellationException("Session closed"));
            pendingActivityDelegateResult = null;
        }
    }

    private boolean isUiUnavailable() {
        return isFinishing() || isDestroyed();
    }

    private void hideSplash() {
        if (splashDismissed || splashOverlay.getVisibility() != View.VISIBLE) {
            return;
        }
        splashDismissed = true;
        splashOverlay.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction(() -> splashOverlay.setVisibility(View.GONE))
                .start();
    }

    private void showQuickMenu() {
        if (isUiUnavailable()) {
            return;
        }
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View sheetView = getLayoutInflater().inflate(R.layout.bottom_sheet_menu, null);
        dialog.setContentView(sheetView);
        dialog.setOnShowListener(d -> {
            View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT);
            }
        });

        TextView toggleLabel = sheetView.findViewById(R.id.label_toggle_desktop);
        toggleLabel.setText(desktopMode
                ? R.string.menu_mode_to_mobile
                : R.string.menu_mode_to_desktop);

        sheetView.findViewById(R.id.action_reload).setOnClickListener(v -> {
            dialog.dismiss();
            if (mainSession != null) {
                mainSession.reload();
            }
        });

        sheetView.findViewById(R.id.action_toggle_desktop).setOnClickListener(v -> {
            dialog.dismiss();
            toggleDesktopMode();
        });

        sheetView.findViewById(R.id.action_home).setOnClickListener(v -> {
            dialog.dismiss();
            currentUrl = HOME_URL;
            if (mainSession != null) {
                mainSession.loadUri(HOME_URL);
            }
        });

        sheetView.findViewById(R.id.action_open_external).setOnClickListener(v -> {
            dialog.dismiss();
            openExternally(currentUrl != null ? currentUrl : HOME_URL);
        });

        TextView updateLabel = sheetView.findViewById(R.id.label_check_update);
        if (availableUpdate != null) {
            updateLabel.setText(getString(R.string.menu_update_available, availableUpdate.versionName));
            updateLabel.setTextColor(ContextCompat.getColor(this, R.color.ag_accent));
        } else {
            updateLabel.setText(getString(R.string.menu_check_update, BuildConfig.VERSION_NAME));
            updateLabel.setTextColor(ContextCompat.getColor(this, R.color.ag_text));
        }
        sheetView.findViewById(R.id.action_check_update).setOnClickListener(v -> {
            dialog.dismiss();
            if (availableUpdate != null) {
                promptUpdateDialog(availableUpdate);
            } else {
                Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
                checkUpdates(true);
            }
        });

        sheetView.findViewById(R.id.action_hide_pill).setOnClickListener(v -> {
            dialog.dismiss();
            menuFab.setVisibility(View.GONE);
        });

        dialog.show();
    }

    private void checkUpdates(boolean userInitiated) {
        updateManager.checkForUpdate((info, error) -> {
            if (isUiUnavailable()) {
                return;
            }
            if (error != null) {
                if (userInitiated) {
                    Toast.makeText(this, R.string.update_check_failed, Toast.LENGTH_SHORT).show();
                }
                return;
            }
            if (info != null) {
                availableUpdate = info;
                if (userInitiated || !startupUpdatePromptShown) {
                    startupUpdatePromptShown = true;
                    promptUpdateDialog(info);
                }
            } else {
                availableUpdate = null;
                if (userInitiated) {
                    Toast.makeText(
                            this,
                            getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME),
                            Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void promptUpdateDialog(@NonNull UpdateManager.UpdateInfo info) {
        if (isUiUnavailable()) {
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.update_dialog_title)
                .setMessage(getString(
                        R.string.update_dialog_message,
                        info.versionName,
                        BuildConfig.VERSION_NAME))
                .setPositiveButton(R.string.update_now, (d, w) -> beginUpdateFlow(info))
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private void beginUpdateFlow(@NonNull UpdateManager.UpdateInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallUpdate = info;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.update_permission_title)
                    .setMessage(R.string.update_permission_message)
                    .setPositiveButton(R.string.update_open_settings, (d, w) -> {
                        Intent intent = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        installPermissionLauncher.launch(intent);
                    })
                    .setNegativeButton(R.string.cancel, (d, w) -> pendingInstallUpdate = null)
                    .show();
            return;
        }
        startApkDownloadAndInstall(info);
    }

    private void startApkDownloadAndInstall(@NonNull UpdateManager.UpdateInfo info) {
        if (isUiUnavailable()) {
            return;
        }
        View progressView = getLayoutInflater().inflate(R.layout.dialog_update_progress, null);
        LinearProgressIndicator bar = progressView.findViewById(R.id.update_progress_bar);
        TextView detail = progressView.findViewById(R.id.update_progress_detail);
        final AtomicBoolean[] cancelToken = new AtomicBoolean[1];

        AlertDialog progressDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.menu_update_available, info.versionName))
                .setView(progressView)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel, (d, w) -> {
                    if (cancelToken[0] != null) {
                        cancelToken[0].set(true);
                    }
                })
                .create();
        progressDialog.show();

        cancelToken[0] = updateManager.downloadAndVerifyApk(
                this,
                info,
                new UpdateManager.DownloadCallback() {
                    @Override
                    public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                        if (isUiUnavailable()) {
                            return;
                        }
                        if (percent >= 0) {
                            bar.setIndeterminate(false);
                            bar.setProgressCompat(percent, true);
                            double dlMb = downloadedBytes / (1024.0 * 1024.0);
                            double totMb = totalBytes / (1024.0 * 1024.0);
                            detail.setText(String.format(
                                    Locale.ROOT,
                                    "%d%% (%.1f / %.1f MB)",
                                    percent,
                                    dlMb,
                                    totMb));
                        } else {
                            bar.setIndeterminate(true);
                            double dlMb = downloadedBytes / (1024.0 * 1024.0);
                            detail.setText(String.format(Locale.ROOT, "%.1f MB", dlMb));
                        }
                    }

                    @Override
                    public void onSuccess(@NonNull File apkFile) {
                        if (progressDialog.isShowing()) {
                            progressDialog.dismiss();
                        }
                        if (!isUiUnavailable()) {
                            UpdateManager.installApk(MainActivity.this, apkFile);
                        }
                    }

                    @Override
                    public void onError(@NonNull Exception error, boolean isShaMismatch) {
                        if (progressDialog.isShowing()) {
                            progressDialog.dismiss();
                        }
                        if (!isUiUnavailable()) {
                            Toast.makeText(
                                    MainActivity.this,
                                    isShaMismatch
                                            ? R.string.update_sha_mismatch
                                            : R.string.update_download_failed,
                                    Toast.LENGTH_LONG).show();
                        }
                    }

                    @Override
                    public void onCancelled() {
                        if (progressDialog.isShowing()) {
                            progressDialog.dismiss();
                        }
                    }
                });
    }

    private void toggleDesktopMode() {
        desktopMode = !desktopMode;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DESKTOP_MODE, desktopMode)
                .apply();

        if (mainSession != null) {
            GeckoSessionSettings s = mainSession.getSettings();
            s.setUserAgentMode(desktopMode
                    ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                    : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
            s.setViewportMode(desktopMode
                    ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                    : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
            mainSession.reload();
        }
    }

    @Nullable
    private String[] sanitizeMimeTypes(@Nullable String[] rawMimeTypes) {
        if (rawMimeTypes == null || rawMimeTypes.length == 0) {
            return null;
        }
        List<String> validMimes = new ArrayList<>();
        for (String entry : rawMimeTypes) {
            if (entry == null) {
                continue;
            }
            for (String token : entry.split(",")) {
                String trimmed = token.trim().toLowerCase(Locale.ROOT);
                if (trimmed.isEmpty()) {
                    continue;
                }
                if ("*/*".equals(trimmed) || "*".equals(trimmed)) {
                    return null;
                }
                String resolved = trimmed;
                if (trimmed.startsWith(".")) {
                    String ext = trimmed.substring(1);
                    resolved = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                    if (resolved == null) {
                        // Unknown extension (e.g. .py, .ts, .md): avoid locking out files.
                        return null;
                    }
                } else if (!trimmed.contains("/")) {
                    return null;
                }
                if (!validMimes.contains(resolved)) {
                    validMimes.add(resolved);
                }
            }
        }
        return validMimes.isEmpty() ? null : validMimes.toArray(new String[0]);
    }

    private void handleDownload(@NonNull WebResponse response) {
        String uri = response.uri;
        String contentDisposition = getHeaderIgnoreCase(response.headers, "content-disposition");
        String rawContentType = getHeaderIgnoreCase(response.headers, "content-type");
        String contentType = stripMimeParameters(rawContentType);
        if (contentType == null && (uri.startsWith("http://") || uri.startsWith("https://"))) {
            String ext = MimeTypeMap.getFileExtensionFromUrl(uri);
            contentType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        }
        String fileName = URLUtil.guessFileName(
                uri.startsWith("http") ? uri : "https://antigravity.google.com/download",
                contentDisposition,
                contentType);

        if (response.body != null) {
            InputStream bodyStream = response.body;
            String mime = contentType != null ? contentType : "application/octet-stream";
            Toast.makeText(this, R.string.downloading_file, Toast.LENGTH_SHORT).show();
            downloadExecutor.execute(() -> streamResponseToDownloads(bodyStream, fileName, mime));
            return;
        }

        if (!uri.startsWith("http://") && !uri.startsWith("https://")) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show();
            return;
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            openExternally(uri);
            return;
        }

        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(uri));
            if (contentType != null) {
                req.setMimeType(contentType);
            }
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                dm.enqueue(req);
                Toast.makeText(this, R.string.downloading_file, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ex) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show();
            openExternally(uri);
        }
    }

    private void streamResponseToDownloads(
            @NonNull InputStream input,
            @NonNull String fileName,
            @NonNull String mimeType) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                values.put(MediaStore.Downloads.IS_PENDING, 1);

                Uri itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (itemUri == null) {
                    throw new IOException("Failed to create MediaStore download entry");
                }
                try (OutputStream out = resolver.openOutputStream(itemUri)) {
                    if (out == null) {
                        throw new IOException("Failed to open download output stream");
                    }
                    copyStream(input, out);
                } catch (Exception writeErr) {
                    resolver.delete(itemUri, null, null);
                    throw writeErr;
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                resolver.update(itemUri, done, null, null);
            } else {
                File dir = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED
                        ? Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        : getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) {
                    throw new IOException("Downloads directory unavailable");
                }
                if (!dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                File target = uniqueFile(dir, fileName);
                try (OutputStream out = new FileOutputStream(target)) {
                    copyStream(input, out);
                }
                MediaScannerConnection.scanFile(
                        getApplicationContext(),
                        new String[]{target.getAbsolutePath()},
                        new String[]{mimeType},
                        null);
            }

            mainHandler.post(() -> {
                if (!isUiUnavailable()) {
                    Toast.makeText(
                            MainActivity.this,
                            getString(R.string.download_saved, fileName),
                            Toast.LENGTH_LONG).show();
                }
            });
        } catch (Exception ex) {
            mainHandler.post(() -> {
                if (!isUiUnavailable()) {
                    Toast.makeText(MainActivity.this, R.string.download_failed, Toast.LENGTH_SHORT).show();
                }
            });
        } finally {
            try {
                input.close();
            } catch (IOException ignored) {
                // Ignore close failure.
            }
        }
    }

    private static void copyStream(@NonNull InputStream in, @NonNull OutputStream out) throws IOException {
        byte[] buffer = new byte[16384];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        out.flush();
    }

    @NonNull
    private static File uniqueFile(@NonNull File dir, @NonNull String fileName) {
        File candidate = new File(dir, fileName);
        if (!candidate.exists()) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        int index = 1;
        while (candidate.exists()) {
            candidate = new File(dir, base + " (" + index + ")" + ext);
            index++;
        }
        return candidate;
    }

    @Nullable
    private static String stripMimeParameters(@Nullable String contentType) {
        if (contentType == null) {
            return null;
        }
        int semi = contentType.indexOf(';');
        String cleaned = (semi >= 0 ? contentType.substring(0, semi) : contentType).trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    @Nullable
    private String getHeaderIgnoreCase(
            @NonNull Map<String, String> headers,
            @NonNull String targetKey) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (targetKey.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void openExternally(@NonNull String url) {
        try {
            if (url.toLowerCase(Locale.ROOT).startsWith("intent:")) {
                Intent parsed = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                parsed.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (parsed.resolveActivity(getPackageManager()) != null) {
                    startActivity(parsed);
                    return;
                }
                String fallback = parsed.getStringExtra("browser_fallback_url");
                if (fallback != null && !fallback.isEmpty()) {
                    openExternally(fallback);
                    return;
                }
            }

            Uri uri = Uri.parse(url);
            Intent baseIntent = new Intent(Intent.ACTION_VIEW, uri);
            if ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) {
                // Exclude ourselves so antigravity.google.com links do not loop back into MainActivity.
                Intent browserTarget = findExternalBrowserIntent(uri);
                if (browserTarget != null) {
                    startActivity(browserTarget);
                    return;
                }
                Toast.makeText(this, R.string.no_external_browser, Toast.LENGTH_SHORT).show();
                return;
            }

            baseIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(baseIntent);
        } catch (Exception ex) {
            Toast.makeText(this, R.string.no_external_browser, Toast.LENGTH_SHORT).show();
        }
    }

    @Nullable
    private Intent findExternalBrowserIntent(@NonNull Uri uri) {
        PackageManager pm = getPackageManager();
        String selfPkg = getPackageName();
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"));
        ResolveInfo defaultInfo = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
        if (defaultInfo != null && defaultInfo.activityInfo != null
                && !selfPkg.equals(defaultInfo.activityInfo.packageName)
                && !"android".equals(defaultInfo.activityInfo.packageName)) {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.setPackage(defaultInfo.activityInfo.packageName);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return intent;
        }
        List<ResolveInfo> resolved = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
        for (ResolveInfo info : resolved) {
            if (info.activityInfo != null && !selfPkg.equals(info.activityInfo.packageName)) {
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                intent.setPackage(info.activityInfo.packageName);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return intent;
            }
        }
        return null;
    }

    @NonNull
    private String formatLoadError(@NonNull WebRequestError error) {
        if (error.category == WebRequestError.ERROR_CATEGORY_SECURITY) {
            return "Lỗi bảo mật / chứng chỉ SSL (mã " + error.code + ")";
        }
        if (error.code == WebRequestError.ERROR_NET_TIMEOUT) {
            return "Kết nối quá thời gian chờ. Vui lòng thử lại.";
        }
        return getString(R.string.error_subtitle);
    }

    private String extractLaunchUrl(@Nullable Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            return intent.getData().toString();
        }
        return HOME_URL;
    }

    private boolean isHttpOrInternalUri(@Nullable String uri) {
        if (uri == null) {
            return false;
        }
        String lower = uri.toLowerCase(Locale.ROOT);
        return lower.startsWith("https://")
                || lower.startsWith("http://")
                || lower.startsWith("about:")
                || lower.startsWith("blob:")
                || lower.startsWith("data:");
    }

    @NonNull
    private Intent buildFilePickerIntent(
            @NonNull String action,
            @NonNull GeckoSession.PromptDelegate.FilePrompt prompt) {
        Intent intent = new Intent(action);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setType("*/*");

        String[] sanitizedMimes = sanitizeMimeTypes(prompt.mimeTypes);
        if (sanitizedMimes != null && sanitizedMimes.length > 0) {
            if (sanitizedMimes.length == 1) {
                intent.setType(sanitizedMimes[0]);
            } else {
                intent.putExtra(Intent.EXTRA_MIME_TYPES, sanitizedMimes);
            }
        }
        if (prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        return intent;
    }

    @Nullable
    private Uri copyUploadUriToCache(@NonNull Uri uri) {
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            return uri;
        }
        File uploadsRoot = new File(getCacheDir(), "uploads");
        File batchDir = new File(uploadsRoot, UUID.randomUUID().toString());
        if (!batchDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            batchDir.mkdirs();
        }
        String fileName = resolveUploadFileName(uri);
        File target = new File(batchDir, fileName);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            try (OutputStream out = new FileOutputStream(target)) {
                copyStream(in, out);
            }
            return Uri.fromFile(target);
        } catch (Exception ex) {
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            return null;
        }
    }

    @NonNull
    private String resolveUploadFileName(@NonNull Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
            // Fall back to URI segment or generated name.
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.trim().isEmpty()) {
            name = "upload";
        }
        String sanitized = new File(name).getName().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (sanitized.isEmpty() || ".".equals(sanitized) || "..".equals(sanitized)) {
            sanitized = "upload";
        }
        if (!sanitized.contains(".")) {
            String mime = getContentResolver().getType(uri);
            String ext = mime != null ? MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) : null;
            if (ext != null && !ext.isEmpty()) {
                sanitized = sanitized + "." + ext;
            }
        }
        return sanitized;
    }

    private void cleanupOldUploads() {
        File uploadsRoot = new File(getCacheDir(), "uploads");
        deleteRecursively(uploadsRoot);
    }

    private static void deleteRecursively(@Nullable File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private boolean isAntigravityHost(@Nullable String url) {
        if (url == null) {
            return false;
        }
        String host = Uri.parse(url).getHost();
        if (host == null) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        return "antigravity.google.com".equals(normalized)
                || "antigravity.google".equals(normalized)
                || normalized.endsWith(".antigravity.google.com")
                || normalized.endsWith(".antigravity.google");
    }

    private boolean isInAppUrl(@Nullable String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("about:") || lower.startsWith("blob:") || lower.startsWith("data:")) {
            return true;
        }
        Uri parsed = Uri.parse(url);
        String host = parsed.getHost();
        if (host == null) {
            return false;
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (IN_APP_EXACT_HOSTS.contains(normalizedHost)) {
            return true;
        }
        return normalizedHost.endsWith(".antigravity.google.com")
                || normalizedHost.endsWith(".antigravity.google")
                || normalizedHost.endsWith(".accounts.google.com")
                || normalizedHost.endsWith(".googleusercontent.com")
                || normalizedHost.endsWith(".googleapis.com")
                || normalizedHost.endsWith(".firebaseapp.com")
                || normalizedHost.endsWith(".web.app")
                || normalizedHost.endsWith(".github.com");
    }
}
