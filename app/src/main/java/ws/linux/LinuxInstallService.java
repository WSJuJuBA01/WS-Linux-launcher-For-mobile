
package ws.linux;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.system.Os;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class LinuxInstallService extends Service {

    public static final String ACTION_START = "ws.linux.install.START";
    public static final String ACTION_CANCEL = "ws.linux.install.CANCEL";
    public static final String ACTION_UPDATED = "ws.linux.install.UPDATED";

    private static final String CHANNEL_ID = "ws_linux_install";
    private static final int NOTIFICATION_ID = 3101;

    private final ExecutorService executor =
        Executors.newSingleThreadExecutor();

    private final AtomicInteger pendingJobs =
        new AtomicInteger(0);

    private final ConcurrentHashMap<String, AtomicBoolean> cancellation =
        new ConcurrentHashMap<>();

    private PowerManager.WakeLock wakeLock;
    private NotificationManager notificationManager;

    public static void startInstall(Context context, LinuxStore.Env env) {
        Intent i = new Intent(context, LinuxInstallService.class)
            .setAction(ACTION_START)
            .putExtra("id", env.id)
            .putExtra("name", env.name)
            .putExtra("distro", env.distro)
            .putExtra("distroTitle", env.distroTitle)
            .putExtra("url", env.url)
            .putExtra("sha256", env.sha256);

        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    public static void cancelInstall(Context context, String id) {
        Intent i = new Intent(context, LinuxInstallService.class)
            .setAction(ACTION_CANCEL)
            .putExtra("id", id);

        context.startService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();

        notificationManager = (NotificationManager)
            getSystemService(NOTIFICATION_SERVICE);

        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        String action = intent.getAction();

        if (ACTION_CANCEL.equals(action)) {
            String id = intent.getStringExtra("id");
            AtomicBoolean flag = cancellation.get(id);

            if (flag != null) flag.set(true);

            // Не останавливаем службу, если устанавливается другая система.
            if (pendingJobs.get() == 0) finishIfIdle(startId);

            return START_NOT_STICKY;
        }

        if (!ACTION_START.equals(action)) {
            return START_NOT_STICKY;
        }

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Подготовка установки Linux…", 0, true)
        );

        LinuxStore.setInstallerActive(this, true);
        acquireWakeLock();

        final String id = intent.getStringExtra("id");
        final String name = intent.getStringExtra("name");
        final String distro = intent.getStringExtra("distro");
        final String distroTitle = intent.getStringExtra("distroTitle");
        final String url = intent.getStringExtra("url");
        final String sha256 = intent.getStringExtra("sha256");

        if (id == null || url == null || sha256 == null) {
            finishIfIdle(startId);
            return START_NOT_STICKY;
        }

        AtomicBoolean cancel = new AtomicBoolean(false);
        cancellation.put(id, cancel);
        pendingJobs.incrementAndGet();

        executor.execute(() -> {
            try {
                install(
                    id,
                    name,
                    distro,
                    distroTitle,
                    url,
                    sha256,
                    cancel
                );

            } finally {
                cancellation.remove(id);

                if (pendingJobs.decrementAndGet() == 0) {
                    LinuxStore.setInstallerActive(this, false);
                    stopForeground(true);
                    releaseWakeLock();
                    stopSelf();
                }
            }
        });

        return START_NOT_STICKY;
    }

    private void install(
        String id,
        String name,
        String distro,
        String distroTitle,
        String url,
        String expectedSha,
        AtomicBoolean cancel
    ) {
        LinuxStore.Env env = LinuxStore.find(this, id);

        if (env == null) env = new LinuxStore.Env();

        env.id = id;
        env.name = name == null ? "Linux" : name;
        env.distro = distro == null ? "debian" : distro;
        env.distroTitle = distroTitle == null ? env.distro : distroTitle;
        env.url = url;
        env.sha256 = expectedSha;
        env.state = "downloading";
        env.progress = 0;
        env.downloaded = 0;
        env.totalBytes = -1;
        env.status = "Загрузка " + env.distroTitle + "…";

        saveAndNotify(
            env,
            "Скачивание " + env.distroTitle + "…",
            0,
            true
        );

        HttpURLConnection connection = null;
        File archive = null;

        try {
            File environmentDir = new File(
                new File(getFilesDir(), "linux-envs"),
                id
            );

            if (!environmentDir.exists() && !environmentDir.mkdirs()) {
                throw new IOException(
                    "Не удалось создать каталог окружения"
                );
            }

            File rootfs = new File(environmentDir, "rootfs");
            File part = new File(environmentDir, "rootfs.tar.xz.part");

            archive = part;

            if (part.exists() && !part.delete()) {
                throw new IOException(
                    "Не удалось удалить старый частичный архив"
                );
            }

            connection = (HttpURLConnection)
                new URL(url).openConnection();

            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(60000);
            connection.setRequestProperty(
                "User-Agent",
                "WS-Linux-Android/4.0"
            );
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.connect();

            int code = connection.getResponseCode();

            if (code < 200 || code >= 300) {
                throw new IOException(
                    "Сервер ответил HTTP " + code
                );
            }

            long total = connection.getContentLengthLong();
            long copied = 0;
            long lastUpdate = 0;

            try (
                InputStream in = new BufferedInputStream(
                    connection.getInputStream()
                );

                OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(part)
                )
            ) {
                byte[] buffer = new byte[256 * 1024];
                int count;

                while ((count = in.read(buffer)) != -1) {
                    checkCancelled(cancel);

                    out.write(buffer, 0, count);
                    copied += count;

                    long now = System.currentTimeMillis();

                    if (now - lastUpdate >= 650) {
                        lastUpdate = now;

                        int progress = total > 0
                            ? (int) Math.min(93, copied * 93L / total)
                            : -1;

                        env.progress = progress;
                        env.downloaded = copied;
                        env.totalBytes = total;

                        env.status = total > 0
                            ? "Скачивание rootfs · "
                                + (copied * 100L / total)
                                + "% · "
                                + formatBytes(copied)
                            : "Скачивание rootfs · "
                                + formatBytes(copied);

                        saveAndNotify(
                            env,
                            env.status,
                            progress,
                            false
                        );
                    }
                }

                out.flush();
            }

            checkCancelled(cancel);

            env.status = "Проверяю контрольную сумму архива…";
            env.state = "verifying";
            env.progress = 94;

            saveAndNotify(env, env.status, 94, false);

            String actualSha = sha256(part);

            if (!actualSha.equalsIgnoreCase(expectedSha)) {
                throw new IOException(
                    "SHA-256 не совпал. Архив повреждён или изменился."
                );
            }

            env.state = "extracting";
            env.progress = 96;
            env.status = "Распаковываю Linux rootfs…";

            saveAndNotify(env, env.status, -1, true);

            extractRootfs(part, rootfs, distro, cancel);
            checkCancelled(cancel);

            if (!new File(rootfs, "bin/sh").exists()
                && !new File(rootfs, "usr/bin/bash").exists()) {

                throw new IOException(
                    "В архиве не найдена оболочка /bin/sh или bash"
                );
            }

            part.delete();

            env.state = "ready";
            env.progress = 100;
            env.downloaded = copied;
            env.totalBytes = total;
            env.status =
                "Linux установлен · PRoot · ARM64 · готов к запуску";

            saveAndNotify(env, env.status, 100, false);

        } catch (Exception e) {
            if (archive != null && archive.exists() && cancel.get()) {
                archive.delete();
            }

            env.state = "error";
            env.progress = 0;

            env.status = cancel.get()
                ? "Установка отменена. Нажми «Повторить», чтобы начать заново."
                : "Ошибка установки: " + safeMessage(e);

            saveAndNotify(env, env.status, 0, false);

        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void extractRootfs(
        File archive,
        File destination,
        String alias,
        AtomicBoolean cancel
    ) throws Exception {

        deleteTree(destination);

        if (!destination.mkdirs() && !destination.isDirectory()) {
            throw new IOException("Не удалось создать rootfs");
        }

        ArrayList<DirectoryMode> directories = new ArrayList<>();
        ArrayList<HardLink> hardLinks = new ArrayList<>();

        byte[] buffer = new byte[128 * 1024];

        try (
            InputStream file = new BufferedInputStream(
                new FileInputStream(archive)
            );

            XZCompressorInputStream xz =
                new XZCompressorInputStream(file);

            TarArchiveInputStream tar =
                new TarArchiveInputStream(xz)
        ) {
            TarArchiveEntry entry;

            while ((entry = tar.getNextTarEntry()) != null) {
                checkCancelled(cancel);

                String relative = relativePath(
                    entry.getName(),
                    alias
                );

                if (relative.isEmpty()) continue;

                relative = relative.replace('\\', '/');

                while (relative.startsWith("./")) {
                    relative = relative.substring(2);
                }

                while (relative.startsWith("/")) {
                    relative = relative.substring(1);
                }

                if (relative.isEmpty() || relative.equals(".")) continue;

                Path destinationPath = destination.toPath()
                    .toAbsolutePath()
                    .normalize();

                Path outputPath = destinationPath
                    .resolve(relative)
                    .normalize();

                if (!outputPath.startsWith(destinationPath)) {
                    throw new IOException(
                        "Небезопасный путь в архиве: " + relative
                    );
                }

                File output = outputPath.toFile();

                File parent = output.getParentFile();

                if (parent != null
                    && !parent.exists()
                    && !parent.mkdirs()) {

                    throw new IOException(
                        "Не удалось создать каталог " + parent
                    );
                }

                if (entry.isDirectory()) {
                    if (!output.exists() && !output.mkdirs()) {
                        throw new IOException(
                            "Не удалось создать каталог " + relative
                        );
                    }

                    directories.add(
                        new DirectoryMode(output, entry.getMode())
                    );

                    continue;
                }

                if (entry.isSymbolicLink()) {
                    if (output.exists()
                        || Files.isSymbolicLink(output.toPath())) {
                        Files.delete(output.toPath());
                    }

                    // Абсолютная ссылка в Linux rootfs означает путь
                    // внутри гостевой системы, а не Android-хоста.
                    // Пересоздаём её относительной внутри rootfs.
                    Path rawTarget = Paths.get(entry.getLinkName());
                    Path outputParent = output.toPath().getParent();

                    Path guestTarget = rawTarget.isAbsolute()
                        ? destinationPath.resolve(
                            rawTarget.toString().replaceFirst("^/+", "")
                        )
                        : outputParent.resolve(rawTarget);

                    guestTarget = guestTarget.normalize();

                    if (!guestTarget.startsWith(destinationPath)) {
                        throw new IOException(
                            "Символическая ссылка выходит за пределы rootfs: "
                                + relative
                        );
                    }

                    Path storedTarget =
                        outputParent.relativize(guestTarget);

                    Files.createSymbolicLink(
                        output.toPath(),
                        storedTarget
                    );

                    continue;
                }

                if (entry.isLink()) {
                    hardLinks.add(
                        new HardLink(
                            output,
                            relativePath(entry.getLinkName(), alias)
                        )
                    );

                    continue;
                }

                if (entry.isFile()) {
                    try (
                        OutputStream out = new BufferedOutputStream(
                            new FileOutputStream(output)
                        )
                    ) {
                        int n;

                        while ((n = tar.read(buffer)) != -1) {
                            out.write(buffer, 0, n);
                        }
                    }

                    chmod(output, entry.getMode());
                }
            }
        }

        for (HardLink link : hardLinks) {
            checkCancelled(cancel);

            Path rootPath = destination.toPath()
                .toAbsolutePath()
                .normalize();

            Path targetPath = rootPath
                .resolve(link.target)
                .normalize();

            if (!targetPath.startsWith(rootPath)) {
                throw new IOException(
                    "Небезопасная цель жёсткой ссылки: " + link.target
                );
            }

            File target = targetPath.toFile();

            if (!target.exists()) {
                throw new IOException(
                    "Не найдено назначение жёсткой ссылки: " + link.target
                );
            }

            File parent = link.output.getParentFile();

            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            Files.copy(target.toPath(), link.output.toPath());
        }

        for (DirectoryMode d : directories) {
            chmod(d.file, d.mode);
        }

        chmod(destination, 0755);
    }

    private String relativePath(String raw, String alias) {
        if (raw == null) return "";

        String p = raw.replace('\\', '/');

        while (p.startsWith("./")) {
            p = p.substring(2);
        }

        while (p.startsWith("/")) {
            p = p.substring(1);
        }

        String[] prefixes = {
            "installed-rootfs/" + alias + "/",
            "containers/" + alias + "/rootfs/",
            alias + "/rootfs/",
            "rootfs/",
            alias + "/"
        };

        for (String prefix : prefixes) {
            if (p.startsWith(prefix)) {
                return p.substring(prefix.length());
            }
        }

        if (p.equals("installed-rootfs/" + alias)
            || p.equals("containers/" + alias + "/rootfs")
            || p.equals(alias + "/rootfs")
            || p.equals("rootfs")) {
            return "";
        }

        // Старые архивы могут содержать обычное дерево rootfs.
        return p;
    }

    private static class DirectoryMode {
        final File file;
        final int mode;

        DirectoryMode(File file, int mode) {
            this.file = file;
            this.mode = mode;
        }
    }

    private static class HardLink {
        final File output;
        final String target;

        HardLink(File output, String target) {
            this.output = output;
            this.target = target;
        }
    }

    private void chmod(File file, int mode) {
        try {
            Os.chmod(file.getAbsolutePath(), mode & 0777);
        } catch (Exception ignored) {
            file.setExecutable((mode & 0111) != 0, false);
            file.setReadable((mode & 0444) != 0, false);
            file.setWritable((mode & 0222) != 0, false);
        }
    }

    private String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");

        try (
            InputStream in = new BufferedInputStream(
                new FileInputStream(file)
            )
        ) {
            byte[] buffer = new byte[256 * 1024];
            int n;

            while ((n = in.read(buffer)) != -1) {
                digest.update(buffer, 0, n);
            }
        }

        StringBuilder result = new StringBuilder();

        for (byte b : digest.digest()) {
            result.append(
                String.format(Locale.US, "%02x", b & 0xff)
            );
        }

        return result.toString();
    }

    private void saveAndNotify(
        LinuxStore.Env env,
        String text,
        int progress,
        boolean indeterminate
    ) {
        LinuxStore.upsert(this, env);

        Intent update = new Intent(ACTION_UPDATED)
            .setPackage(getPackageName());

        update.putExtra("id", env.id);
        sendBroadcast(update);

        notificationManager.notify(
            NOTIFICATION_ID,
            buildNotification(text, progress, indeterminate)
        );
    }

    private Notification buildNotification(
        String text,
        int progress,
        boolean indeterminate
    ) {
        Intent open = new Intent(this, MainActivity.class)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
            );

        PendingIntent openPending = PendingIntent.getActivity(
            this,
            3101,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder = new Notification.Builder(
            this,
            CHANNEL_ID
        )
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("WS Linux · установка системы")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS);

        if (indeterminate) {
            builder.setProgress(0, 0, true);
        } else if (progress >= 0) {
            builder.setProgress(100, progress, false);
        }

        return builder.build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Установка Linux",
                NotificationManager.IMPORTANCE_LOW
            );

            channel.setDescription("Загрузка и распаковка Linux rootfs");

            notificationManager.createNotificationChannel(channel);
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager)
                getSystemService(POWER_SERVICE);

            if (pm != null) {
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "WSLinux:RootfsInstall"
                );

                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(4L * 60L * 60L * 1000L);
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

    private void finishIfIdle(int startId) {
        if (pendingJobs.get() == 0) {
            LinuxStore.setInstallerActive(this, false);
            stopForeground(true);
            releaseWakeLock();
            stopSelf(startId);
        }
    }

    private void checkCancelled(AtomicBoolean cancel) throws IOException {
        if (cancel.get()) {
            throw new IOException("Установка отменена пользователем");
        }
    }

    private void deleteTree(File file) {
        if (file == null) return;

        boolean exists = file.exists()
            || Files.isSymbolicLink(file.toPath());

        if (!exists) return;

        if (file.isDirectory()
            && !Files.isSymbolicLink(file.toPath())) {

            File[] children = file.listFiles();

            if (children != null) {
                for (File child : children) deleteTree(child);
            }
        }

        file.delete();
    }

    private String formatBytes(long bytes) {
        if (bytes < 0) return "размер неизвестен";

        double mb = bytes / (1024.0 * 1024.0);

        if (mb >= 1024) {
            return String.format(
                Locale.US,
                "%.2f ГБ",
                mb / 1024.0
            );
        }

        return String.format(
            Locale.US,
            "%.0f МБ",
            mb
        );
    }

    private String safeMessage(Exception e) {
        return e.getMessage() == null
            ? e.getClass().getSimpleName()
            : e.getMessage();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        // Если Android уничтожил сервис во время установки, отметим её
        // прерванной, чтобы главный экран не показывал вечную загрузку.
        LinuxStore.setInstallerActive(this, false);
        releaseWakeLock();
        executor.shutdownNow();
        super.onDestroy();
    }
}
