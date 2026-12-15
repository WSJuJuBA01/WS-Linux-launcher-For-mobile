
package ws.linux;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    private static final int C_BG = 0xFF0D111B;
    private static final int C_CARD = 0xFF171E2B;
    private static final int C_TEXT = 0xFFF4F6FC;
    private static final int C_MUTED = 0xFF9AA7BD;
    private static final int C_ACCENT = 0xFF718FFF;
    private static final int C_GREEN = 0xFF74D99A;
    private static final int C_ORANGE = 0xFFFFC875;
    private static final int C_RED = 0xFFFF7777;

    private static final Distro[] DISTROS = {
        new Distro(
            "debian",
            "Debian 13 · Trixie",
            "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz",
            "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918"
        ),
        new Distro(
            "ubuntu",
            "Ubuntu 24.04 LTS",
            "https://github.com/termux/proot-distro/releases/download/v4.18.0/ubuntu-noble-aarch64-pd-v4.18.0.tar.xz",
            "91acaa786b8e2fbba56a9fd0f8a1188cee482b5c7baeed707b29ddaa9a294daa"
        ),
        new Distro(
            "archlinux",
            "Arch Linux ARM",
            "https://github.com/termux/proot-distro/releases/download/v4.29.0/archlinux-aarch64-pd-v4.29.0.tar.xz",
            "08d74365213e647c558e561b0a2a7afb6fa3dfe345a1994c62ccac5af1a1cdc6"
        )
    };

    private final ArrayList<LinuxEnv> environments = new ArrayList<>();
    private final ConcurrentHashMap<String, AtomicBoolean> jobs = new ConcurrentHashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout frame;
    private ScrollView scroll;
    private LinearLayout list;
    private TextView emptyText;
    private TextView globalStatus;

    private static class Distro {
        final String alias, title, url, sha256;

        Distro(String alias, String title, String url, String sha256) {
            this.alias = alias;
            this.title = title;
            this.url = url;
            this.sha256 = sha256;
        }
    }

    private static class LinuxEnv {
        String id, name, distro, distroTitle;
        String state = "queued";
        String statusText = "Ожидает установки";
        int progress;
        long downloaded;
        long totalBytes = -1;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("engine", "proot");
            o.put("id", id);
            o.put("name", name);
            o.put("distro", distro);
            o.put("distroTitle", distroTitle);
            o.put("state", state);
            o.put("statusText", statusText);
            o.put("progress", progress);
            o.put("downloaded", downloaded);
            o.put("totalBytes", totalBytes);
            return o;
        }

        static LinuxEnv fromJson(JSONObject o) throws Exception {
            if (!"proot".equals(o.optString("engine"))) return null;
            LinuxEnv e = new LinuxEnv();
            e.id = o.getString("id");
            e.name = o.optString("name", "Linux");
            e.distro = o.optString("distro", "debian");
            e.distroTitle = o.optString("distroTitle", e.distro);
            e.state = o.optString("state", "ready");
            e.statusText = o.optString("statusText", "Готово");
            e.progress = o.optInt("progress", 100);
            e.downloaded = o.optLong("downloaded", 0);
            e.totalBytes = o.optLong("totalBytes", -1);
            return e;
        }
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        loadEnvironments();
        buildHome();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshEnvironments();
    }

    private void buildHome() {
        frame = new FrameLayout(this);
        frame.setBackgroundColor(C_BG);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(28), dp(20), dp(110));
        scroll.addView(content);

        content.addView(text("WS Linux", 30, C_TEXT, true));
        addTop(content, text("Linux-окружения · PRoot", 14, C_MUTED, false), 3);

        globalStatus = text(
            "Создайте Linux-систему. Rootfs будет загружен автоматически.",
            12, 0xFFB7C7E8, false
        );
        addTop(content, globalStatus, 18);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        addTop(content, list, 16);

        emptyText = text(
            "Создайте Linux в «+».\n\nЗдесь появятся ваши Debian, Ubuntu или Arch.",
            16, C_MUTED, false
        );
        emptyText.setGravity(Gravity.CENTER);
        list.addView(emptyText, new LinearLayout.LayoutParams(-1, dp(360)));

        frame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        TextView fab = new TextView(this);
        fab.setText("+");
        fab.setTextSize(34);
        fab.setTextColor(Color.WHITE);
        fab.setGravity(Gravity.CENTER);
        fab.setElevation(dp(8));

        GradientDrawable fabBg = new GradientDrawable();
        fabBg.setShape(GradientDrawable.OVAL);
        fabBg.setColor(C_ACCENT);
        fab.setBackground(fabBg);
        fab.setOnClickListener(v -> showCreateDialog());

        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(
            dp(64), dp(64), Gravity.BOTTOM | Gravity.RIGHT
        );
        fp.setMargins(0, 0, dp(22), dp(22));
        frame.addView(fab, fp);

        setContentView(frame);
        refreshEnvironments();
    }

    private void showCreateDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(12));

        box.addView(text("Название окружения", 13, C_MUTED, true));

        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText("Linux " + (environments.size() + 1));
        name.setHint("Например, Debian рабочий");
        box.addView(name, fullWidth());

        addTop(box, text("Дистрибутив · ARM64", 13, C_MUTED, true), 14);

        Spinner spinner = new Spinner(this);
        String[] names = new String[DISTROS.length];
        for (int i = 0; i < DISTROS.length; i++) names[i] = DISTROS[i].title;

        spinner.setAdapter(new ArrayAdapter<>(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            names
        ));
        box.addView(spinner, fullWidth());

        addTop(box, text(
            "Будет загружен минимальный rootfs. Интернет понадобится для установки и обновления пакетов.",
            12, C_MUTED, false
        ), 12);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("Создать Linux")
            .setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Создать", null)
            .create();

        dialog.setOnShowListener(d ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String entered = name.getText().toString().trim();
                if (entered.isEmpty()) entered = "Linux";

                Distro distro = DISTROS[spinner.getSelectedItemPosition()];

                LinuxEnv env = new LinuxEnv();
                env.id = UUID.randomUUID().toString();
                env.name = entered;
                env.distro = distro.alias;
                env.distroTitle = distro.title;
                env.state = "queued";
                env.statusText = "Окружение создано · подготовка rootfs…";

                environments.add(env);
                saveEnvironments();
                refreshEnvironments();
                dialog.dismiss();
                startInstall(env, distro);
            })
        );

        dialog.show();
    }

    private void startInstall(LinuxEnv env, Distro distro) {
        AtomicBoolean cancel = new AtomicBoolean(false);
        jobs.put(env.id, cancel);

        env.state = "downloading";
        env.progress = 0;
        env.downloaded = 0;
        env.totalBytes = -1;
        env.statusText = "Скачивание Linux rootfs…";
        saveEnvironments();
        refreshEnvironments();

        new Thread(() -> {
            HttpURLConnection connection = null;
            File archive = null;

            try {
                File dir = envDir(env);
                if (!dir.exists() && !dir.mkdirs())
                    throw new IOException("Не удалось создать каталог окружения");

                File rootfs = new File(dir, "rootfs");
                if (rootfs.exists()) deleteTree(rootfs);

                archive = new File(dir, "rootfs.tar.xz.part");
                if (archive.exists()) archive.delete();

                connection = (HttpURLConnection) new URL(distro.url).openConnection();
                connection.setInstanceFollowRedirects(true);
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(60000);
                connection.setRequestProperty("User-Agent", "WS-Linux-PRoot/3.0 Android");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.connect();

                int code = connection.getResponseCode();
                if (code < 200 || code >= 300)
                    throw new IOException("HTTP " + code);

                long total = connection.getContentLengthLong();
                long copied = 0;
                long lastUiBytes = 0;
                long lastUiTime = System.currentTimeMillis();

                try (InputStream in = new BufferedInputStream(connection.getInputStream());
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(archive))) {

                    byte[] buffer = new byte[256 * 1024];
                    int n;

                    while ((n = in.read(buffer)) != -1) {
                        if (cancel.get()) throw new IOException("Загрузка отменена");

                        out.write(buffer, 0, n);
                        copied += n;

                        long now = System.currentTimeMillis();
                        if (copied - lastUiBytes >= 1024 * 1024 || now - lastUiTime > 700) {
                            final long done = copied;
                            final long full = total;

                            handler.post(() -> {
                                if (!environments.contains(env)) return;

                                env.downloaded = done;
                                env.totalBytes = full;
                                env.progress = full > 0
                                    ? (int) Math.min(94, done * 94L / full)
                                    : -1;

                                env.statusText = full > 0
                                    ? "Скачивание rootfs · " + (done * 100L / full)
                                        + "% · " + formatBytes(done)
                                    : "Скачивание rootfs · " + formatBytes(done);

                                refreshEnvironments();
                            });

                            lastUiBytes = copied;
                            lastUiTime = now;
                        }
                    }
                    out.flush();
                }

                if (cancel.get()) throw new IOException("Загрузка отменена");

                String actualHash = sha256(archive);
                if (!actualHash.equalsIgnoreCase(distro.sha256))
                    throw new IOException("SHA-256 не совпал. Архив повреждён или изменился.");

                env.state = "extracting";
                env.progress = 96;
                env.statusText = "Проверка завершена · распаковываю Linux rootfs…";
                saveEnvironments();
                handler.post(this::refreshEnvironments);

                extractRootfs(archive, rootfs, distro.alias, cancel);

                if (!hasRootShell(rootfs))
                    throw new IOException("В архиве не найден /bin/sh. Rootfs не прошёл проверку.");

                archive.delete();

                env.state = "ready";
                env.progress = 100;
                env.downloaded = copied;
                env.totalBytes = total;
                env.statusText = "Linux установлен · ARM64 · готов к запуску";

                saveEnvironments();
                handler.post(this::refreshEnvironments);

            } catch (Exception e) {
                if (archive != null) archive.delete();

                env.state = "error";
                env.progress = 0;
                env.statusText = "Ошибка установки: " + safeMessage(e);
                saveEnvironments();

                handler.post(() -> {
                    setGlobalStatus("Не удалось установить " + env.distroTitle
                        + ". Проверь соединение и попробуй повторить.");
                    refreshEnvironments();
                });

            } finally {
                if (connection != null) connection.disconnect();
                jobs.remove(env.id);
            }
        }, "WSLinux-Rootfs-Install").start();
    }

    private void extractRootfs(
        File archive,
        File destination,
        String alias,
        AtomicBoolean cancel
    ) throws Exception {

        if (destination.exists()) deleteTree(destination);
        if (!destination.mkdirs() && !destination.isDirectory())
            throw new IOException("Не удалось создать rootfs");

        String prefix = "installed-rootfs/" + alias + "/";
        String rootCanonical = destination.getCanonicalPath() + File.separator;
        ArrayList<FileMode> directoryModes = new ArrayList<>();

        try (InputStream fileIn = new BufferedInputStream(new FileInputStream(archive));
             XZCompressorInputStream xzIn = new XZCompressorInputStream(fileIn);
             TarArchiveInputStream tar = new TarArchiveInputStream(xzIn)) {

            TarArchiveEntry entry;
            byte[] buffer = new byte[128 * 1024];

            while ((entry = tar.getNextTarEntry()) != null) {
                if (cancel.get()) throw new IOException("Распаковка отменена");

                String entryName = entry.getName().replace('\\', '/');
                while (entryName.startsWith("./"))
                    entryName = entryName.substring(2);

                if (!entryName.startsWith(prefix)) continue;

                String relative = entryName.substring(prefix.length());
                if (relative.isEmpty()) continue;

                File out = new File(destination, relative);
                String canonical = out.getCanonicalPath();

                if (!canonical.startsWith(rootCanonical))
                    throw new IOException("Небезопасный путь в архиве: " + relative);

                if (entry.isDirectory()) {
                    if (!out.exists() && !out.mkdirs())
                        throw new IOException("Не удалось создать каталог: " + relative);
                    directoryModes.add(new FileMode(out, entry.getMode()));
                    continue;
                }

                File parent = out.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs())
                    throw new IOException("Не удалось создать каталог: " + parent);

                if (entry.isSymbolicLink()) {
                    if (out.exists() || Files.isSymbolicLink(out.toPath()))
                        Files.delete(out.toPath());

                    Path linkTarget = Paths.get(entry.getLinkName());
                    Files.createSymbolicLink(out.toPath(), linkTarget);
                    continue;
                }

                if (entry.isLink()) {
                    String linkName = entry.getLinkName().replace('\\', '/');
                    if (linkName.startsWith(prefix))
                        linkName = linkName.substring(prefix.length());

                    while (linkName.startsWith("./"))
                        linkName = linkName.substring(2);

                    File hardTarget = new File(destination, linkName);
                    if (hardTarget.exists()) {
                        if (out.exists()) out.delete();
                        try {
                            Files.createLink(out.toPath(), hardTarget.toPath());
                        } catch (Exception ignored) {
                            Files.copy(hardTarget.toPath(), out.toPath());
                        }
                    }
                    continue;
                }

                if (entry.isFile()) {
                    try (OutputStream outStream =
                             new BufferedOutputStream(new FileOutputStream(out))) {
                        int n;
                        while ((n = tar.read(buffer)) != -1)
                            outStream.write(buffer, 0, n);
                    }
                    chmod(out, entry.getMode());
                }
            }
        }

        for (FileMode item : directoryModes)
            chmod(item.file, item.mode);

        chmod(destination, 0755);
    }

    private static class FileMode {
        final File file;
        final int mode;

        FileMode(File file, int mode) {
            this.file = file;
            this.mode = mode;
        }
    }

    private void chmod(File file, int mode) {
        try {
            android.system.Os.chmod(file.getAbsolutePath(), mode & 0777);
        } catch (Exception ignored) {
            file.setExecutable((mode & 0111) != 0, false);
            file.setReadable((mode & 0444) != 0, false);
            file.setWritable((mode & 0222) != 0, false);
        }
    }

    private String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");

        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[256 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1)
                digest.update(buffer, 0, n);
        }

        StringBuilder out = new StringBuilder();
        for (byte b : digest.digest())
            out.append(String.format(Locale.US, "%02x", b & 0xff));

        return out.toString();
    }

    private boolean hasRootShell(File rootfs) {
        try {
            return Files.exists(new File(rootfs, "bin/sh").toPath(), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(new File(rootfs, "usr/bin/bash").toPath(), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(new File(rootfs, "bin/bash").toPath(), LinkOption.NOFOLLOW_LINKS);
        } catch (Exception ignored) {
            return false;
        }
    }

    private void refreshEnvironments() {
        if (list == null) return;

        int oldScroll = scroll == null ? 0 : scroll.getScrollY();
        list.removeAllViews();

        if (environments.isEmpty()) {
            emptyText.setVisibility(View.VISIBLE);
            list.addView(emptyText, new LinearLayout.LayoutParams(-1, dp(360)));
        } else {
            emptyText.setVisibility(View.GONE);
            for (LinuxEnv env : new ArrayList<>(environments))
                addEnvironmentCard(env);
        }

        if (scroll != null)
            scroll.post(() -> scroll.scrollTo(0, oldScroll));
    }

    private void addEnvironmentCard(LinuxEnv env) {
        LinearLayout card = card();

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.bottomMargin = dp(12);
        list.addView(card, cp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        card.addView(titleRow);

        titleRow.addView(text(env.name, 18, C_TEXT, true),
            new LinearLayout.LayoutParams(0, -2, 1));
        titleRow.addView(text("ARM64", 11, C_ACCENT, true));

        addTop(card, text(env.distroTitle, 13, C_MUTED, false), 5);
        addTop(card, text("PRoot · Linux userland · Android kernel", 11, C_MUTED, false), 4);

        int statusColor = "ready".equals(env.state) ? C_GREEN
            : "error".equals(env.state) ? C_RED : C_ORANGE;

        TextView status = text(env.statusText, 12, statusColor, false);
        status.setLineSpacing(dp(2), 1f);
        addTop(card, status, 10);

        if ("downloading".equals(env.state)) {
            ProgressBar p = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal
            );
            p.setMax(100);
            p.setIndeterminate(env.progress < 0);
            if (env.progress >= 0) p.setProgress(env.progress);
            addTop(card, p, 7);

        } else if ("extracting".equals(env.state)) {
            ProgressBar p = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal
            );
            p.setIndeterminate(true);
            addTop(card, p, 7);

        } else if ("ready".equals(env.state)) {
            ProgressBar p = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal
            );
            p.setMax(100);
            p.setProgress(100);
            addTop(card, p, 7);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        addTop(card, actions, 12);

        Button action = button(actionLabel(env));
        actions.addView(action, new LinearLayout.LayoutParams(0, dp(46), 1));
        action.setEnabled("ready".equals(env.state) || "error".equals(env.state));

        action.setOnClickListener(v -> {
            if ("ready".equals(env.state)) launchEnvironment(env);
            else startInstall(env, findDistro(env.distro));
        });

        Button delete = button("Удалить");
        LinearLayout.LayoutParams delp = new LinearLayout.LayoutParams(dp(94), dp(46));
        delp.leftMargin = dp(7);
        actions.addView(delete, delp);
        delete.setOnClickListener(v -> confirmDelete(env));

        if ("downloading".equals(env.state) || "extracting".equals(env.state)) {
            Button cancel = button("Отмена");
            LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(dp(86), dp(46));
            xp.leftMargin = dp(7);
            actions.addView(cancel, xp);
            cancel.setOnClickListener(v -> {
                AtomicBoolean flag = jobs.get(env.id);
                if (flag != null) flag.set(true);
            });
        }
    }

    private String actionLabel(LinuxEnv env) {
        if ("ready".equals(env.state)) return "▶ Запустить Linux";
        if ("error".equals(env.state)) return "Повторить установку";
        if ("downloading".equals(env.state)) return "Скачивается…";
        if ("extracting".equals(env.state)) return "Распаковка…";
        return "Подготовка…";
    }

    private void launchEnvironment(LinuxEnv env) {
        File proot = new File(getApplicationInfo().nativeLibraryDir, "libproot.so");
        File loader = new File(getApplicationInfo().nativeLibraryDir, "libproot-loader.so");
        File rootfs = new File(envDir(env), "rootfs");

        if (!proot.isFile() || !loader.isFile()) {
            Toast.makeText(this,
                "PRoot не найден в APK. Проверь сборку PRoot в GitHub Actions.",
                Toast.LENGTH_LONG).show();
            return;
        }

        if (!hasRootShell(rootfs)) {
            Toast.makeText(this,
                "Rootfs повреждён. Удали окружение и установи заново.",
                Toast.LENGTH_LONG).show();
            return;
        }

        Intent intent = new Intent(this, ProotActivity.class);
        intent.putExtra("rootfs", rootfs.getAbsolutePath());
        intent.putExtra("proot", proot.getAbsolutePath());
        intent.putExtra("loader", loader.getAbsolutePath());
        intent.putExtra("name", env.name);
        intent.putExtra("distro", env.distro);
        intent.putExtra("envId", env.id);
        startActivity(intent);
    }

    private void confirmDelete(LinuxEnv env) {
        new AlertDialog.Builder(this)
            .setMessage("Удалить Linux-окружение «" + env.name
                + "» вместе со всеми файлами и установленными программами?")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить", (d, w) -> {
                AtomicBoolean flag = jobs.get(env.id);
                if (flag != null) flag.set(true);

                environments.remove(env);
                saveEnvironments();
                refreshEnvironments();

                new Thread(() -> deleteTree(envDir(env))).start();
            })
            .show();
    }

    private void loadEnvironments() {
        environments.clear();

        String raw = getPreferences(0).getString("proot_envs", "[]");

        try {
            JSONArray array = new JSONArray(raw);

            for (int i = 0; i < array.length(); i++) {
                LinuxEnv env = LinuxEnv.fromJson(array.getJSONObject(i));
                if (env == null) continue;

                if ("downloading".equals(env.state)
                    || "extracting".equals(env.state)
                    || "queued".equals(env.state)) {
                    env.state = "error";
                    env.progress = 0;
                    env.statusText = "Установка была прервана. Нажми «Повторить установку».";
                }

                environments.add(env);
            }

        } catch (Exception e) {
            Toast.makeText(this,
                "Не удалось прочитать список Linux-окружений: " + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
    }

    private void saveEnvironments() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::saveEnvironments);
            return;
        }

        try {
            JSONArray array = new JSONArray();
            for (LinuxEnv env : environments)
                array.put(env.toJson());

            getPreferences(0).edit()
                .putString("proot_envs", array.toString())
                .apply();

        } catch (Exception ignored) {}
    }

    private Distro findDistro(String alias) {
        for (Distro distro : DISTROS)
            if (distro.alias.equals(alias)) return distro;

        return DISTROS[0];
    }

    private File envDir(LinuxEnv env) {
        return new File(new File(getFilesDir(), "linux-envs"), env.id);
    }

    private void deleteTree(File file) {
        if (file == null || !file.exists()) return;

        if (file.isDirectory() && !Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null)
                for (File child : children) deleteTree(child);
        }

        file.delete();
    }

    private String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty()
            ? e.getClass().getSimpleName() : message;
    }

    private String formatBytes(long bytes) {
        if (bytes < 0) return "размер неизвестен";

        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1024)
            return String.format(Locale.US, "%.2f ГБ", mb / 1024.0);

        return String.format(Locale.US, "%.0f МБ", mb);
    }

    private void setGlobalStatus(String message) {
        if (globalStatus != null) globalStatus.setText(message);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(15), dp(16), dp(15));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(18));
        c.setBackground(bg);

        return c;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);

        if (bold)
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);

        return view;
    }

    private Button button(String value) {
        Button b = new Button(this);
        b.setText(value);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setMinHeight(dp(44));
        b.setBackgroundTintList(ColorStateList.valueOf(0xFF293650));
        return b;
    }

    private LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private void addTop(LinearLayout parent, View child, int topDp) {
        LinearLayout.LayoutParams params =
            new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(topDp);
        parent.addView(child, params);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
