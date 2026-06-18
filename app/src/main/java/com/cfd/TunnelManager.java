package com.cfd;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class TunnelManager {

    private static final String PREFS_NAME = "cfd_tunnel_prefs";
    private static final String KEY_TUNNEL_ID = "tunnel_id";
    private static final String KEY_TUNNEL_NAME = "tunnel_name";
    private static final String KEY_HOSTNAME = "hostname";
    private static final String KEY_SECRET = "secret";
    private static final String CLOUDFLARE_API_URL = "https://api.trycloudflare.com/tunnel";
    private static final String ACCOUNT_TAG = "5ab4e9dfbd435d24068829fda0077963";
    private static final String CLOUDFLARED_DOWNLOAD_URL = "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-arm64";

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler mainHandler;

    public interface TunnelCallback {
        void onSuccess(String tunnelId, String hostname, String secret);
        void onFailure(String error);
    }

    public interface DownloadCallback {
        void onDownloadComplete(String path);
        void onDownloadFailed(String error);
    }

    public static class TunnelInfo {
        public final String tunnelId;
        public final String tunnelName;
        public final String hostname;
        public final String secret;

        public TunnelInfo(String tunnelId, String tunnelName, String hostname, String secret) {
            this.tunnelId = tunnelId;
            this.tunnelName = tunnelName;
            this.hostname = hostname;
            this.secret = secret;
        }
    }

    public TunnelManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public void createTunnel(TunnelCallback callback) {
        new Thread(() -> {
            try {
                URL url = new URL(CLOUDFLARE_API_URL);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);

                int responseCode = conn.getResponseCode();
                if (responseCode == HttpURLConnection.HTTP_OK || responseCode == HttpURLConnection.HTTP_CREATED) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        response.append(line);
                    }
                    reader.close();

                    JSONObject json = new JSONObject(response.toString());
                    JSONObject result = json.getJSONObject("result");

                    String tunnelId = result.getString("id");
                    String tunnelName = result.getString("name");
                    String hostname = result.getString("hostname");
                    String secret = result.getString("secret");

                    saveTunnelCredentials(tunnelId, tunnelName, hostname, secret);
                    generateConfigFile(tunnelId, hostname, getLastUsedPort());

                    mainHandler.post(() -> callback.onSuccess(tunnelId, hostname, secret));
                } else {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getErrorStream(), StandardCharsets.UTF_8));
                    StringBuilder errorResponse = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        errorResponse.append(line);
                    }
                    reader.close();
                    String errorMsg = errorResponse.toString();
                    mainHandler.post(() -> callback.onFailure(errorMsg));
                }
                conn.disconnect();
            } catch (Exception e) {
                mainHandler.post(() -> callback.onFailure(e.getMessage()));
            }
        }).start();
    }

    private void saveTunnelCredentials(String tunnelId, String tunnelName, String hostname, String secret) {
        prefs.edit()
                .putString(KEY_TUNNEL_ID, tunnelId)
                .putString(KEY_TUNNEL_NAME, tunnelName)
                .putString(KEY_HOSTNAME, hostname)
                .putString(KEY_SECRET, secret)
                .apply();

        File cloudflaredDir = getCloudflaredDir();
        if (!cloudflaredDir.exists()) {
            cloudflaredDir.mkdirs();
        }

        File credsFile = new File(cloudflaredDir, tunnelId + ".json");
        try {
            JSONObject credsJson = new JSONObject();
            credsJson.put("AccountTag", ACCOUNT_TAG);
            credsJson.put("TunnelSecret", secret);
            credsJson.put("TunnelID", tunnelId);
            credsJson.put("TunnelName", tunnelName);

            try (FileOutputStream fos = new FileOutputStream(credsFile)) {
                fos.write(credsJson.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private void generateConfigFile(String tunnelId, String hostname, int port) {
        File cloudflaredDir = getCloudflaredDir();
        if (!cloudflaredDir.exists()) {
            cloudflaredDir.mkdirs();
        }

        File credsFile = new File(cloudflaredDir, tunnelId + ".json");
        File configFile = new File(cloudflaredDir, "config.yml");

        String configContent = "tunnel: " + tunnelId + "\n"
                + "credentials-file: " + credsFile.getAbsolutePath() + "\n"
                + "protocol: http2\n"
                + "\n"
                + "ingress:\n"
                + "  - hostname: " + hostname + "\n"
                + "    service: http://localhost:" + port + "\n"
                + "  - service: http_status:404\n";

        try (FileOutputStream fos = new FileOutputStream(configFile)) {
            fos.write(configContent.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    public void regenerateConfig(int port) {
        String tunnelId = getTunnelId();
        String hostname = getHostname();
        if (tunnelId.isEmpty() || hostname.isEmpty()) {
            return;
        }
        saveLastUsedPort(port);
        generateConfigFile(tunnelId, hostname, port);
    }

    public String getConfigFilePath() {
        return new File(getCloudflaredDir(), "config.yml").getAbsolutePath();
    }

    public String getCloudflaredPath() {
        File binary = new File(getCloudflaredDir(), "cloudflared");
        return binary.getAbsolutePath();
    }

    public boolean isCloudflaredReady() {
        File binary = new File(getCloudflaredDir(), "cloudflared");
        return binary.exists() && binary.canExecute();
    }

    public void ensureCloudflared(DownloadCallback callback) {
        if (isCloudflaredReady()) {
            callback.onDownloadComplete(getCloudflaredPath());
            return;
        }
        downloadCloudflared(callback);
    }

    private void downloadCloudflared(DownloadCallback callback) {
        new Thread(() -> {
            try {
                File dir = getCloudflaredDir();
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                File dest = new File(dir, "cloudflared");

                URL url = new URL(CLOUDFLARED_DOWNLOAD_URL);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(120000);
                conn.setInstanceFollowRedirects(true);
                HttpURLConnection.setFollowRedirects(true);

                int responseCode = conn.getResponseCode();
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    try (InputStream is = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(dest)) {
                        byte[] buffer = new byte[8192];
                        int length;
                        while ((length = is.read(buffer)) > 0) {
                            fos.write(buffer, 0, length);
                        }
                    }
                    dest.setExecutable(true, false);
                    dest.setReadable(true, false);
                    mainHandler.post(() -> callback.onDownloadComplete(dest.getAbsolutePath()));
                } else {
                    mainHandler.post(() -> callback.onDownloadFailed("下载失败，HTTP状态码: " + responseCode));
                }
                conn.disconnect();
            } catch (Exception e) {
                mainHandler.post(() -> callback.onDownloadFailed("下载cloudflared失败: " + e.getMessage()));
            }
        }).start();
    }

    public String getCloudflaredDirPath() {
        return getCloudflaredDir().getAbsolutePath();
    }

    private File getCloudflaredDir() {
        return new File(context.getFilesDir(), "cloudflared");
    }

    public boolean hasTunnelCredentials() {
        return prefs.contains(KEY_TUNNEL_ID) && !prefs.getString(KEY_TUNNEL_ID, "").isEmpty();
    }

    public TunnelInfo getTunnelInfo() {
        return new TunnelInfo(
                getTunnelId(),
                getTunnelName(),
                getHostname(),
                getSecret()
        );
    }

    public String getTunnelId() {
        return prefs.getString(KEY_TUNNEL_ID, "");
    }

    public String getTunnelName() {
        return prefs.getString(KEY_TUNNEL_NAME, "");
    }

    public String getHostname() {
        return prefs.getString(KEY_HOSTNAME, "");
    }

    public String getSecret() {
        return prefs.getString(KEY_SECRET, "");
    }

    public void clearCredentials() {
        prefs.edit().clear().apply();
        File cloudflaredDir = getCloudflaredDir();
        if (cloudflaredDir.exists()) {
            deleteRecursive(cloudflaredDir);
        }
    }

    private void deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        file.delete();
    }

    private int getLastUsedPort() {
        return prefs.getInt("last_port", 8080);
    }

    public void saveLastUsedPort(int port) {
        prefs.edit().putInt("last_port", port).apply();
    }
}
