package com.cfd;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.cfd.databinding.ActivityMainBinding;

public class MainActivity extends AppCompatActivity {

    private ActivityMainBinding binding;
    private TunnelManager tunnelManager;
    private boolean tunnelRunning = false;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (!isGranted) {
                    Toast.makeText(this, R.string.notification_permission_denied, Toast.LENGTH_LONG).show();
                }
            });

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String status = intent.getStringExtra(TunnelService.EXTRA_STATUS);
            String message = intent.getStringExtra(TunnelService.EXTRA_MESSAGE);
            if (status == null || message == null) return;

            runOnUiThread(() -> {
                binding.tvStatus.setText(message);

                switch (status) {
                    case TunnelService.STATUS_CONNECTING:
                        setButtonsEnabled(false);
                        break;
                    case TunnelService.STATUS_CONNECTED:
                        tunnelRunning = true;
                        setButtonsEnabled(true);
                        break;
                    case TunnelService.STATUS_ERROR:
                        tunnelRunning = false;
                        setButtonsEnabled(true);
                        break;
                    case TunnelService.STATUS_STOPPED:
                        tunnelRunning = false;
                        setButtonsEnabled(true);
                        break;
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        tunnelManager = new TunnelManager(this);

        requestNotificationPermission();

        binding.btnApplyTunnel.setOnClickListener(v -> applyTunnel());
        binding.btnQuickTunnel.setOnClickListener(v -> quickTunnel());
        binding.btnStopTunnel.setOnClickListener(v -> stopTunnel());
        binding.btnCopyDomain.setOnClickListener(v -> copyDomain());

        restoreSavedTunnelInfo();
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(TunnelService.ACTION_STATUS_UPDATE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(statusReceiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(statusReceiver);
        } catch (Exception ignored) {
        }
        binding = null;
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
    }

    private void restoreSavedTunnelInfo() {
        if (tunnelManager.hasTunnelCredentials()) {
            TunnelManager.TunnelInfo info = tunnelManager.getTunnelInfo();
            binding.tvTunnelId.setText(info.tunnelId);
            binding.tvTunnelName.setText(info.tunnelName);
            binding.tvSecret.setText(info.secret);
            binding.tvHostname.setText(info.hostname);
            binding.tvDomain.setText(info.hostname);
        }
    }

    private void applyTunnel() {
        int port = validatePort();
        if (port == -1) return;

        binding.tvStatus.setText(R.string.applying_tunnel);
        binding.btnApplyTunnel.setEnabled(false);
        binding.btnQuickTunnel.setEnabled(false);

        tunnelManager.saveLastUsedPort(port);

        tunnelManager.createTunnel(new TunnelManager.TunnelCallback() {
            @Override
            public void onSuccess(String tunnelId, String hostname, String secret) {
                runOnUiThread(() -> {
                    TunnelManager.TunnelInfo info = tunnelManager.getTunnelInfo();
                    binding.tvTunnelId.setText(info.tunnelId);
                    binding.tvTunnelName.setText(info.tunnelName);
                    binding.tvSecret.setText(info.secret);
                    binding.tvHostname.setText(info.hostname);
                    binding.tvDomain.setText(info.hostname);
                    binding.tvStatus.setText(R.string.tunnel_created);
                    setButtonsEnabled(true);

                    showScreenshotReminderDialog(info);
                });
            }

            @Override
            public void onFailure(String error) {
                runOnUiThread(() -> {
                    binding.tvStatus.setText(getString(R.string.tunnel_failed, error));
                    setButtonsEnabled(true);
                });
            }
        });
    }

    private void quickTunnel() {
        int port = validatePort();
        if (port == -1) return;

        if (!tunnelManager.isCloudflaredReady()) {
            binding.tvStatus.setText(R.string.downloading_cloudflared);
            setButtonsEnabled(false);
            tunnelManager.ensureCloudflared(new TunnelManager.DownloadCallback() {
                @Override
                public void onDownloadComplete(String path) {
                    runOnUiThread(() -> {
                        binding.tvStatus.setText(R.string.cloudflared_ready);
                        proceedWithTunnel(port);
                    });
                }

                @Override
                public void onDownloadFailed(String error) {
                    runOnUiThread(() -> {
                        binding.tvStatus.setText(getString(R.string.download_failed, error));
                        setButtonsEnabled(true);
                    });
                }
            });
        } else {
            proceedWithTunnel(port);
        }
    }

    private void proceedWithTunnel(int port) {
        if (tunnelManager.hasTunnelCredentials()) {
            binding.tvStatus.setText(R.string.tunnel_already_exists);
            tunnelManager.regenerateConfig(port);
            startNamedTunnelService(port);
        } else {
            binding.tvStatus.setText(R.string.tunnel_applying_and_starting);
            setButtonsEnabled(false);

            tunnelManager.saveLastUsedPort(port);

            tunnelManager.createTunnel(new TunnelManager.TunnelCallback() {
                @Override
                public void onSuccess(String tunnelId, String hostname, String secret) {
                    runOnUiThread(() -> {
                        TunnelManager.TunnelInfo info = tunnelManager.getTunnelInfo();
                        binding.tvTunnelId.setText(info.tunnelId);
                        binding.tvTunnelName.setText(info.tunnelName);
                        binding.tvSecret.setText(info.secret);
                        binding.tvHostname.setText(info.hostname);
                        binding.tvDomain.setText(info.hostname);

                        showScreenshotReminderDialog(info);

                        startNamedTunnelService(port);
                    });
                }

                @Override
                public void onFailure(String error) {
                    runOnUiThread(() -> {
                        binding.tvStatus.setText(getString(R.string.tunnel_failed, error));
                        setButtonsEnabled(true);
                    });
                }
            });
        }
    }

    private void stopTunnel() {
        binding.tvStatus.setText(R.string.status_stopping);
        setButtonsEnabled(false);

        Intent serviceIntent = new Intent(this, TunnelService.class);
        serviceIntent.putExtra("action", "stop");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }

    private void startNamedTunnelService(int port) {
        setButtonsEnabled(false);
        binding.tvStatus.setText(R.string.starting_tunnel);

        Intent serviceIntent = new Intent(this, TunnelService.class);
        serviceIntent.putExtra("port", port);
        serviceIntent.putExtra("mode", "named");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }

    private void copyDomain() {
        String domain = binding.tvDomain.getText().toString();
        if (domain.isEmpty() || getString(R.string.no_domain_yet).equals(domain)) {
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText("domain", domain);
        clipboard.setPrimaryClip(clip);
        Toast.makeText(this, R.string.domain_copied, Toast.LENGTH_SHORT).show();
    }

    private void showScreenshotReminderDialog(TunnelManager.TunnelInfo info) {
        new AlertDialog.Builder(this)
                .setTitle("截图保存")
                .setMessage(getString(R.string.screenshot_reminder)
                        + "\n\n隧道ID: " + info.tunnelId
                        + "\n隧道名称: " + info.tunnelName
                        + "\n域名: " + info.hostname
                        + "\n密钥: " + info.secret)
                .setPositiveButton("我知道了", null)
                .setCancelable(false)
                .show();
    }

    private int validatePort() {
        String portStr = binding.etLocalPort.getText().toString().trim();
        if (portStr.isEmpty()) {
            Toast.makeText(this, R.string.please_input_port, Toast.LENGTH_SHORT).show();
            return -1;
        }

        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            Toast.makeText(this, R.string.invalid_port, Toast.LENGTH_SHORT).show();
            return -1;
        }

        if (port < 1 || port > 65535) {
            Toast.makeText(this, R.string.invalid_port_range, Toast.LENGTH_SHORT).show();
            return -1;
        }

        return port;
    }

    private void setButtonsEnabled(boolean enabled) {
        binding.btnApplyTunnel.setEnabled(enabled);
        binding.btnQuickTunnel.setEnabled(enabled);
    }
}
