package com.cfd;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.util.HashMap;
import java.util.Map;

public class TunnelService extends Service {

    public static final String ACTION_STATUS_UPDATE = "com.cfd.TUNNEL_STATUS_UPDATE";
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_MESSAGE = "message";

    public static final String STATUS_CONNECTING = "connecting";
    public static final String STATUS_CONNECTED = "connected";
    public static final String STATUS_ERROR = "error";
    public static final String STATUS_STOPPED = "stopped";

    private static final String CHANNEL_ID = "cfd_tunnel_channel";
    private static final int NOTIFICATION_ID = 1;

    private TermuxRunner termuxRunner;
    private TunnelManager tunnelManager;
    private boolean isRunning = false;

    @Override
    public void onCreate() {
        super.onCreate();
        termuxRunner = new TermuxRunner();
        tunnelManager = new TunnelManager(this);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        String action = intent.getStringExtra("action");
        if ("stop".equals(action)) {
            stopTunnel();
            return START_NOT_STICKY;
        }

        int port = intent.getIntExtra("port", 8080);
        String mode = intent.getStringExtra("mode");

        Notification notification = buildNotification(getString(R.string.tunnel_starting));
        startForeground(NOTIFICATION_ID, notification);

        tunnelManager.saveLastUsedPort(port);

        if ("quick".equals(mode)) {
            startQuickTunnel(port);
        } else {
            startNamedTunnel(port);
        }

        return START_STICKY;
    }

    private void startQuickTunnel(int port) {
        tunnelManager.ensureCloudflared(new TunnelManager.DownloadCallback() {
            @Override
            public void onDownloadComplete(String path) {
                String command = path + " tunnel --url http://localhost:" + port;

                Map<String, String> envVars = new HashMap<>();
                envVars.put("HOME", tunnelManager.getCloudflaredDirPath());

                termuxRunner.execute(command, envVars, new TermuxRunner.OutputCallback() {
                    @Override
                    public void onOutput(String line) {
                        if (line.contains("https://")) {
                            String domain = extractDomain(line);
                            if (domain != null) {
                                String msg = getString(R.string.tunnel_running, domain);
                                updateNotification(msg);
                                sendStatusBroadcast(STATUS_CONNECTED, msg);
                            }
                        }
                    }

                    @Override
                    public void onError(String line) {
                        if (line.contains("https://")) {
                            String domain = extractDomain(line);
                            if (domain != null) {
                                String msg = getString(R.string.tunnel_running, domain);
                                updateNotification(msg);
                                sendStatusBroadcast(STATUS_CONNECTED, msg);
                            }
                        } else if (line.contains("Registered tunnel connection")) {
                            String msg = getString(R.string.tunnel_running, tunnelManager.getHostname());
                            updateNotification(msg);
                            sendStatusBroadcast(STATUS_CONNECTED, msg);
                        }
                    }

                    @Override
                    public void onCompleted(int exitCode) {
                        isRunning = false;
                        String msg = getString(R.string.tunnel_stopped);
                        updateNotification(msg);
                        sendStatusBroadcast(STATUS_STOPPED, msg);
                    }
                });

                isRunning = true;
                String msg = getString(R.string.tunnel_connecting, port);
                updateNotification(msg);
                sendStatusBroadcast(STATUS_CONNECTING, msg);
            }

            @Override
            public void onDownloadFailed(String error) {
                sendStatusBroadcast(STATUS_ERROR, error);
                stopSelf();
            }
        });
    }

    private void startNamedTunnel(int port) {
        if (!tunnelManager.hasTunnelCredentials()) {
            String msg = getString(R.string.no_tunnel_credentials);
            updateNotification(msg);
            sendStatusBroadcast(STATUS_ERROR, msg);
            stopSelf();
            return;
        }

        tunnelManager.ensureCloudflared(new TunnelManager.DownloadCallback() {
            @Override
            public void onDownloadComplete(String path) {
                String configPath = tunnelManager.getConfigFilePath();
                String tunnelId = tunnelManager.getTunnelId();
                String command = path + " --no-prechecks --config " + configPath
                        + " tunnel --protocol http2 run " + tunnelId;

                Map<String, String> envVars = new HashMap<>();
                envVars.put("HOME", tunnelManager.getCloudflaredDirPath());

                termuxRunner.execute(command, envVars, new TermuxRunner.OutputCallback() {
                    @Override
                    public void onOutput(String line) {
                        if (line.contains("Registered tunnel connection")) {
                            String msg = getString(R.string.tunnel_running, tunnelManager.getHostname());
                            updateNotification(msg);
                            sendStatusBroadcast(STATUS_CONNECTED, msg);
                        }
                    }

                    @Override
                    public void onError(String line) {
                        if (line.contains("Registered tunnel connection")) {
                            String msg = getString(R.string.tunnel_running, tunnelManager.getHostname());
                            updateNotification(msg);
                            sendStatusBroadcast(STATUS_CONNECTED, msg);
                        } else if (line.contains("error") || line.contains("Error") || line.contains("ERR")) {
                            sendStatusBroadcast(STATUS_ERROR, line);
                        }
                    }

                    @Override
                    public void onCompleted(int exitCode) {
                        isRunning = false;
                        String msg = getString(R.string.tunnel_stopped);
                        updateNotification(msg);
                        sendStatusBroadcast(STATUS_STOPPED, msg);
                    }
                });

                isRunning = true;
                String msg = getString(R.string.tunnel_connecting, port);
                updateNotification(msg);
                sendStatusBroadcast(STATUS_CONNECTING, msg);
            }

            @Override
            public void onDownloadFailed(String error) {
                sendStatusBroadcast(STATUS_ERROR, error);
                stopSelf();
            }
        });
    }

    private void stopTunnel() {
        if (termuxRunner != null) {
            termuxRunner.stop();
        }
        try {
            Runtime.getRuntime().exec(new String[]{"pkill", "-f", "cloudflared"});
        } catch (Exception ignored) {
        }
        isRunning = false;
        String msg = getString(R.string.status_tunnel_stopped);
        sendStatusBroadcast(STATUS_STOPPED, msg);
        stopForeground(true);
        stopSelf();
    }

    private String extractDomain(String line) {
        int httpsIndex = line.indexOf("https://");
        if (httpsIndex == -1) {
            return null;
        }
        int start = httpsIndex + 8;
        int end = line.indexOf(" ", start);
        if (end == -1) {
            end = line.length();
        }
        return line.substring(start, end).trim();
    }

    private void sendStatusBroadcast(String status, String message) {
        Intent intent = new Intent(ACTION_STATUS_UPDATE);
        intent.putExtra(EXTRA_STATUS, status);
        intent.putExtra(EXTRA_MESSAGE, message);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(getString(R.string.notification_channel_description));
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (termuxRunner != null) {
            termuxRunner.destroy();
        }
        isRunning = false;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
