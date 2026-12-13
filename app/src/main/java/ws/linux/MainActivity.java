package ws.linux;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.text.*;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import org.tukaani.xz.XZInputStream;

public class MainActivity extends Activity {
    static final String HOST = "https://images.linuxcontainers.org";
    final Map<String, String> remote = new HashMap<>();
    final List<String> shown = new ArrayList<>();
    ArrayAdapter<String> adapter;
    EditText search;
    TextView status;
    int filter;
    boolean busy;

    static Map<String, String> env(Context c) {
        String bin = c.getFilesDir() + "/bin";
        Map<String, String> m = new HashMap<>();
        m.put("PROOT_LOADER", bin + "/loader");
        m.put("PROOT_TMP_DIR", c.getCacheDir().getPath());
        m.put("LD_LIBRARY_PATH", bin);
        return m;
    }
    File os(String n) { return new File(getFilesDir(), "os/" + n); }
    boolean installed(String n) { return new File(os(n), ".ok").exists(); }

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this), row = new LinearLayout(this);
        root.setOrientation(1);
        root.setPadding(24, 24, 24, 0);
        status = new TextView(this);
        status.setText("Загружаю список систем…");
        search = new EditText(this);
        search.setHint("Поиск: debian, alpine…");
        search.setSingleLine();
        String[] names = {"Все", "Лёгкие", "Мои"};
        for (int i = 0; i < 3; i++) {
            final int f = i;
            Button x = new Button(this);
            x.setText(names[i]);
            x.setOnClickListener(v -> { filter = f; refresh(); });
            row.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
        }
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        list.setAdapter(adapter);
        root.addView(status);
        root.addView(search);
        root.addView(row);
        root.addView(list);
        setContentView(root);

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) {}
            public void onTextChanged(CharSequence s, int a, int c, int d) { refresh(); }
            public void afterTextChanged(Editable e) {}
        });
        list.setOnItemClickListener((p, v, i, id) -> {
            String n = shown.get(i);
            if (busy) return;
            if (installed(n)) startActivity(new Intent(this, TermActivity.class).putExtra("os", n));
            else confirm("Установить " + n + "?", () -> install(n));
        });
        list.setOnItemLongClickListener((p, v, i, id) -> {
            String n = shown.get(i);
            if (!busy && os(n).exists()) confirm("Удалить " + n + " со всеми файлами?", () -> {
                try { wipe(os(n)); } catch (Exception e) { status.setText(e.toString()); }
                refresh();
            });
            return true;
        });

        try {
            File bin = new File(getFilesDir(), "bin");
            bin.mkdirs();
            for (String f : new String[]{"proot", "loader", "libtalloc.so.2", "libandroid-shmem.so"}) {
                File d = new File(bin, f);
                d.delete();
                try (InputStream in = getAssets().open(f)) { Files.copy(in, d.toPath()); }
                d.setExecutable(true);
            }
        } catch (Exception e) { status.setText(e.toString()); }
        refresh();
        new Thread(this::load).start();
    }

    @Override protected void onResume() { super.onResume(); refresh(); }

    void confirm(String msg, Runnable yes) {
        new AlertDialog.Builder(this).setMessage(msg)
            .setPositiveButton("Да", (d, w) -> yes.run())
            .setNegativeButton("Нет", null).show();
    }

    void load() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new URL(HOST + "/meta/1.0/index-system").openStream()))) {
            Map<String, String> m = new HashMap<>();
            for (String s; (s = r.readLine()) != null; ) {
                String[] p = s.split(";");
                if (p.length > 5 && p[2].equals("arm64") && p[3].equals("default"))
                    m.put(p[0] + "-" + p[1], p[5]);
            }
            runOnUiThread(() -> {
                remote.putAll(m);
                status.setText("Нажми: установить/запустить. Держи: удалить.");
                refresh();
            });
        } catch (Exception e) { say("Нет списка: " + e.getMessage()); }
    }

    void refresh() {
        if (adapter == null) return;
        Set<String> all = new TreeSet<>(remote.keySet());
        String[] mine = new File(getFilesDir(), "os").list();
        if (mine != null) all.addAll(Arrays.asList(mine));
        shown.clear();
        adapter.clear();
        String q = search.getText().toString().toLowerCase().trim();
        for (String n : all) {
            if (!n.contains(q)) continue;
            if (filter == 1 && !n.matches("(alpine|debian|voidlinux)-.*")) continue;
            if (filter == 2 && !os(n).exists()) continue;
            shown.add(n);
            adapter.add((installed(n) ? "✅ " : "") + n);
        }
    }

    void say(String s) { runOnUiThread(() -> status.setText(s)); }

    void wipe(File d) throws Exception {
        new ProcessBuilder("sh", "-c", "chmod -R u+rwX \"$0\"; rm -rf \"$0\"", d.getPath())
            .start().waitFor();
    }

    void write(File f, String s) throws IOException {
        f.getParentFile().mkdirs();
        f.delete();
        Files.write(f.toPath(), s.getBytes("UTF-8"));
    }

    void install(String n) {
        String path = remote.get(n);
        if (path == null) return;
        busy = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            File dir = os(n), tmp = new File(getCacheDir(), "rootfs.tar.xz");
            try {
                URLConnection c = new URL(HOST + path + (path.endsWith("/") ? "" : "/")
                    + "rootfs.tar.xz").openConnection();
                long size = c.getContentLengthLong(), done = 0, last = 0;
                byte[] buf = new byte[65536];
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                    for (int k; (k = in.read(buf)) > 0; ) {
                        out.write(buf, 0, k);
                        done += k;
                        if (done - last > 1_000_000) { last = done; say("Скачано " + done / 1000000 + " МБ"); }
                    }
                }
                if (size > 0 && done != size) throw new IOException("скачалось не полностью");
                say("Распаковка, подожди пару минут…");
                wipe(dir);
                dir.mkdirs();
                ProcessBuilder pb = new ProcessBuilder(getFilesDir() + "/bin/proot", "--link2symlink",
                    "-0", "/system/bin/tar", "-xf", "-", "-C", dir.getPath());
                pb.environment().putAll(env(this));
                pb.redirectErrorStream(true);
                pb.redirectOutput(new File(getCacheDir(), "tar.log"));
                Process p = pb.start();
                try (InputStream in = new XZInputStream(new FileInputStream(tmp));
                     OutputStream out = p.getOutputStream()) {
                    for (int k; (k = in.read(buf)) > 0; ) out.write(buf, 0, k);
                } catch (IOException e) { e.printStackTrace(); }
                p.waitFor();
                if (!new File(dir, "etc/passwd").exists()) throw new IOException("распаковка не удалась");
                new File(dir, "tmp").mkdirs();
                write(new File(dir, "etc/resolv.conf"), "nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
                if (new File(dir, "etc/apt").exists())
                    write(new File(dir, "etc/apt/apt.conf.d/99proot"), "APT::Sandbox::User \"root\";\n");
                File desk = new File(dir, "usr/local/bin/desktop");
                write(desk, "#!/bin/sh\n"
                    + "if ! command -v startxfce4 >/dev/null || ! command -v Xvnc >/dev/null; then\n"
                    + " if command -v apt >/dev/null; then apt update && apt install -y --no-install-recommends"
                    + " xfce4 xfce4-terminal tigervnc-standalone-server dbus-x11 || exit 1\n"
                    + " elif command -v apk >/dev/null; then apk add xfce4 xfce4-terminal tigervnc dbus dbus-x11 || exit 1\n"
                    + " else echo 'Только Debian/Ubuntu/Alpine'; exit 1; fi\nfi\n"
                    + "Xvnc :1 -geometry 1280x720 -depth 16 -localhost -SecurityTypes None &\n"
                    + "sleep 3\necho 'VNC: 127.0.0.1:5901'\n"
                    + "DISPLAY=:1 dbus-launch --exit-with-session startxfce4\n");
                desk.setExecutable(true);
                new File(dir, ".ok").createNewFile();
                say("Готово! Нажми на " + n);
            } catch (Exception e) { say("Ошибка: " + e.getMessage()); }
            tmp.delete();
            runOnUiThread(() -> {
                busy = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                refresh();
            });
        }).start();
    }
  }
