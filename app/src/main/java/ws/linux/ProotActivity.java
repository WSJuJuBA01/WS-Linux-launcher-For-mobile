
package ws.linux;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.Color;
import android.view.Gravity;

import org.json.JSONObject;

public class ProotActivity extends Activity {

    private WebView web;
    private TextView state;
    private LinuxSessionService session;
    private boolean bound;
    private boolean pageReady;
    private String envId;
    private final StringBuilder pendingOutput = new StringBuilder();

    private final LinuxSessionService.OutputListener outputListener =
        new LinuxSessionService.OutputListener() {
            @Override
            public void onOutput(String data) {
                runOnUiThread(() -> {
                    if (state != null) {
                        state.setText("Linux работает · PTY подключён");
                    }

                    sendToTerminal(data);
                });
            }

            @Override
            public void onSessionStopped(int exitCode) {
                runOnUiThread(() -> {
                    if (state != null) {
                        state.setText("Linux остановлен · код " + exitCode);
                    }

                    Toast.makeText(
                        ProotActivity.this,
                        "Linux завершил работу",
                        Toast.LENGTH_LONG
                    ).show();
                });
            }
        };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(
            ComponentName name,
            IBinder binder
        ) {
            LinuxSessionService.LocalBinder local =
                (LinuxSessionService.LocalBinder) binder;

            session = local.getService();
            session.setListener(outputListener);
            bound = true;

            if (state != null) {
                state.setText(
                    session.isRunning()
                        ? "Linux работает · PTY подключён"
                        : "Ожидаю запуска Linux…"
                );
            }

            if (pageReady && web != null) {
                web.evaluateJavascript(
                    "window.wsTerminalFit && window.wsTerminalFit();",
                    null
                );
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            session = null;
            bound = false;

            if (state != null) {
                state.setText("Связь с Linux потеряна");
            }
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        envId = getIntent().getStringExtra("envId");

        if (envId == null) {
            envId = LinuxStore.activeSessionId(this);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF090D14);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(7), dp(3), dp(7), dp(3));
        toolbar.setBackgroundColor(0xFF151D2A);

        Button back = toolButton("← Главная");
        back.setOnClickListener(v -> finish());

        toolbar.addView(
            back,
            new LinearLayout.LayoutParams(-2, dp(42))
        );

        state = new TextView(this);
        state.setText("Подключаю PTY…");
        state.setTextColor(0xFFEAF0FA);
        state.setTextSize(11);
        state.setGravity(Gravity.CENTER_VERTICAL);
        state.setPadding(dp(9), 0, dp(4), 0);

        toolbar.addView(
            state,
            new LinearLayout.LayoutParams(0, -2, 1)
        );

        Button xfce = toolButton("XFCE");
        xfce.setOnClickListener(v -> installDesktop("xfce"));

        toolbar.addView(
            xfce,
            new LinearLayout.LayoutParams(-2, dp(42))
        );

        Button kde = toolButton("KDE");
        kde.setOnClickListener(v -> installDesktop("kde"));

        toolbar.addView(
            kde,
            new LinearLayout.LayoutParams(-2, dp(42))
        );

        Button desktop = toolButton("Рабочий стол");
        desktop.setOnClickListener(v -> startDesktop());

        toolbar.addView(
            desktop,
            new LinearLayout.LayoutParams(-2, dp(42))
        );

        root.addView(
            toolbar,
            new LinearLayout.LayoutParams(-1, dp(48))
        );

        web = new WebView(this);
        web.setBackgroundColor(0xFF090D14);
        web.setWebChromeClient(new WebChromeClient());

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;

                if (pendingOutput.length() > 0) {
                    String initial = pendingOutput.toString();
                    pendingOutput.setLength(0);
                    sendToTerminal(initial);
                }

                if (session != null) {
                    web.evaluateJavascript(
                        "window.wsTerminalFit && window.wsTerminalFit();",
                        null
                    );
                }
            }
        });

        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(true);
        web.getSettings().setAllowFileAccessFromFileURLs(true);
        web.getSettings().setAllowUniversalAccessFromFileURLs(true);

        web.addJavascriptInterface(
            new TerminalBridge(),
            "AndroidTerminal"
        );

        root.addView(
            web,
            new LinearLayout.LayoutParams(-1, 0, 1)
        );

        setContentView(root);

        web.loadUrl("file:///android_asset/terminal.html");
    }

    @Override
    protected void onStart() {
        super.onStart();

        Intent i = new Intent(
            this,
            LinuxSessionService.class
        );

        bound = bindService(
            i,
            connection,
            Context.BIND_AUTO_CREATE
        );
    }

    @Override
    protected void onStop() {
        if (bound) {
            if (session != null) {
                session.clearListener(outputListener);
            }

            unbindService(connection);

            bound = false;
            session = null;
        }

        super.onStop();
    }

    private void sendToTerminal(String data) {
        if (!pageReady || web == null) {
            pendingOutput.append(data);

            if (pendingOutput.length() > 60000) {
                pendingOutput.delete(
                    0,
                    pendingOutput.length() - 45000
                );
            }

            return;
        }

        String quoted = JSONObject.quote(data);

        web.evaluateJavascript(
            "window.wsTerminalWrite && window.wsTerminalWrite("
                + quoted
                + ");",
            null
        );
    }

    private void installDesktop(String desktop) {
        if (session == null || !session.isRunning()) {
            toast("Linux ещё не подключён.");
            return;
        }

        String distro = "";

        LinuxStore.Env env = LinuxStore.find(this, envId);
        if (env != null) distro = env.distro;

        String command;

        if ("archlinux".equals(distro)) {
            command = "pacman -Syu --noconfirm --needed " +
                ("kde".equals(desktop)
                    ? "plasma xorg-server tigervnc python-websockify dbus"
                    : "xfce4 xfce4-terminal xorg-server tigervnc python-websockify dbus");

        } else {
            command =
                "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y " +
                ("kde".equals(desktop)
                    ? "plasma-desktop tigervnc-standalone-server dbus-x11 websockify"
                    : "xfce4 xfce4-terminal tigervnc-standalone-server dbus-x11 websockify");
        }

        new AlertDialog.Builder(this)
            .setTitle(
                "Установить "
                    + ("kde".equals(desktop) ? "KDE Plasma" : "XFCE")
            )
            .setMessage(
                "Установка выполняется внутри Linux. Можно выйти на главный экран — процесс продолжит работу в фоне."
            )
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Установить", (d, w) -> {
                getSharedPreferences(
                    "ws-linux-desktop",
                    MODE_PRIVATE
                )
                    .edit()
                    .putString(envId, desktop)
                    .apply();

                if (session != null) {
                    session.write(command + "\n");
                }
            })
            .show();
    }

    private void startDesktop() {
        if (session == null || !session.isRunning()) {
            toast("Linux ещё не запущен.");
            return;
        }

        String desktop = getSharedPreferences(
            "ws-linux-desktop",
            MODE_PRIVATE
        ).getString(envId, "xfce");

        String sessionCommand = "kde".equals(desktop)
            ? "startplasma-x11"
            : "startxfce4";

        String command =
            "mkdir -p ~/.vnc /tmp/.X11-unix; " +
            "printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' " +
            "'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-launch --exit-with-session " +
            sessionCommand + "' > ~/.vnc/xstartup; " +
            "chmod +x ~/.vnc/xstartup; " +
            "vncserver :1 -geometry 1280x720 -depth 16 -localhost yes -SecurityTypes None; " +
            "websockify 127.0.0.1:5700 127.0.0.1:5901 >/tmp/ws-websockify.log 2>&1 &";

        session.write(command + "\n");

        toast(
            "Запускаю VNC. Если рабочий стол не откроется, проверь сообщения в терминале."
        );

        web.postDelayed(() -> {
            Intent i = new Intent(this, DesktopActivity.class);
            i.putExtra("name", "WS Linux · " + envId);
            startActivity(i);
        }, 4000);
    }

    private class TerminalBridge {
        @JavascriptInterface
        public void write(String value) {
            LinuxSessionService current = session;

            if (current != null) {
                current.write(value);
            }
        }

        @JavascriptInterface
        public void resize(int columns, int rows) {
            LinuxSessionService current = session;

            if (current != null) {
                current.resize(columns, rows);
            }
        }
    }

    private Button toolButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(10);
        b.setAllCaps(false);
        b.setPadding(dp(5), 0, dp(5), 0);

        b.setBackgroundTintList(
            android.content.res.ColorStateList.valueOf(0xFF293650)
        );

        return b;
    }

    private void toast(String value) {
        Toast.makeText(
            this,
            value,
            Toast.LENGTH_LONG
        ).show();
    }

    private int dp(int value) {
        return (int) (
            value * getResources().getDisplayMetrics().density + 0.5f
        );
    }

    @Override
    public void onBackPressed() {
        // Закрытие экрана не останавливает сервис Linux.
        finish();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
        }

        super.onDestroy();
    }
}
