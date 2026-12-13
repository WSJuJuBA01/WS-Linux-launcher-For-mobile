package ws.linux;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.net.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import org.tukaani.xz.XZInputStream;

public class MainActivity extends Activity {
    static final String HOST = "https://images.linuxcontainers.org";
    // кнопка, папка, ключ в каталоге образов
    static final String[][] OS = {
        {"Debian", "debian-trixie", "debian;trixie"},
        {"Ubuntu", "ubuntu-noble", "ubuntu;noble"},
        {"Kali", "kali-current", "kali;current"}
    };
    static volatile String status = "Выбери систему (удержание: удалить)";
    static volatile boolean busy, ready, stopped;
    static volatile Process proc;
    static final ArrayDeque<String> log = new ArrayDeque<>();

    final Handler handler = new Handler(Looper.getMainLooper());
    TextView head, out;

    final Runnable tick = new Runnable() {
        public void run() {
            head.setText(status);
            synchronized (log) { out.setText(String.join("\n", log)); }
            if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (ready) { ready = false; screen(); }
            handler.postDelayed(this, 700);
        }
    };

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 48, 32, 32);
        head = new TextView(this);
        head.setTextSize(18);
        root.addView(head);
        for (String[] os : OS)
            button(root, "▶ " + os[0], v -> start(os))
                .setOnLongClickListener(v -> { remove(os); return true; });
        button(root, "📺 Экран", v -> screen());
        button(root, "⏹ Стоп", v -> { if (proc != null) { stopped = true; proc.destroy(); } });
        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(10);
        root.addView(out);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override protected void onResume() { super.onResume(); handler.post(tick); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(tick); }

    Button button(LinearLayout parent, String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(click);
        parent.addView(b);
        return b;
    }

    void screen() { startActivity(new Intent(this, VmActivity.class)); }

    void start(String[] os) {
        if (busy) {
            Toast.makeText(this, "Уже запущено: жми 📺 или ⏹", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        ready = stopped = false;
        synchronized (log) { log.clear(); }
        File dir = new File(getFilesDir(), "os/" + os[1]);
        new Thread(() -> {
            try {
                File bin = new File(getFilesDir(), "bin");
                bin.mkdirs();
                for (String f : new String[]{"proot", "loader", "libtalloc.so.2", "libandroid-shmem.so"})
                    asset(f, new File(bin, f));
                if (!new File(dir, ".ok").exists()) install(dir, os[2]);
                run(dir);
            } catch (Exception e) {
                status = stopped ? "Остановлено" : "Ошибка: " + e.getMessage() + "\nНажми ещё раз, продолжит";
            }
            proc = null;
            busy = false;
        }).start();
    }

    void remove(String[] os) {
        File dir = new File(getFilesDir(), "os/" + os[1]);
        if (busy || !dir.exists()) return;
        new AlertDialog.Builder(this).setMessage("Удалить " + os[0] + " со всеми файлами?")
            .setPositiveButton("Да", (d, w) -> {
                busy = true;
                status = "Удаляю…";
                new Thread(() -> {
                    try { wipe(dir); status = "Удалено"; }
                    catch (Exception e) { status = e.toString(); }
                    busy = false;
                }).start();
            })
            .setNegativeButton("Нет", null).show();
    }

    ProcessBuilder proot(String... args) {
        String bin = getFilesDir() + "/bin";
        List<String> cmd = new ArrayList<>();
        cmd.add(bin + "/proot");
        Collections.addAll(cmd, args);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("PROOT_LOADER", bin + "/loader");
        pb.environment().put("PROOT_TMP_DIR", getCacheDir().getPath());
        pb.environment().put("LD_LIBRARY_PATH", bin);
        pb.redirectErrorStream(true);
        return pb;
    }

    void asset(String name, File to) throws IOException {
        to.delete();
        try (InputStream in = getAssets().open(name)) { Files.copy(in, to.toPath()); }
        to.setExecutable(true);
    }

    void write(File f, String s) throws IOException {
        f.getParentFile().mkdirs();
        f.delete();
        Files.write(f.toPath(), s.getBytes("UTF-8"));
    }

    void wipe(File d) throws Exception {
        new ProcessBuilder("sh", "-c", "chmod -R u+rwX \"$0\"; rm -rf \"$0\"", d.getPath())
            .start().waitFor();
    }

    void download(String url, File f) throws Exception {
        for (int attempt = 1; ; attempt++) try {
            long have = f.length();
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            int code = c.getResponseCode();
            if (code == 416) return;
            if (code != 200 && code != 206) throw new IOException("HTTP " + code);
            boolean resume = code == 206;
            if (!resume) have = 0;
            long total = have + c.getContentLengthLong(), done = have;
            try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(f, resume)) {
                byte[] buf = new byte[65536];
                for (int k; (k = in.read(buf)) > 0; ) {
                    o.write(buf, 0, k);
                    done += k;
                    status = "Скачиваю: " + done / 1000000 + " МБ";
                }
            }
            if (done < total) throw new IOException("обрыв");
            return;
        } catch (IOException e) {
            if (attempt == 5) throw e;
            status = "Сеть пропала, повторяю…";
            Thread.sleep(3000);
        }
    }

    void install(File dir, String key) throws Exception {
        status = "Ищу образ…";
        String path = null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new URL(HOST + "/meta/1.0/index-system").openStream()))) {
            for (String s; (s = r.readLine()) != null; )
                if (s.startsWith(key + ";arm64;default;")) path = s.split(";")[5];
        }
        if (path == null) throw new IOException("образ не найден");
        File tmp = new File(getCacheDir(), dir.getName() + path.hashCode() + ".xz");
        download(HOST + path.replaceAll("/$", "") + "/rootfs.tar.xz", tmp);

        status = "Распаковываю, пару минут…";
        wipe(dir);
        dir.mkdirs();
        ProcessBuilder pb = proot("--link2symlink", "-0", "/system/bin/tar", "-xf", "-", "-C", dir.getPath());
        pb.redirectOutput(new File(getCacheDir(), "tar.log"));
        Process p = pb.start();
        try (InputStream in = new XZInputStream(new FileInputStream(tmp));
             OutputStream o = p.getOutputStream()) {
            byte[] buf = new byte[65536];
            for (int k; (k = in.read(buf)) > 0; ) o.write(buf, 0, k);
        } catch (IOException e) { e.printStackTrace(); }
        p.waitFor();
        tmp.delete();
        if (!new File(dir, "etc/passwd").exists()) throw new IOException("распаковка не удалась");
        new File(dir, ".ok").createNewFile();
    }

    void run(File dir) throws Exception {
        StringBuilder dns = new StringBuilder();
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        LinkProperties net = cm.getLinkProperties(cm.getActiveNetwork());
        if (net != null)
            for (InetAddress a : net.getDnsServers())
                if (a instanceof Inet4Address) dns.append("nameserver " + a.getHostAddress() + "\n");
        dns.append("nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
        write(new File(dir, "etc/resolv.conf"), dns.toString());
        write(new File(dir, "etc/apt/apt.conf.d/99proot"),
            "APT::Sandbox::User \"root\";\nAcquire::Retries \"5\";\n");
        new File(dir, "tmp").mkdirs();
        new File(dir, "usr/local/bin").mkdirs();
        asset("desktop", new File(dir, "usr/local/bin/desktop"));

        String r = dir.getPath();
        status = "Настраиваю, в первый раз это долго…";
        Process p = proot("--link2symlink", "--kill-on-exit", "--sysvipc", "-0", "-r", r,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", r + "/tmp:/dev/shm", "-w", "/root",
            "/usr/bin/env", "-i", "HOME=/root", "TERM=dumb", "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "/bin/sh", "/usr/local/bin/desktop").start();
        proc = p;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            for (String s; (s = in.readLine()) != null; ) {
                if (s.equals("WSREADY")) {
                    status = "Linux работает ✅";
                    ready = true;
                    continue;
                }
                synchronized (log) {
                    log.add(s);
                    if (log.size() > 14) log.poll();
                }
            }
        }
        int code = p.waitFor();
        status = code == 0 ? "Выключено" : "Остановилось (код " + code + "). Нажми ещё раз";
    }
    }
