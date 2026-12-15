
package ws.linux;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public class ProotActivity extends Activity {

    private static final int BG = 0xFF090D14;
    private static final int PANEL = 0xFF151D2A;
    private static final int TEXT = 0xFFEAF0FA;
    private static final int MUTED = 0xFF9AA7BD;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Pattern ansi =
        Pattern.compile("\\u001B\\[[;\\d?]*[ -/]*[@-~]");

    private String rootfs;
    private String prootBinary;
    private String loader;
    private String distro;
    private String envName;
    private String envId;

    private ScrollView outputScroll;
    private TextView output;
    private EditText commandInput;

    private volatile Process process;
    private volatile BufferedWriter stdin;
    private volatile boolean closing;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        getWindow().addFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );

        rootfs = getIntent().getStringExtra("rootfs");
        prootBinary = getIntent().getStringExtra("proot");
        loader = getIntent().getStringExtra("loader");
        distro = getIntent().getStringExtra("distro");
        envName = getIntent().getStringExtra("name");
        envId = getIntent().getStringExtra("envId");

        buildUi();
        startProot();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(6), dp(4), dp(6), dp(4));
        toolbar.setBackgroundColor(PANEL);

        Button back = toolButton("←");
        back.setOnClickListener(v -> confirmExit());
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(44)));

        TextView title = new TextView(this);
        title.setText(envName == null ? "Linux" : envName);
        title.setTextColor(TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setPadding(dp(8), 0, dp(4), 0);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        Button installDesktop = toolButton("Установить XFCE");
        installDesktop.setOnClickListener(v -> installXfce());
        toolbar.addView(installDesktop,
            new LinearLayout.LayoutParams(-2, dp(44)));

        if (!"archlinux".equals(distro)) {
            Button installKde = toolButton("KDE");
            installKde.setOnClickListener(v -> installKde());

            LinearLayout.LayoutParams kp =
                new LinearLayout.LayoutParams(-2, dp(44));
            kp.leftMargin = dp(4);
            toolbar.addView(installKde, kp);
        }

        Button openDesktop = toolButton("Стол");
        openDesktop.setOnClickListener(v -> openDesktop());

        LinearLayout.LayoutParams op =
            new LinearLayout.LayoutParams(-2, dp(44));
        op.leftMargin = dp(4);
        toolbar.addView(openDesktop, op);

        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(52)));

        outputScroll = new ScrollView(this);
        outputScroll.setFillViewport(false);
        outputScroll.setBackgroundColor(BG);

        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        horizontal.setFillViewport(true);

        output = new TextView(this);
        output.setTextColor(0xFFE1E8F5);
        output.setTextSize(12);
        output.setTypeface(Typeface.MONOSPACE);
        output.setPadding(dp(12), dp(12), dp(12), dp(18));
        output.setTextIsSelectable(true);

        horizontal.addView(output,
            new HorizontalScrollView.LayoutParams(-1, -2));

        outputScroll.addView(horizontal,
            new ScrollView.LayoutParams(-1, -2));

        root.addView(outputScroll,
            new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(8), dp(5), dp(8), dp(5));
        inputRow.setBackgroundColor(PANEL);

        TextView prompt = new TextView(this);
        prompt.setText("$ ");
        prompt.setTextColor(0xFF8DAAFF);
        prompt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        inputRow.addView(prompt);

        commandInput = new EditText(this);
        commandInput.setSingleLine(true);
        commandInput.setTextColor(TEXT);
        commandInput.setHintTextColor(MUTED);
        commandInput.setHint("Команда Linux…");
        commandInput.setTextSize(14);
        commandInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        commandInput.setBackgroundColor(Color.TRANSPARENT);

        inputRow.addView(commandInput,
            new LinearLayout.LayoutParams(0, dp(48), 1));

        Button send = toolButton("➤");
        send.setOnClickListener(v -> sendInput());
        inputRow.addView(send,
            new LinearLayout.LayoutParams(dp(48), dp(44)));

        commandInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                || actionId == EditorInfo.IME_ACTION_DONE) {
                sendInput();
                return true;
            }
            return false;
        });

        root.addView(inputRow,
            new LinearLayout.LayoutParams(-1, dp(58)));

        setContentView(root);
    }

    private void startProot() {
        append("WS Linux · PRoot\n");
        append("Окружение: " + envName + " · " + distro + " · ARM64\n");
        append("Запускаю Linux shell…\n\n");

        new Thread(() -> {
            try {
                File root = new File(rootfs);
                File proot = new File(prootBinary);
                File loaderFile = new File(loader);

                if (!root.isDirectory())
                    throw new IllegalStateException(
                        "Каталог rootfs не найден: " + rootfs
                    );

                if (!proot.isFile() || !loaderFile.isFile())
                    throw new IllegalStateException(
                        "Не найдены PRoot или loader в APK."
                    );

                proot.setExecutable(true, false);
                loaderFile.setReadable(true, false);
                loaderFile.setExecutable(true, false);

                ArrayList<String> cmd = new ArrayList<>();
                cmd.add(prootBinary);
                cmd.add("--kill-on-exit");
                cmd.add("--link2symlink");
                cmd.add("--sysvipc");
                cmd.add("-0");
                cmd.add("-r");
                cmd.add(rootfs);

                addBind(cmd, "/dev");
                addBind(cmd, "/proc");
                addBind(cmd, "/sys");
                addBind(cmd, "/system");
                addBind(cmd, "/apex");

                cmd.add("-w");
                cmd.add("/root");
                cmd.add("/bin/bash");
                cmd.add("--noprofile");
                cmd.add("--norc");
                cmd.add("-i");

                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);

                Map<String, String> env = pb.environment();
                env.put("PROOT_LOADER", loader);
                env.put("PROOT_TMP_DIR",
                    new File(getCacheDir(), "proot-tmp").getAbsolutePath());
                env.put("PROOT_NO_SECCOMP", "1");
                env.put("HOME", "/root");
                env.put("USER", "root");
                env.put("LOGNAME", "root");
                env.put("SHELL", "/bin/bash");
                env.put("TERM", "xterm-256color");
                env.put("LANG", "C.UTF-8");
                env.put("PATH",
                    "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");

                new File(getCacheDir(), "proot-tmp").mkdirs();

                process = pb.start();
                stdin = new BufferedWriter(
                    new OutputStreamWriter(process.getOutputStream())
                );

                sendRaw(
                    "export PS1='root@ws-linux:\\w# '; " +
                    "export TERM=xterm-256color; " +
                    "cd /root; " +
                    "printf '\\nWS Linux PRoot shell готов.\\n'\n"
                );

                try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream())
                )) {
                    char[] buf = new char[2048];
                    int count;

                    while ((count = reader.read(buf)) != -1) {
                        if (closing) break;

                        String chunk = new String(buf, 0, count);
                        append(ansi.matcher(chunk).replaceAll(""));
                    }
                }

                int exitCode = process.waitFor();
                append("\n[PRoot завершился, код " + exitCode + "]\n");

            } catch (Exception e) {
                append("\nНе удалось запустить Linux: "
                    + e.getMessage() + "\n");
            }
        }, "WSLinux-PRoot-Shell").start();
    }

    private void addBind(ArrayList<String> cmd, String path) {
        if (new File(path).exists()) {
            cmd.add("-b");
            cmd.add(path);
        }
    }

    private void installXfce() {
        if (process == null || !process.isAlive()) {
            toast("Linux shell ещё не запущен.");
            return;
        }

        String command;

        if ("archlinux".equals(distro)) {
            command =
                "pacman -Syu --noconfirm --needed " +
                "xfce4 xfce4-terminal tigervnc dbus python-websockify";
        } else {
            command =
                "apt-get update && " +
                "DEBIAN_FRONTEND=noninteractive apt-get install -y " +
                "--no-install-recommends xfce4 xfce4-terminal " +
                "tigervnc-standalone-server dbus-x11 websockify";
        }

        new AlertDialog.Builder(this)
            .setTitle("Установить XFCE")
            .setMessage(
                "Будут загружены XFCE, VNC-сервер и WebSocket-мост. " +
                "Пакеты устанавливаются внутрь выбранного Linux-окружения."
            )
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Установить", (d, w) -> {
                getSharedPreferences("ws-linux-desktops", 0)
                    .edit().putString(envId, "xfce").apply();
                sendCommand(command);
            })
            .show();
    }

    private void installKde() {
        if (process == null || !process.isAlive()) {
            toast("Linux shell ещё не запущен.");
            return;
        }

        String command =
            "apt-get update && " +
            "DEBIAN_FRONTEND=noninteractive apt-get install -y " +
            "--no-install-recommends kde-plasma-desktop " +
            "tigervnc-standalone-server dbus-x11 websockify";

        new AlertDialog.Builder(this)
            .setTitle("Установить KDE Plasma")
            .setMessage(
                "KDE Plasma занимает больше места и требует больше ресурсов, " +
                "чем XFCE. Устанавливаем её в это Linux-окружение?"
            )
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Установить KDE", (d, w) -> {
                getSharedPreferences("ws-linux-desktops", 0)
                    .edit().putString(envId, "kde").apply();
                sendCommand(command);
            })
            .show();
    }

    private void openDesktop() {
        if (process == null || !process.isAlive()) {
            toast("Сначала запусти Linux.");
            return;
        }

        String desktop = getSharedPreferences(
            "ws-linux-desktops", 0
        ).getString(envId, "xfce");

        String session = "kde".equals(desktop)
            ? "startplasma-x11" : "startxfce4";

        String log = "kde".equals(desktop)
            ? "/tmp/ws-kde.log" : "/tmp/ws-xfce.log";

        String start =
            "mkdir -p /tmp/.X11-unix /run/user/0; " +
            "chmod 700 /run/user/0; " +
            "rm -f /tmp/.X1-lock /tmp/.X11-unix/X1; " +
            "export DISPLAY=:1 XDG_RUNTIME_DIR=/run/user/0 XDG_SESSION_TYPE=x11; " +
            "Xvnc :1 -geometry 1280x720 -depth 16 -localhost " +
            "-SecurityTypes None >/tmp/ws-xvnc.log 2>&1 & " +
            "sleep 2; " +
            "websockify 127.0.0.1:5700 127.0.0.1:5901 " +
            ">/tmp/ws-websockify.log 2>&1 & " +
            "sleep 2; " +
            "nohup dbus-run-session -- " + session +
            " >" + log + " 2>&1 </dev/null >/dev/null &";

        sendCommand(start);
        toast("Запускаю рабочий стол. Нужно, чтобы XFCE уже был установлен.");

        handler.postDelayed(() -> {
            if (!isFinishing()) {
                Intent i = new Intent(this, DesktopActivity.class);
                i.putExtra("name", envName);
                startActivity(i);
            }
        }, 5500);
    }

    private void sendInput() {
        String command = commandInput.getText().toString();
        commandInput.setText("");

        if (!command.trim().isEmpty())
            sendCommand(command);
    }

    private void sendCommand(String command) {
        append("\n$ " + command + "\n");
        sendRaw(command + "\n");
    }

    private synchronized void sendRaw(String value) {
        try {
            BufferedWriter writer = stdin;

            if (writer != null) {
                writer.write(value);
                writer.flush();
            }
        } catch (Exception e) {
            append("\nНе удалось отправить команду: "
                + e.getMessage() + "\n");
        }
    }

    private void append(String value) {
        handler.post(() -> {
            if (output == null) return;

            output.append(value);

            if (output.length() > 220000) {
                output.setText(
                    output.getText().subSequence(
                        output.length() - 150000,
                        output.length()
                    )
                );
            }

            outputScroll.post(
                () -> outputScroll.fullScroll(ScrollView.FOCUS_DOWN)
            );
        });
    }

    private void confirmExit() {
        new AlertDialog.Builder(this)
            .setMessage(
                "Выйти из Linux? Запущенные внутри PRoot процессы будут остановлены."
            )
            .setNegativeButton("Остаться", null)
            .setPositiveButton("Выйти", (d, w) -> finish())
            .show();
    }

    private Button toolButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(11);
        b.setAllCaps(false);
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setBackgroundTintList(
            android.content.res.ColorStateList.valueOf(0xFF293650)
        );
        return b;
    }

    private int dp(int value) {
        return (int) (
            value * getResources().getDisplayMetrics().density + 0.5f
        );
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onBackPressed() {
        confirmExit();
    }

    @Override
    protected void onDestroy() {
        closing = true;

        try {
            if (stdin != null) stdin.close();
        } catch (Exception ignored) {}

        try {
            if (process != null && process.isAlive())
                process.destroy();
        } catch (Exception ignored) {}

        super.onDestroy();
    }
}
