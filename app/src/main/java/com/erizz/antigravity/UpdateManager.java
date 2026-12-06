package com.erizz.antigravity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Checks GitHub Releases for newer APK versions, verifies SHA-256, and triggers install. */
public class UpdateManager {

    public static final String VERSION_JSON_URL =
            "https://github.com/Erizz0611/antigravity-mobile/releases/latest/download/version.json";
    private static final String UPDATES_SUBDIR = "updates";
    private static final String UPDATE_APK_NAME = "antigravity-update.apk";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;

    public static class UpdateInfo {
        public final int versionCode;
        @NonNull
        public final String versionName;
        @NonNull
        public final String apkUrl;
        @Nullable
        public final String sha256;
        public final boolean signed;

        public UpdateInfo(
                int versionCode,
                @NonNull String versionName,
                @NonNull String apkUrl,
                @Nullable String sha256,
                boolean signed) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.sha256 = sha256;
            this.signed = signed;
        }
    }

    public interface CheckCallback {
        void onResult(@Nullable UpdateInfo updateInfo, @Nullable Exception error);
    }

    public interface DownloadCallback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);

        void onSuccess(@NonNull File apkFile);

        void onError(@NonNull Exception error, boolean isShaMismatch);

        void onCancelled();
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void cleanupOldApks(@NonNull Context context) {
        File dir = new File(context.getCacheDir(), UPDATES_SUBDIR);
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".apk")) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    public void checkForUpdate(@NonNull CheckCallback callback) {
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(VERSION_JSON_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", "AntigravityMobile/" + BuildConfig.VERSION_NAME);
                conn.setRequestProperty("Accept", "application/json");

                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("HTTP " + status);
                }

                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                }

                JSONObject json = new JSONObject(sb.toString());
                int remoteCode = json.getInt("versionCode");
                String remoteName = json.optString("versionName", String.valueOf(remoteCode));
                String apkUrl = json.getString("apkUrl");
                String sha256 = json.has("sha256") && !json.isNull("sha256")
                        ? json.getString("sha256").trim().toLowerCase(Locale.ROOT)
                        : null;
                boolean signed = json.optBoolean("signed", false);

                UpdateInfo available = remoteCode > BuildConfig.VERSION_CODE
                        ? new UpdateInfo(remoteCode, remoteName, apkUrl, sha256, signed)
                        : null;
                mainHandler.post(() -> callback.onResult(available, null));
            } catch (Exception ex) {
                mainHandler.post(() -> callback.onResult(null, ex));
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    @NonNull
    public AtomicBoolean downloadAndVerifyApk(
            @NonNull Context context,
            @NonNull UpdateInfo info,
            @NonNull DownloadCallback callback) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Context appContext = context.getApplicationContext();

        executor.execute(() -> {
            HttpURLConnection conn = null;
            File outDir = new File(appContext.getCacheDir(), UPDATES_SUBDIR);
            if (!outDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                outDir.mkdirs();
            }
            File outFile = new File(outDir, UPDATE_APK_NAME);
            if (outFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                outFile.delete();
            }

            try {
                URL url = new URL(info.apkUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", "AntigravityMobile/" + BuildConfig.VERSION_NAME);

                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new IOException("HTTP " + status);
                }

                long totalBytes = conn.getContentLengthLong();
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[16384];
                long downloaded = 0L;
                int lastPercent = -1;

                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(outFile)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (cancelled.get()) {
                            //noinspection ResultOfMethodCallIgnored
                            outFile.delete();
                            mainHandler.post(callback::onCancelled);
                            return;
                        }
                        out.write(buffer, 0, read);
                        digest.update(buffer, 0, read);
                        downloaded += read;

                        int percent = totalBytes > 0
                                ? (int) Math.min(100L, (downloaded * 100L) / totalBytes)
                                : -1;
                        if (percent != lastPercent || totalBytes <= 0) {
                            lastPercent = percent;
                            long snapDownloaded = downloaded;
                            mainHandler.post(() ->
                                    callback.onProgress(percent, snapDownloaded, totalBytes));
                        }
                    }
                    out.flush();
                }

                if (info.sha256 != null && !info.sha256.isEmpty()) {
                    String actualSha = bytesToHex(digest.digest());
                    if (!info.sha256.equalsIgnoreCase(actualSha)) {
                        //noinspection ResultOfMethodCallIgnored
                        outFile.delete();
                        mainHandler.post(() -> callback.onError(
                                new SecurityException("SHA-256 mismatch"), true));
                        return;
                    }
                }

                mainHandler.post(() -> callback.onSuccess(outFile));
            } catch (Exception ex) {
                if (outFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.delete();
                }
                if (cancelled.get()) {
                    mainHandler.post(callback::onCancelled);
                } else {
                    mainHandler.post(() -> callback.onError(ex, false));
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });

        return cancelled;
    }

    public static void installApk(@NonNull Activity activity, @NonNull File apkFile) {
        Uri apkUri = FileProvider.getUriForFile(
                activity,
                activity.getPackageName() + ".fileprovider",
                apkFile);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
    }

    public void shutdown() {
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    @NonNull
    private static String bytesToHex(@NonNull byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}
