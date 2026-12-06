package com.erizz.antigravity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
            "apis.google.com",
            "consent.google.com",
            "github.com",
            "login.microsoftonline.com"
    ));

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

    private boolean canGoBack = false;
    private boolean desktopMode = false;
    private String currentUrl = HOME_URL;
    private long lastBackPressMs = 0L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean splashDismissed = false;

    private GeckoSession.PromptDelegate.FilePrompt pendingFilePrompt;
    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> pendingFileResult;
    private GeckoSession.PermissionDelegate.Callback pendingPermissionCallback;

    private ActivityResultLauncher<Intent> filePickerLauncher;
    private ActivityResultLauncher<String[]> permissionLauncher;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        desktopMode = prefs.getBoolean(KEY_DESKTOP_MODE, false);

        bindViews();
        applyWindowInsets();
        registerLaunchers();
        setupBackNavigation();
        setupDraggableMenuPill();

        runtime = AntigravityApp.getRuntime(this);
        initMainSession();

        String initialUrl = extractLaunchUrl(getIntent());
        currentUrl = initialUrl;
        mainSession.loadUri(initialUrl);

        // Safety fallback in case onFirstContentfulPaint fires late on slow networks.
        mainHandler.postDelayed(this::hideSplash, 8000L);
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String target = extractLaunchUrl(intent);
        if (!HOME_URL.equals(target) && mainSession != null) {
            currentUrl = target;
            mainSession.loadUri(target);
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        closePopupSession();
        if (mainSession != null) {
            mainSession.close();
            mainSession = null;
        }
        super.onDestroy();
    }

    private void bindViews() {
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
        View rootContainer = findViewById(R.id.root_container);
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
            );
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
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
                    if (clipData != null) {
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
                    } else if (prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.SINGLE) {
                        deferred.complete(prompt.confirm(this, uris.get(0)));
                    } else {
                        deferred.complete(prompt.confirm(this, uris.toArray(new Uri[0])));
                    }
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
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (popupContainer.getVisibility() == View.VISIBLE) {
                    closePopupSession();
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
                        ViewGroup parent = (ViewGroup) v.getParent();
                        float maxY = Math.max(0f, parent.getHeight() - v.getHeight());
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
                if (!isPopup) {
                    canGoBack = canGoBackFlag;
                }
            }

            @Nullable
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(
                    @NonNull GeckoSession s,
                    @NonNull LoadRequest request) {
                String uri = request.uri;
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
                if (!isInAppUrl(uri)) {
                    openExternally(uri);
                    return null;
                }
                closePopupSession();
                // Return an unopened GeckoSession; GeckoView opens and loads it internally.
                popupSession = new GeckoSession(createSessionSettings());
                attachDelegates(popupSession, true);
                popupGeckoView.setSession(popupSession);
                popupTitle.setText(R.string.popup_default_title);
                popupContainer.setVisibility(View.VISIBLE);
                return GeckoResult.fromValue(popupSession);
            }

            @Nullable
            @Override
            public GeckoResult<String> onLoadError(
                    @NonNull GeckoSession s,
                    @Nullable String uri,
                    @NonNull WebRequestError error) {
                if (!isPopup) {
                    hideSplash();
                    errorDetail.setText(getString(R.string.error_subtitle));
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
                    progressBar.setProgress(10);
                    progressBar.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onProgressChange(@NonNull GeckoSession s, int progress) {
                if (!isPopup) {
                    progressBar.setProgressCompat(progress, true);
                }
            }

            @Override
            public void onPageStop(@NonNull GeckoSession s, boolean success) {
                if (!isPopup) {
                    progressBar.setVisibility(View.GONE);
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
                    closePopupSession();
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
                if (pendingFileResult != null) {
                    pendingFileResult.complete(pendingFilePrompt.dismiss());
                }
                pendingFilePrompt = prompt;
                pendingFileResult = new GeckoResult<>();

                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");

                if (prompt.mimeTypes != null && prompt.mimeTypes.length > 0) {
                    if (prompt.mimeTypes.length == 1) {
                        intent.setType(prompt.mimeTypes[0]);
                    } else {
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, prompt.mimeTypes);
                    }
                }
                if (prompt.type == FilePrompt.Type.MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }

                try {
                    filePickerLauncher.launch(intent);
                } catch (Exception ex) {
                    GeckoResult<PromptResponse> failed = pendingFileResult;
                    pendingFilePrompt = null;
                    pendingFileResult = null;
                    failed.complete(prompt.dismiss());
                }
                return pendingFileResult;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onAlertPrompt(
                    @NonNull GeckoSession s,
                    @NonNull AlertPrompt prompt) {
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
                if (prompt.choices.length == 0) {
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                GeckoResult<PromptResponse> result = new GeckoResult<>();
                String[] labels = new String[prompt.choices.length];
                for (int i = 0; i < prompt.choices.length; i++) {
                    labels[i] = prompt.choices[i].label;
                }
                new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : getString(R.string.app_name))
                        .setItems(labels, (d, which) ->
                                result.complete(prompt.confirm(prompt.choices[which].id)))
                        .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                        .show();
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
                        return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT);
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
        if (mainSession != null) {
            geckoView.releaseSession();
            mainSession.open(runtime);
            geckoView.setSession(mainSession);
            mainSession.loadUri(currentUrl != null ? currentUrl : HOME_URL);
        }
    }

    private void closePopupSession() {
        popupContainer.setVisibility(View.GONE);
        if (popupSession != null) {
            popupGeckoView.releaseSession();
            popupSession.close();
            popupSession = null;
        }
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
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View sheetView = getLayoutInflater().inflate(R.layout.bottom_sheet_menu, null);
        dialog.setContentView(sheetView);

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

        sheetView.findViewById(R.id.action_hide_pill).setOnClickListener(v -> {
            dialog.dismiss();
            menuFab.setVisibility(View.GONE);
        });

        dialog.show();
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

    private void handleDownload(@NonNull WebResponse response) {
        String uri = response.uri;
        if (!uri.startsWith("http://") && !uri.startsWith("https://")) {
            openExternally(uri);
            return;
        }
        try {
            String contentDisposition = getHeaderIgnoreCase(response.headers, "content-disposition");
            String contentType = getHeaderIgnoreCase(response.headers, "content-type");
            if (contentType == null) {
                String ext = MimeTypeMap.getFileExtensionFromUrl(uri);
                contentType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            }
            String fileName = URLUtil.guessFileName(uri, contentDisposition, contentType);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(uri));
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

    @Nullable
    private String getHeaderIgnoreCase(
            @NonNull java.util.Map<String, String> headers,
            @NonNull String targetKey) {
        for (java.util.Map.Entry<String, String> entry : headers.entrySet()) {
            if (targetKey.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void openExternally(@NonNull String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception ex) {
            Toast.makeText(this, R.string.no_external_browser, Toast.LENGTH_SHORT).show();
        }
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
                || normalizedHost.endsWith(".accounts.google.com")
                || normalizedHost.endsWith(".github.com");
    }
}
