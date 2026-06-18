package com.cfd;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TermuxRunner {

    public interface OutputCallback {
        void onOutput(String line);
        void onError(String line);
        void onCompleted(int exitCode);
    }

    private final ExecutorService executor;
    private Process currentProcess;

    public TermuxRunner() {
        this.executor = Executors.newFixedThreadPool(2);
    }

    public void execute(String command, OutputCallback callback) {
        execute(command, null, callback);
    }

    public void execute(String command, Map<String, String> envVars, OutputCallback callback) {
        executor.execute(() -> {
            try {
                ProcessBuilder pb = new ProcessBuilder("sh", "-c", command);
                pb.redirectErrorStream(false);
                if (envVars != null) {
                    pb.environment().putAll(envVars);
                }
                currentProcess = pb.start();

                Thread outputThread = new Thread(() -> {
                    try {
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(currentProcess.getInputStream()));
                        String line;
                        while ((line = reader.readLine()) != null) {
                            callback.onOutput(line);
                        }
                        reader.close();
                    } catch (Exception e) {
                        callback.onError(e.getMessage());
                    }
                });

                Thread errorThread = new Thread(() -> {
                    try {
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(currentProcess.getErrorStream()));
                        String line;
                        while ((line = reader.readLine()) != null) {
                            callback.onError(line);
                        }
                        reader.close();
                    } catch (Exception e) {
                        callback.onError(e.getMessage());
                    }
                });

                outputThread.start();
                errorThread.start();

                int exitCode = currentProcess.waitFor();

                outputThread.join(3000);
                errorThread.join(3000);

                callback.onCompleted(exitCode);
            } catch (Exception e) {
                callback.onError(e.getMessage());
                callback.onCompleted(-1);
            }
        });
    }

    public void executeSync(String command, OutputCallback callback) {
        executeSync(command, null, callback);
    }

    public void executeSync(String command, Map<String, String> envVars, OutputCallback callback) {
        try {
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", command);
            pb.redirectErrorStream(false);
            if (envVars != null) {
                pb.environment().putAll(envVars);
            }
            currentProcess = pb.start();

            BufferedReader outputReader = new BufferedReader(
                    new InputStreamReader(currentProcess.getInputStream()));
            String line;
            while ((line = outputReader.readLine()) != null) {
                callback.onOutput(line);
            }
            outputReader.close();

            BufferedReader errorReader = new BufferedReader(
                    new InputStreamReader(currentProcess.getErrorStream()));
            while ((line = errorReader.readLine()) != null) {
                callback.onError(line);
            }
            errorReader.close();

            int exitCode = currentProcess.waitFor();
            callback.onCompleted(exitCode);
        } catch (Exception e) {
            callback.onError(e.getMessage());
            callback.onCompleted(-1);
        }
    }

    public boolean isRunning() {
        if (currentProcess == null) {
            return false;
        }
        try {
            currentProcess.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    public void stop() {
        if (currentProcess != null) {
            currentProcess.destroy();
        }
    }

    public void destroy() {
        stop();
        executor.shutdownNow();
    }
}
