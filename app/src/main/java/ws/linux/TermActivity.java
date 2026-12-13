package ws.linux;

import android.app.Activity;
import android.content.*;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import com.termux.terminal.*;
import com.termux.view.*;
import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.util.*;

public class TermActivity extends Activity {
    TerminalView view;
    TerminalSession session;
    boolean ctrl;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String r = getFilesDir() + "/os/" + getIntent().getStringExtra("os");
        for (String name : new String[]{"vm", "desktop"}) {
            try (InputStream in = getAssets().open(name)) {
                File f = new File(r, "usr/local/bin/" + name);
                f.getParentFile().mkdirs();
                f.delete();
                Files.copy(in, f.toPath());
                f.setExecutable(true);
            } catch (IOException e) {
                Toast.makeText(this, e.toString(), Toast.LENGTH_LONG).show();
            }
        }
        String[] args = {"proot", "--link2symlink", "--kill-on-exit", "--sysvipc", "-0", "-r", r,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", r + "/tmp:/dev/shm", "-w", "/root",
            "/usr/bin/env", "-i", "HOME=/root", "TERM=xterm-256color", "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "/bin/sh", "-lc", "command -v apt-get >/dev/null && desktop; exec /bin/sh -l"};
        List<String> env = new ArrayList<>();
        for (Map.Entry<String, String> e : MainActivity.env(this).entrySet())
            env.add(e.getKey() + "=" + e.getValue());
        Client client = new Client();
        view = new TerminalView(this, null);
        view.setTerminalViewClient(client);
        view.setTextSize((int) (12 * getResources().getDisplayMetrics().density));
        view.setFocusableInTouchMode(true);
        session = new TerminalSession(getFilesDir() + "/bin/proot", getFilesDir().getPath(),
            args, env.toArray(new String[0]), 2000, client);
        view.attachSession(session);

        LinearLayout root = new LinearLayout(this), keys = new LinearLayout(this);
        root.setOrientation(1);
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
        String[][] k = {{"ESC", "\u001b"}, {"TAB", "\t"}, {"CTRL", null}, {"↑", "\u001b[A"},
            {"↓", "\u001b[B"}, {"←", "\u001b[D"}, {"→", "\u001b[C"}, {"VM", "vm\n"}, {"📺", ""}};
        for (String[] x : k) {
            Button btn = new Button(this);
            btn.setText(x[0]);
            btn.setPadding(0, 0, 0, 0);
            btn.setFocusable(false);
            btn.setOnClickListener(v -> {
                if (x[0].equals("📺")) startActivity(new Intent(this, VmActivity.class));
                else if (x[1] == null) ctrl = true;
                else session.write(x[1]);
            });
            keys.addView(btn, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(keys);
        setContentView(root);
        view.requestFocus();

        // ждём рабочий стол и открываем экран сами
        if (new File(r, "usr/bin/apt-get").exists()) new Thread(() -> {
            while (!isDestroyed()) {
                try (Socket s = new Socket("127.0.0.1", 5700)) {
                    runOnUiThread(() -> startActivity(new Intent(this, VmActivity.class)));
                    return;
                } catch (IOException e) { SystemClock.sleep(1000); }
            }
        }).start();
    }

    @Override public void onBackPressed() { moveTaskToBack(true); }

    @Override protected void onDestroy() { session.finishIfRunning(); super.onDestroy(); }

    // без @Override специально: набор методов чуть отличается между версиями библиотеки
    class Client implements TerminalViewClient, TerminalSessionClient {
        public void onTextChanged(TerminalSession s) { view.onScreenUpdated(); }
        public void onTitleChanged(TerminalSession s) {}
        public void onSessionFinished(TerminalSession s) {
            if (s.getExitStatus() == 0) finish();
        }
        public void onCopyTextToClipboard(TerminalSession s, String t) {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("linux", t));
        }
        public void onPasteTextFromClipboard(TerminalSession s) {
            ClipData c = ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).getPrimaryClip();
            if (c != null) session.write(c.getItemAt(0).coerceToText(TermActivity.this).toString());
        }
        public void onBell(TerminalSession s) {}
        public void onColorsChanged(TerminalSession s) {}
        public void onTerminalCursorStateChange(boolean on) {}
        public void setTerminalShellPid(TerminalSession s, int pid) {}
        public Integer getTerminalCursorStyle() { return null; }
        public float onScale(float s) { return 1.0f; }
        public void onSingleTapUp(MotionEvent e) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(view, 0);
        }
        public boolean shouldBackButtonBeMappedToEscape() { return false; }
        public boolean shouldEnforceCharBasedInput() { return true; }
        public boolean shouldUseCtrlSpaceWorkaround() { return false; }
        public boolean isTerminalViewSelected() { return true; }
        public void copyModeChanged(boolean on) {}
        public boolean onKeyDown(int code, KeyEvent e, TerminalSession s) { return false; }
        public boolean onKeyUp(int code, KeyEvent e) { return false; }
        public boolean onLongPress(MotionEvent e) { return false; }
        public boolean readControlKey() { return ctrl; }
        public boolean readAltKey() { return false; }
        public boolean readShiftKey() { return false; }
        public boolean readFnKey() { return false; }
        public boolean onCodePoint(int cp, boolean c, TerminalSession s) { ctrl = false; return false; }
        public void onEmulatorSet() {}
        public void logError(String t, String m) {}
        public void logWarn(String t, String m) {}
        public void logInfo(String t, String m) {}
        public void logDebug(String t, String m) {}
        public void logVerbose(String t, String m) {}
        public void logStackTraceWithMessage(String t, String m, Exception e) {}
        public void logStackTrace(String t, Exception e) {}
    }
}
