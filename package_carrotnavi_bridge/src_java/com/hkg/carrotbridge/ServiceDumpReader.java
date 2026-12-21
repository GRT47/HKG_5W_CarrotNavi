package com.hkg.carrotbridge;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One instance per service, used serially by DumpsysPoller. Never cache navigation data. */
class ServiceDumpReader {
    static final String CLUSTER = "com.hkmc.micom.cluster";
    static final String LOCATION = "location";
    private static final long RETRY_MS = 60000L;
    private static final long TIMEOUT_MS = 200L;

    // Bound both the wait and the number of pending reads if a vendor service hangs.
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1), new ThreadFactory() {
                public Thread newThread(Runnable task) {
                    Thread thread = new Thread(task, "BinderDump");
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private final String service;
    private final int maxLines;
    private long lastFailureMs = -1L;
    private Method checkService;

    ServiceDumpReader(String service, int maxLines) {
        this.service = service;
        this.maxLines = maxLines;
    }

    String read(long nowMs) {
        if (lastFailureMs < 0 || nowMs < lastFailureMs || nowMs - lastFailureMs >= RETRY_MS) {
            try {
                String text = readBinder();
                if (isUsable(text)) {
                    lastFailureMs = -1L;
                    return text;
                }
            } catch (Exception | LinkageError unavailable) {
                // Older firmware may lack the API or deny the dump. Fall back on this very poll.
            }
            lastFailureMs = nowMs;
        }
        return readCommand();
    }

    private boolean isUsable(String text) {
        if (text == null || text.contains("Permission Denial")) return false;
        if (CLUSTER.equals(service)) {
            return text.contains("TBT Trap Info:") && text.contains("TBT Info:")
                    && text.contains("SCC HU P Info:") && text.contains("OffRouteStatus");
        }
        return text.contains("Last Known Locations:") && text.contains("Location[");
    }

    String readCommand() {
        return CarrotBridgeMain.execCommandCapture(new String[]{"/system/bin/dumpsys", service}, maxLines);
    }

    String readBinder() throws Exception {
        BinderDump task = new BinderDump();
        Future<String> result = WORKER.submit(task);
        try {
            return result.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } finally {
            // Interrupt alone may not unblock a pipe read on Android.
            if (result.cancel(true) && task.input != null) task.input.close();
        }
    }

    private final class BinderDump implements Callable<String> {
        volatile InputStream input;

        @Override public String call() throws Exception {
            if (checkService == null) {
                checkService = Class.forName("android.os.ServiceManager").getMethod("checkService", String.class);
            }
            IBinder binder = (IBinder) checkService.invoke(null, service);
            if (binder == null) return "";
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (InputStream reader = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                input = reader;
                // Close the local writer before reading so the service can signal EOF.
                try (ParcelFileDescriptor writer = pipe[1]) {
                    if (Thread.currentThread().isInterrupted()) return "";
                    binder.dumpAsync(writer.getFileDescriptor(), new String[0]);
                }
                return CarrotBridgeMain.readLines(reader, maxLines);
            }
        }
    }
}
