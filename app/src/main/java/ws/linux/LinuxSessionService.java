
package ws.linux;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.LocalServerSocket;
import android.net.Network;
import android.net.LocalSocket;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.OutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

public class LinuxSessionService extends Service {

    public static final String ACTION_START = "ws.linux.session.START";
    public static final String ACTION_STOP = "ws.linux.session.STOP";
    public static final String ACTION_CHANGED = "ws.linux.session.CHANGED";

    private static final String CHANNEL_ID = "ws_linux_session";
    private static final int NOTIFICATION_ID = 3201;

    public interface OutputListener {
        void onOutput(String data);
        void onSessionStopped(int exitCode);
    }

    public class LocalBinder extends Binder {
        public LinuxSessionService getService() {
            return LinuxSessionService.this;
        }
    }

    private final IBinder binder = new LocalBinder();

    private final Handler mainHandler =
        new Handler(Looper.getMainLooper());

    private final CopyOnWriteArrayList<OutputListener> listeners =
        new CopyOnWriteArrayList<>();

    private final StringBuilder outputTail = new StringBuilder();
    private final Object inputLock = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(false);

    private volatile Process process;
    private volatile OutputStream processInput;
    private volatile LocalSocket controlSocket;
    private volatile LocalServerSocket controlServer;

    private volatile boolean running;
    private volatile boolean launching;

    private volatile Intent pendingStart;
    private volatile String environmentId = "";
    private volatile String environmentName = "Linux";

    private volatile PowerManager.WakeLock wakeLock;

    public static void startSession(Context context, LinuxStore.Env env) {
        Intent i = new Intent(context, LinuxSessionService.class)
            .setAction(ACTION_START)
            .putExtra("id", env.id)
            .putExtra("name", env.name)
            .putExtra("distro", env.distro);

        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    public static void stopSession(Context context) {
        Intent i = new Intent(context, LinuxSessionService.class)
            .setAction(ACTION_STOP);

        context.startService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;

        String action = intent.getAction();

        if (ACTION_STOP.equals(action)) {
            pendingStart = null;
            stopSessionInternal();
            return START_NOT_STICKY;
        }

        if (!ACTION_START.equals(action)) {
            return START_NOT_STICKY;
        }

        String requestedId = intent.getStringExtra("id");

        if (running || launching) {
            if (requestedId != null
                && requestedId.equals(environmentId)) {
                return START_NOT_STICKY;
            }

            // При переключении дистрибутива сначала завершаем
            // старую сессию, затем запускаем новую.
            pendingStart = new Intent(intent);
            stopSessionInternal();
            return START_NOT_STICKY;
        }

        launchFromIntent(intent);
        return START_NOT_STICKY;
    }

    private void launchFromIntent(Intent intent) {
        environmentId = intent.getStringExtra("id");
        environmentName = intent.getStringExtra("name");

        if (environmentId == null) environmentId = "";
        if (environmentName == null) environmentName = "Linux";

        stopping.set(false);
        launching = true;

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Запускаю Linux…")
        );

        acquireWakeLock();

        final String id = environmentId;
        final String name = environmentName;
        final String distro = intent.getStringExtra("distro");

        new Thread(
            () -> runSession(id, name, distro),
            "WSLinux-PRoot-Session"
        ).start();
    }

    private void runSession(String id, String name, String distro) {
        int exitCode = -1;

        try {
            File rootfs = new File(
                new File(
                    new File(getFilesDir(), "linux-envs"),
                    id
                ),
                "rootfs"
            );

            if (!rootfs.isDirectory()) {
                throw new IllegalStateException(
                    "Rootfs не найден: " + rootfs
                );
            }

            if (!new File(rootfs, "bin/sh").exists()
                && !new File(rootfs, "usr/bin/bash").exists()) {

                throw new IllegalStateException(
                    "В rootfs отсутствует shell"
                );
            }

            writeResolverConfig(rootfs);

            String nativeDir = getApplicationInfo().nativeLibraryDir;

            File proot = new File(nativeDir, "libproot.so");
            File loader = new File(nativeDir, "libproot-loader.so");
            File ptyRunner = new File(nativeDir, "libwspty.so");

            if (!proot.isFile()) {
                throw new IllegalStateException(
                    "Не найден PRoot: " + proot
                );
            }

            if (!loader.isFile()) {
                throw new IllegalStateException(
                    "Не найден PRoot loader: " + loader
                );
            }

            if (!ptyRunner.isFile()) {
                throw new IllegalStateException(
                    "Не найден PTY runner: " + ptyRunner
                );
            }

            proot.setExecutable(true, false);
            loader.setExecutable(true, false);
            ptyRunner.setExecutable(true, false);

            File temp = new File(
                getCacheDir(),
                "proot-tmp-" + id
            );

            if (!temp.exists() && !temp.mkdirs()) {
                throw new IllegalStateException(
                    "Не удалось создать временную папку"
                );
            }

            String socketName = "wspty_" + id.replace("-", "");

            controlServer = new LocalServerSocket(socketName);

            if (stopping.get()) {
                throw new InterruptedException(
                    "Запуск Linux отменён"
                );
            }

            List<String> command = new ArrayList<>();

            command.add(ptyRunner.getAbsolutePath());
            command.add(socketName);
            command.add(proot.getAbsolutePath());

            command.add("--kill-on-exit");
            command.add("--link2symlink");
            command.add("--sysvipc");
            command.add("-0");
            command.add("-r");
            command.add(rootfs.getAbsolutePath());

            addBind(command, "/dev");
            addBind(command, "/proc");
            addBind(command, "/sys");

            command.add("-w");
            command.add("/root");

            command.add("/bin/bash");
            command.add("--login");
            command.add("-i");

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);

            Map<String, String> env = builder.environment();

            env.put("PROOT_LOADER", loader.getAbsolutePath());
            env.put("PROOT_NO_SECCOMP", "1");
            env.put("PROOT_TMP_DIR", temp.getAbsolutePath());

            env.put("TERM", "xterm-256color");
            env.put("COLORTERM", "truecolor");

            env.put("LANG", "C.UTF-8");
            env.put("LC_ALL", "C.UTF-8");

            env.put("HOME", "/root");
            env.put("USER", "root");
            env.put("LOGNAME", "root");
            env.put("SHELL", "/bin/bash");

            env.put(
                "PATH",
                "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            );

            File pidFile = new File(
                getFilesDir(),
                "ws-linux-session-" + id + ".pid"
            );

            if (pidFile.exists()) pidFile.delete();

            env.put(
                "WS_PTY_PID_FILE",
                pidFile.getAbsolutePath()
            );

            process = builder.start();

            if (stopping.get()) {
                process.destroy();

                throw new InterruptedException(
                    "Запуск Linux отменён"
                );
            }

            processInput = new BufferedOutputStream(
                process.getOutputStream()
            );

            // PTY runner подключается к Android LocalServerSocket.
            // accept выполняется отдельно, чтобы не зависнуть навсегда,
            // если нативный процесс завершился с ошибкой.

            CountDownLatch controlAccepted = new CountDownLatch(1);
            AtomicReference<LocalSocket> acceptedSocket =
                new AtomicReference<>();

            Thread acceptThread = new Thread(() -> {
                try {
                    acceptedSocket.set(controlServer.accept());
                } catch (Exception ignored) {
                } finally {
                    controlAccepted.countDown();
                }
            }, "WSLinux-PTY-Control-Accept");

            acceptThread.start();

            long acceptDeadline =
                System.currentTimeMillis() + 16000L;

            while (!controlAccepted.await(
                250,
                java.util.concurrent.TimeUnit.MILLISECONDS
            )) {
                if (stopping.get()) {
                    throw new InterruptedException(
                        "Запуск Linux отменён"
                    );
                }

                if (process == null || !process.isAlive()) {
                    throw new java.io.IOException(
                        "PTY runner завершился до подключения к управляющему каналу"
                    );
                }

                if (System.currentTimeMillis() > acceptDeadline) {
                    throw new java.io.IOException(
                        "PTY runner не подключился к управляющему каналу за 16 секунд"
                    );
                }
            }

            controlSocket = acceptedSocket.get();

            if (controlSocket == null) {
                throw new java.io.IOException(
                    "Не удалось создать управляющий канал PTY"
                );
            }

            controlSocket.setSoTimeout(0);

            long helperPid = readPidFile(pidFile);

            if (helperPid <= 0) {
                throw new IllegalStateException(
                    "PTY runner не записал PID"
                );
            }

            running = true;

            LinuxStore.setSession(
                this,
                id,
                helperPid,
                true
            );

            broadcastState();

            updateNotification(
                "Linux работает в фоне · " + name
            );

            Thread outputThread = new Thread(
                () -> readOutput(process),
                "WSLinux-PTY-Output"
            );

            outputThread.start();

            exitCode = process.waitFor();

            try {
                outputThread.join(1200);
            } catch (InterruptedException ignored) {}

        } catch (Exception e) {
            emitOutput(
                "\r\n[WS Linux] Не удалось запустить PRoot: "
                    + e.getMessage()
                    + "\r\n"
            );

        } finally {
            running = false;
            launching = false;

            LinuxStore.setSession(this, "", -1, false);

            closeQuietly(controlSocket);
            closeQuietly(controlServer);
            closeQuietly(processInput);

            Process unfinished = process;

            if (unfinished != null && unfinished.isAlive()) {
                try {
                    unfinished.destroyForcibly();
                } catch (Exception ignored) {}
            }

            controlSocket = null;
            controlServer = null;
            processInput = null;
            process = null;

            new File(
                getFilesDir(),
                "ws-linux-session-" + id + ".pid"
            ).delete();

            releaseWakeLock();
            broadcastState();

            final int result = exitCode;

            for (OutputListener listener : listeners) {
                mainHandler.post(
                    () -> listener.onSessionStopped(result)
                );
            }

            Intent next = pendingStart;
            pendingStart = null;

            if (next != null) {
                launchFromIntent(next);
            } else {
                stopForeground(true);
                stopSelf();
            }
        }
    }

    private void readOutput(Process child) {
        // InputStreamReader сохраняет UTF-8 символы, даже когда
        // многобайтовая последовательность разделяется между чтениями.
        try (
            Reader reader = new InputStreamReader(
                new BufferedInputStream(child.getInputStream()),
                StandardCharsets.UTF_8
            )
        ) {
            char[] buffer = new char[4096];
            int count;

            while ((count = reader.read(buffer)) != -1) {
                emitOutput(new String(buffer, 0, count));
            }

        } catch (Exception e) {
            if (!stopping.get()) {
                emitOutput(
                    "\r\n[PTY output error: "
                        + e.getMessage()
                        + "]\r\n"
                );
            }
        }
    }

    private void emitOutput(String value) {
        synchronized (outputTail) {
            outputTail.append(value);

            if (outputTail.length() > 50000) {
                outputTail.delete(
                    0,
                    outputTail.length() - 35000
                );
            }
        }

        for (OutputListener listener : listeners) {
            mainHandler.post(() -> listener.onOutput(value));
        }
    }

    public void setListener(OutputListener listener) {
        listeners.clear();

        if (listener == null) return;

        listeners.add(listener);

        final String replay;

        synchronized (outputTail) {
            replay = outputTail.toString();
        }

        if (!replay.isEmpty()) {
            mainHandler.post(() -> listener.onOutput(replay));
        }
    }

    public void clearListener(OutputListener listener) {
        if (listener != null) listeners.remove(listener);
    }

    public boolean isRunning() {
        return running;
    }

    public String getEnvironmentId() {
        return environmentId;
    }

    public void write(String data) {
        if (!running || data == null) return;

        synchronized (inputLock) {
            try {
                if (processInput != null) {
                    processInput.write(
                        data.getBytes(StandardCharsets.UTF_8)
                    );

                    processInput.flush();
                }

            } catch (Exception e) {
                emitOutput(
                    "\r\n[PTY input error: "
                        + e.getMessage()
                        + "]\r\n"
                );
            }
        }
    }

    public void resize(int columns, int rows) {
        if (columns < 10 || rows < 5) return;

        LocalSocket socket = controlSocket;
        if (socket == null) return;

        try {
            OutputStream out = socket.getOutputStream();

            int safeCols = Math.min(columns, 250);
            int safeRows = Math.min(rows, 120);

            byte[] message = new byte[] {
                'W',
                (byte) (safeRows & 0xff),
                (byte) ((safeRows >> 8) & 0xff),
                (byte) (safeCols & 0xff),
                (byte) ((safeCols >> 8) & 0xff)
            };

            synchronized (socket) {
                out.write(message);
                out.flush();
            }

        } catch (Exception ignored) {}
    }

    private long readPidFile(File pidFile) {
        for (int attempt = 0; attempt < 30; attempt++) {
            try {
                if (pidFile.isFile()) {
                    String value = new String(
                        java.nio.file.Files.readAllBytes(
                            pidFile.toPath()
                        ),
                        java.nio.charset.StandardCharsets.UTF_8
                    ).trim();

                    long pid = Long.parseLong(value);

                    if (pid > 0) return pid;
                }

            } catch (Exception ignored) {}

            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {}
        }

        return -1;
    }

    private void writeResolverConfig(File rootfs) {
        try {
            File etc = new File(rootfs, "etc");

            if (!etc.exists()) etc.mkdirs();

            File resolv = new File(etc, "resolv.conf");

            if (java.nio.file.Files.isSymbolicLink(resolv.toPath())) {
                java.nio.file.Files.delete(resolv.toPath());
            }

            StringBuilder contents = new StringBuilder();

            ConnectivityManager cm = (ConnectivityManager)
                getSystemService(CONNECTIVITY_SERVICE);

            if (cm != null) {
                Network network = cm.getActiveNetwork();

                LinkProperties properties = network == null
                    ? null
                    : cm.getLinkProperties(network);

                if (properties != null) {
                    for (java.net.InetAddress dns : properties.getDnsServers()) {
                        contents.append("nameserver ")
                            .append(dns.getHostAddress())
                            .append('\n');
                    }
                }
            }

            if (contents.length() == 0) {
                contents.append(
                    "nameserver 1.1.1.1\nnameserver 8.8.8.8\n"
                );
            }

            try (
                java.io.FileOutputStream out =
                    new java.io.FileOutputStream(resolv, false)
            ) {
                out.write(
                    contents.toString().getBytes(StandardCharsets.UTF_8)
                );

                out.flush();
            }

            try {
                android.system.Os.chmod(
                    resolv.getAbsolutePath(),
                    0644
                );
            } catch (Exception ignored) {}

        } catch (Exception ignored) {
            // При ошибке оставляем оригинальный resolv.conf дистрибутива.
        }
    }

    private void addBind(List<String> command, String path) {
        if (new File(path).exists()) {
            command.add("-b");
            command.add(path);
        }
    }

    private void stopSessionInternal() {
        stopping.set(true);

        Process p = process;

        if (p != null) {
            try {
                p.destroy();
            } catch (Exception ignored) {}

            new Thread(() -> {
                try {
                    if (!p.waitFor(
                        1500,
                        java.util.concurrent.TimeUnit.MILLISECONDS
                    )) {
                        p.destroyForcibly();
                    }
                } catch (Exception ignored) {}

            }, "WSLinux-Stop-Session").start();
        }

        closeQuietly(controlSocket);
        closeQuietly(controlServer);

        if (pendingStart == null) {
            stopForeground(true);
        }

        releaseWakeLock();

        if (!running && !launching) {
            stopSelf();
        }
    }

    private Notification buildNotification(String status) {
        Intent open = new Intent(this, MainActivity.class)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
            );

        PendingIntent openPending = PendingIntent.getActivity(
            this,
            3201,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stop = new Intent(
            this,
            LinuxSessionService.class
        ).setAction(ACTION_STOP);

        PendingIntent stopPending = PendingIntent.getService(
            this,
            3202,
            stop,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE
        );

        return new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("WS Linux · " + environmentName)
            .setContentText(status)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                new Notification.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Остановить Linux",
                    stopPending
                ).build()
            )
            .build();
    }

    private void updateNotification(String status) {
        NotificationManager nm = (NotificationManager)
            getSystemService(NOTIFICATION_SERVICE);

        if (nm != null) {
            nm.notify(
                NOTIFICATION_ID,
                buildNotification(status)
            );
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Работающий Linux",
                NotificationManager.IMPORTANCE_LOW
            );

            channel.setDescription(
                "Уведомление о запущенном Linux-окружении"
            );

            NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);

            nm.createNotificationChannel(channel);
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager)
                getSystemService(POWER_SERVICE);

            if (pm != null) {
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "WSLinux:Session"
                );

                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(8L * 60L * 60L * 1000L);
            }

        } catch (Exception ignored) {}
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}

        wakeLock = null;
    }

    private void broadcastState() {
        Intent i = new Intent(ACTION_CHANGED)
            .setPackage(getPackageName());

        i.putExtra("id", environmentId);
        i.putExtra("running", running);

        sendBroadcast(i);
    }

    private void closeQuietly(Object value) {
        try {
            if (value instanceof LocalSocket) {
                ((LocalSocket) value).close();

            } else if (value instanceof LocalServerSocket) {
                ((LocalServerSocket) value).close();

            } else if (value instanceof OutputStream) {
                ((OutputStream) value).close();
            }

        } catch (Exception ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Сессия намеренно остаётся работающей после закрытия задачи приложения.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (process != null && process.isAlive()) {
            stopSessionInternal();
        }

        releaseWakeLock();
        super.onDestroy();
    }
}
