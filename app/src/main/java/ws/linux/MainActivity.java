package ws.linux;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.net.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.compress.archivers.tar.*;
import org.tukaani.xz.XZInputStream;

public class MainActivity extends Activity {
    static final String HOST = "https://images.linuxcontainers.org";

    static final String[][] OS = {
        {"Debian 13", "debian-trixie", "debian;trixie"},
        {"Ubuntu 24.04", "ubuntu-noble", "ubuntu;noble"},
        {"Kali Linux", "kali-current", "kali;current"},
        {"Arch Linux ARM (XFCE)", "archlinux-current", "archlinux;current"},
        {"Debian 13 + KDE Plasma", "debian-trixie-kde", "debian;trixie"}
    };

    static final int[] COLOR = {
        0xFFC2185B,
        0xFFE65100,
        0xFF1565C0,
        0xFF1793D1,
        0xFF6D49A5
    };

    static volatile String status = "Выбери систему";
    static volatile int progress = -1;
    static volatile boolean busy, ready, live, stopped;
    static volatile long since;
    static volatile Process proc;
    static final ArrayDeque<String> log = new ArrayDeque<>();

    final Handler handler = new Handler(Looper.getMainLooper());
    final TextView[] info = new TextView[OS.length];

    TextView head, time, out;
    ProgressBar bar;

    final Runnable tick = new Runnable() {
        public void run() {
            head.setText(status);

            long s = (SystemClock.elapsedRealtime() - since) / 1000;
            boolean working = busy && !live;

            time.setText(
                working
                    ? String.format("прошло %d:%02d", s / 60, s % 60)
                    : ""
            );

            bar.setVisibility(working ? View.VISIBLE : View.GONE);
            bar.setIndeterminate(progress < 0);

            if (progress >= 0) {
                bar.setProgress(progress);
            }

            for (int i = 0; i < OS.length; i++) {
                info[i].setText(
                    new File(dir(OS[i]), ".ok").exists()
                        ? "Установлен · нажми для запуска"
                        : "Нажми, чтобы установить"
                );
            }

            synchronized (log) {
                out.setText(String.join("\n", log));
            }

            if (busy) {
                getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                );
            } else {
                getWindow().clearFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                );
            }

            if (ready) {
                ready = false;
                screen();
            }

            handler.postDelayed(this, 700);
        }
    };

    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(32), dp(20), dp(20));

        text(root, "WS Linux", 30, 0xFFFFFFFF)
            .setTypeface(Typeface.DEFAULT_BOLD);

        text(root, "Linux в кармане, без root", 14, 0xFF8B93A7);

        LinearLayout state = card(root, LinearLayout.VERTICAL);

        head = text(state, "", 16, 0xFFFFFFFF);

        bar = new ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        );

        bar.setProgressTintList(
            ColorStateList.valueOf(0xFF4ADE80)
        );

        bar.setIndeterminateTintList(
            ColorStateList.valueOf(0xFF4ADE80)
        );

        state.addView(
            bar,
            new LinearLayout.LayoutParams(-1, -2)
        );

        time = text(state, "", 12, 0xFF8B93A7);

        for (int i = 0; i < OS.length; i++) {
            final String[] os = OS[i];

            LinearLayout c = card(root, LinearLayout.HORIZONTAL);

            icon(c, new Ico(os[0].charAt(0), COLOR[i]), 48);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(14), 0, 0, 0);

            c.addView(
                col,
                new LinearLayout.LayoutParams(0, -2, 1)
            );

            text(col, os[0], 18, 0xFFFFFFFF);

            info[i] = text(col, "", 12, 0xFF8B93A7);

            ImageView trash = icon(
                c,
                new Ico('t', 0xFF8B93A7),
                44
            );

            trash.setPadding(
                dp(10),
                dp(10),
                dp(10),
                dp(10)
            );

            trash.setOnClickListener(v -> remove(os));

            c.setOnClickListener(v -> start(os));
        }

        LinearLayout row = new LinearLayout(this);
        root.addView(row);

        action(
            row,
            'm',
            "Экран",
            0xFF60A5FA,
            v -> screen()
        );

        action(
            row,
            's',
            "Стоп",
            0xFFF87171,
            v -> {
                stopped = true;

                if (proc != null) {
                    proc.destroy();
                }
            }
        );

        out = text(root, "", 10, 0xFF6B7280);
        out.setTypeface(Typeface.MONOSPACE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF0F1117);
        scroll.addView(root);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    int dp(int v) {
        return (int) (
            v * getResources().getDisplayMetrics().density
        );
    }

    File dir(String[] os) {
        return new File(
            getFilesDir(),
            "os/" + os[1]
        );
    }

    void screen() {
        startActivity(
            new Intent(this, VmActivity.class)
        );
    }

    TextView text(
        LinearLayout parent,
        String s,
        int size,
        int color
    ) {
        TextView t = new TextView(this);

        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);

        parent.addView(t);

        return t;
    }

    ImageView icon(
        LinearLayout parent,
        Drawable d,
        int size
    ) {
        ImageView v = new ImageView(this);

        v.setImageDrawable(d);

        parent.addView(
            v,
            new LinearLayout.LayoutParams(
                dp(size),
                dp(size)
            )
        );

        return v;
    }

    LinearLayout card(
        LinearLayout parent,
        int orientation
    ) {
        LinearLayout c = new LinearLayout(this);

        c.setOrientation(orientation);
        c.setGravity(Gravity.CENTER_VERTICAL);

        c.setPadding(
            dp(16),
            dp(14),
            dp(16),
            dp(14)
        );

        GradientDrawable g = new GradientDrawable();

        g.setColor(0xFF1B1F2A);
        g.setCornerRadius(dp(18));

        c.setBackground(
            new RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF),
                g,
                null
            )
        );

        LinearLayout.LayoutParams p =
            new LinearLayout.LayoutParams(-1, -2);

        p.setMargins(0, dp(12), 0, 0);

        parent.addView(c, p);

        return c;
    }

    void action(
        LinearLayout row,
        char type,
        String label,
        int color,
        View.OnClickListener click
    ) {
        LinearLayout c = card(
            row,
            LinearLayout.HORIZONTAL
        );

        LinearLayout.LayoutParams p =
            new LinearLayout.LayoutParams(0, -2, 1);

        p.setMargins(
            dp(4),
            dp(12),
            dp(4),
            dp(12)
        );

        c.setLayoutParams(p);
        c.setGravity(Gravity.CENTER);

        icon(c, new Ico(type, color), 24);

        text(c, "  " + label, 16, 0xFFFFFFFF);

        c.setOnClickListener(click);
    }

    static void line(String s) {
        synchronized (log) {
            log.add(s);

            if (log.size() > 12) {
                log.poll();
            }
        }
    }

    void start(String[] os) {
        if (busy) {
            Toast.makeText(
                this,
                "Уже запущено: нажми «Экран» или «Стоп»",
                Toast.LENGTH_SHORT
            ).show();

            return;
        }

        busy = true;
        ready = live = stopped = false;
        progress = -1;

        since = SystemClock.elapsedRealtime();

        synchronized (log) {
            log.clear();
        }

        File dir = dir(os);

        new Thread(() -> {
            try {
                File bin = new File(
                    getFilesDir(),
                    "bin"
                );

                bin.mkdirs();

                for (String f : new String[]{
                    "proot",
                    "loader",
                    "libtalloc.so.2",
                    "libandroid-shmem.so"
                }) {
                    asset(f, new File(bin, f));
                }

                if (!new File(dir, ".ok").exists()) {
                    install(dir, os[2]);
                }

                run(dir);

            } catch (Exception e) {
                status = stopped
                    ? "Остановлено"
                    : "Ошибка: " + e + "\nНажми ещё раз";
            }

            proc = null;
            busy = live = false;

        }).start();
    }

    void remove(String[] os) {
        File dir = dir(os);

        if (busy || !dir.exists()) {
            return;
        }

        new AlertDialog.Builder(this)
            .setMessage(
                "Удалить " + os[0] + " со всеми файлами?"
            )
            .setPositiveButton("Да", (d, w) -> {
                busy = true;
                progress = -1;

                since = SystemClock.elapsedRealtime();
                status = "Удаляю…";

                new Thread(() -> {
                    try {
                        wipe(dir);
                        status = "Удалено";
                    } catch (Exception e) {
                        status = e.toString();
                    }

                    busy = false;

                }).start();
            })
            .setNegativeButton("Нет", null)
            .show();
    }

    void asset(String name, File to) throws IOException {
        to.delete();

        try (
            InputStream in = getAssets().open(name)
        ) {
            Files.copy(in, to.toPath());
        }

        to.setExecutable(true);
    }

    void write(File f, String s) throws IOException {
        f.getParentFile().mkdirs();
        f.delete();

        Files.write(
            f.toPath(),
            s.getBytes("UTF-8")
        );
    }

    void wipe(File d) throws Exception {
        new ProcessBuilder(
            "sh",
            "-c",
            "chmod -R u+rwX \"$0\"; rm -rf \"$0\"",
            d.getPath()
        ).start().waitFor();
    }

    void download(String url, File f) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                long have = f.length();

                HttpURLConnection c =
                    (HttpURLConnection) new URL(url)
                        .openConnection();

                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);

                if (have > 0) {
                    c.setRequestProperty(
                        "Range",
                        "bytes=" + have + "-"
                    );
                }

                int code = c.getResponseCode();

                if (code == 416) {
                    return;
                }

                if (code != 200 && code != 206) {
                    throw new IOException("HTTP " + code);
                }

                boolean resume = code == 206;

                if (!resume) {
                    have = 0;
                }

                long total =
                    have + c.getContentLengthLong();

                long done = have;

                try (
                    InputStream in = c.getInputStream();
                    OutputStream o = new FileOutputStream(f, resume)
                ) {
                    byte[] buf = new byte[65536];

                    for (int k; (k = in.read(buf)) > 0; ) {
                        if (stopped) {
                            throw new InterruptedException();
                        }

                        o.write(buf, 0, k);
                        done += k;

                        if (total > 0) {
                            progress = (int) (
                                done * 100 / total
                            );
                        }

                        status =
                            "Шаг 1/3 · Скачиваю: "
                            + done / 1000000
                            + " МБ";
                    }
                }

                if (done < total) {
                    throw new IOException("обрыв");
                }

                return;

            } catch (IOException e) {
                if (attempt == 5) {
                    throw e;
                }

                status = "Сеть пропала, повторяю…";
                Thread.sleep(3000);
            }
        }
    }

    void install(File dir, String key) throws Exception {
        status = "Шаг 1/3 · Ищу образ…";

        String path = null;

        try (
            BufferedReader r = new BufferedReader(
                new InputStreamReader(
                    new URL(
                        HOST + "/meta/1.0/index-system"
                    ).openStream()
                )
            )
        ) {
            for (
                String s;
                (s = r.readLine()) != null;
            ) {
                if (
                    s.startsWith(key + ";arm64;default;")
                ) {
                    path = s.split(";")[5];
                }
            }
        }

        if (path == null) {
            throw new IOException("образ не найден");
        }

        File tmp = new File(
            getCacheDir(),
            dir.getName() + path.hashCode() + ".xz"
        );

        download(
            HOST + path.replaceAll("/$", "")
                + "/rootfs.tar.xz",
            tmp
        );

        progress = -1;
        status = "Шаг 2/3 · Очищаю старые файлы…";

        wipe(dir);
        dir.mkdirs();

        try {
            extract(tmp, dir);
        } catch (Exception e) {
            if (!stopped) {
                tmp.delete();
            }

            throw e;
        }

        tmp.delete();

        if (!new File(dir, "etc/passwd").exists()) {
            throw new IOException("распаковка не удалась");
        }

        new File(dir, ".ok").createNewFile();
    }

    void extract(File tmp, File dir) throws Exception {
        long size = tmp.length();

        List<TarArchiveEntry> links =
            new ArrayList<>();

        byte[] buf = new byte[65536];

        int count = 0;

        try (
            FileInputStream raw = new FileInputStream(tmp);
            TarArchiveInputStream tar =
                new TarArchiveInputStream(
                    new XZInputStream(
                        new BufferedInputStream(raw, 65536)
                    )
                )
        ) {
            for (
                TarArchiveEntry e;
                (e = tar.getNextTarEntry()) != null;
            ) {
                if (stopped) {
                    throw new InterruptedException();
                }

                String name = e.getName();

                if (
                    name.contains("..")
                    || name.startsWith("dev/")
                    || name.startsWith("./dev/")
                ) {
                    continue;
                }

                File f = new File(dir, name);

                progress = (int) (
                    raw.getChannel().position() * 100 / size
                );

                status =
                    "Шаг 2/3 · Распаковываю: "
                    + progress
                    + "% ("
                    + ++count
                    + " файлов)";

                if (e.isDirectory()) {
                    f.mkdirs();

                    Os.chmod(
                        f.getPath(),
                        (e.getMode() & 07777) | 0700
                    );

                    continue;
                }

                f.getParentFile().mkdirs();
                f.delete();

                if (e.isSymbolicLink()) {
                    Os.symlink(
                        e.getLinkName(),
                        f.getPath()
                    );

                } else if (e.isLink()) {
                    links.add(e);

                } else if (e.isFile()) {
                    try (
                        OutputStream o = new FileOutputStream(f)
                    ) {
                        for (
                            int k;
                            (k = tar.read(buf)) > 0;
                        ) {
                            o.write(buf, 0, k);
                        }
                    }

                    Os.chmod(
                        f.getPath(),
                        (e.getMode() & 07777) | 0600
                    );
                }
            }
        }

        // Android запрещает жёсткие ссылки, поэтому копируем.
        for (TarArchiveEntry e : links) {
            File to = new File(dir, e.getName());

            Files.copy(
                new File(dir, e.getLinkName()).toPath(),
                to.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            );

            Os.chmod(
                to.getPath(),
                (e.getMode() & 07777) | 0600
            );
        }
    }

    void run(File dir) throws Exception {
        progress = -1;
        status = "Шаг 3/3 · Настраиваю, в первый раз долго…";

        StringBuilder dns = new StringBuilder();

        ConnectivityManager cm =
            (ConnectivityManager) getSystemService(
                CONNECTIVITY_SERVICE
            );

        LinkProperties net =
            cm.getLinkProperties(cm.getActiveNetwork());

        if (net != null) {
            for (InetAddress a : net.getDnsServers()) {
                if (a instanceof Inet4Address) {
                    dns.append(
                        "nameserver "
                        + a.getHostAddress()
                        + "\n"
                    );
                }
            }
        }

        dns.append(
            "nameserver 1.1.1.1\n"
            + "nameserver 8.8.8.8\n"
        );

        write(
            new File(dir, "etc/resolv.conf"),
            dns.toString()
        );

        if (!dir.getName().startsWith("archlinux")) {
            write(
                new File(
                    dir,
                    "etc/apt/apt.conf.d/99proot"
                ),
                "APT::Sandbox::User \"root\";\n"
                + "Acquire::Retries \"5\";\n"
            );
        }

        new File(dir, "tmp").mkdirs();
        new File(dir, "usr/local/bin").mkdirs();

        String desktopScript = "desktop";

        if (
            dir.getName().equals("archlinux-current")
        ) {
            desktopScript = "desktop-arch";

        } else if (
            dir.getName().equals("debian-trixie-kde")
        ) {
            desktopScript = "desktop-kde";
        }

        asset(
            desktopScript,
            new File(dir, "usr/local/bin/desktop")
        );

        String r = dir.getPath();
        String bin = getFilesDir() + "/bin";

        ProcessBuilder pb = new ProcessBuilder(
            bin + "/proot",
            "--link2symlink",
            "--kill-on-exit",
            "--sysvipc",
            "-0",
            "-r",
            r,
            "-b",
            "/dev",
            "-b",
            "/proc",
            "-b",
            "/sys",
            "-b",
            r + "/tmp:/dev/shm",
            "-w",
            "/root",
            "/usr/bin/env",
            "-i",
            "HOME=/root",
            "TERM=dumb",
            "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "/bin/sh",
            "/usr/local/bin/desktop"
        );

        pb.environment().put(
            "PROOT_LOADER",
            bin + "/loader"
        );

        pb.environment().put(
            "PROOT_TMP_DIR",
            getCacheDir().getPath()
        );

        pb.environment().put(
            "LD_LIBRARY_PATH",
            bin
        );

        pb.redirectErrorStream(true);

        if (stopped) {
            throw new InterruptedException();
        }

        Process p = pb.start();
        proc = p;

        try (
            BufferedReader in = new BufferedReader(
                new InputStreamReader(p.getInputStream())
            )
        ) {
            for (
                String s;
                (s = in.readLine()) != null;
            ) {
                if (s.equals("WSREADY")) {
                    status = "Linux работает";
                    ready = live = true;
                } else {
                    line(s);
                }
            }
        }

        int code = p.waitFor();

        status = code == 0
            ? "Выключено"
            : "Остановилось (код " + code + "). Нажми ещё раз";
    }
            }
