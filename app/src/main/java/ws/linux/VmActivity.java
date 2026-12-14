package ws.linux;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.*;
import android.graphics.Color;
import java.io.*;
import java.util.*;

public class VmActivity extends Activity {
    private Process qemu;
    private WebView web;
    private TextView state;
    private String vmId;
    private volatile boolean closing;

    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);

        getWindow().addFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );

        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        );

        vmId = getIntent().getStringExtra("vmId");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        top.setPadding(10, 4, 10, 4);
        top.setBackgroundColor(0xFF151B28);

        Button back = new Button(this);
        back.setText("← Назад");
        back.setTextSize(11);
        back.setAllCaps(false);
        top.addView(back);
        back.setOnClickListener(v -> confirmExit());

        state = new TextView(this);
        state.setText("Запускаю виртуальную машину…");
        state.setTextColor(Color.WHITE);
        state.setTextSize(12);
        state.setPadding(10, 0, 0, 0);

        top.addView(
                state,
                new LinearLayout.LayoutParams(0, -2, 1)
        );

        Button installed = new Button(this);
        installed.setText("Установка завершена");
        installed.setTextSize(10);
        installed.setAllCaps(false);
        top.addView(installed);

        installed.setOnClickListener(v ->
                new android.app.AlertDialog.Builder(this)
                        .setMessage(
                                "ОС уже установлена на виртуальный диск? " +
                                "При следующем запуске установочный ISO будет отключён."
                        )
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Да", (d, w) -> {
                            getSharedPreferences("vm-state", 0)
                                    .edit()
                                    .putBoolean(vmId, true)
                                    .apply();

                            Toast.makeText(
                                    this,
                                    "Следующий запуск будет с виртуального диска.",
                                    Toast.LENGTH_LONG
                            ).show();
                        })
                        .show()
        );

        root.addView(top, new LinearLayout.LayoutParams(-1, 48));

        web = new WebView(this);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);

        web.addJavascriptInterface(new Bridge(), "WSVM");

        root.addView(
                web,
                new LinearLayout.LayoutParams(-1, 0, 1)
        );

        setContentView(root);

        web.loadUrl("file:///android_asset/vm.html");

        startQemu(getIntent());
    }

    private void startQemu(android.content.Intent i) {
        new Thread(() -> {
            try {
                String binary = i.getStringExtra("qemu");
                String prefix = i.getStringExtra("prefix");
                String firmware = i.getStringExtra("firmware");
                String vars = i.getStringExtra("vars");
                String disk = i.getStringExtra("disk");
                String iso = i.getStringExtra("iso");
                String arch = i.getStringExtra("arch");

                int ram = i.getIntExtra("ram", 2048);
                int cores = i.getIntExtra("cores", 2);

                boolean kvm =
                        arch.equals("aarch64")
                        && i.getBooleanExtra("kvm", false);

                ArrayList<String> cmd = new ArrayList<>();

                cmd.add(binary);
                cmd.add("-L");
                cmd.add(prefix + "/share/qemu");

                if (arch.equals("aarch64")) {
                    cmd.addAll(Arrays.asList(
                            "-machine", "virt,gic-version=3",
                            "-cpu", kvm ? "host" : "max"
                    ));
                } else {
                    cmd.addAll(Arrays.asList(
                            "-machine", "q35",
                            "-cpu", kvm ? "host" : "qemu64"
                    ));
                }

                cmd.addAll(Arrays.asList(
                        "-accel",
                        kvm ? "kvm" : "tcg,thread=multi",
                        "-smp",
                        "cpus=" + cores,
                        "-m",
                        String.valueOf(ram)
                ));

                cmd.addAll(Arrays.asList(
                        "-drive",
                        "if=pflash,format=raw,unit=0,file=" +
                                firmware + ",readonly=on",

                        "-drive",
                        "if=pflash,format=raw,unit=1,file=" +
                                vars,

                        "-drive",
                        "if=none,id=hd0,file=" +
                                disk + ",format=raw",

                        "-device",
                        "virtio-blk-pci,drive=hd0",

                        "-device",
                        "virtio-scsi-pci,id=scsi0",

                        "-netdev",
                        "user,id=net0",

                        "-device",
                        "virtio-net-pci,netdev=net0",

                        "-device",
                        "qemu-xhci",

                        "-device",
                        "usb-tablet",

                        "-device",
                        "usb-kbd"
                ));

                if (arch.equals("aarch64")) {
                    cmd.addAll(Arrays.asList(
                            "-device",
                            "virtio-gpu-pci"
                    ));
                } else {
                    cmd.addAll(Arrays.asList(
                            "-device",
                            "virtio-vga"
                    ));
                }

                if (iso != null && !iso.isEmpty()) {
                    cmd.addAll(Arrays.asList(
                            "-drive",
                            "if=none,id=cd0,file=" +
                                    iso + ",media=cdrom,readonly=on",

                            "-device",
                            "scsi-cd,drive=cd0",

                            "-boot",
                            "menu=on,order=dc"
                    ));
                } else {
                    cmd.addAll(Arrays.asList(
                            "-boot",
                            "menu=on,order=c"
                    ));
                }

                cmd.addAll(Arrays.asList(
                        "-display",
                        "none",

                        "-vnc",
                        "127.0.0.1:0,websocket=127.0.0.1:5700",

                        "-monitor",
                        "none",

                        "-serial",
                        "file:" + new File(
                                getFilesDir(),
                                "qemu-serial-" + vmId + ".log"
                        ).getAbsolutePath(),

                        "-no-reboot",

                        "-name",
                        i.getStringExtra("name")
                ));

                ProcessBuilder pb = new ProcessBuilder(cmd);

                Map<String, String> env = pb.environment();

                env.put("LD_LIBRARY_PATH", prefix + "/lib");
                env.put("PREFIX", prefix);
                env.put("TERMUX_PREFIX", prefix);

                env.put(
                        "PATH",
                        prefix + "/bin:/system/bin:/system/xbin"
                );

                env.put("QEMU_DATA_DIR", prefix + "/share/qemu");
                env.put("QEMU_MODULE_DIR", prefix + "/lib/qemu");
                env.put("HOME", getFilesDir().getAbsolutePath());
                env.put("TMPDIR", getCacheDir().getAbsolutePath());
                env.put("QEMU_AUDIO_DRV", "none");

                File log = new File(
                        getFilesDir(),
                        "qemu-" + vmId + ".log"
                );

                pb.redirectErrorStream(true);
                pb.redirectOutput(
                        ProcessBuilder.Redirect.appendTo(log)
                );

                if (closing) return;

                qemu = pb.start();

                if (closing) {
                    qemu.destroy();
                    return;
                }

                boolean usedKvm = kvm;

                if (kvm) {
                    Thread.sleep(1800);

                    if (!qemu.isAlive()) {
                        int ai = cmd.indexOf("-accel");

                        if (ai >= 0 && ai + 1 < cmd.size()) {
                            cmd.set(ai + 1, "tcg,thread=multi");
                        }

                        int ci = cmd.indexOf("-cpu");

                        if (ci >= 0 && ci + 1 < cmd.size()) {
                            cmd.set(ci + 1, "max");
                        }

                        ProcessBuilder fallback =
                                new ProcessBuilder(cmd);

                        Map<String, String> fallbackEnv =
                                fallback.environment();

                        fallbackEnv.put(
                                "LD_LIBRARY_PATH",
                                prefix + "/lib"
                        );

                        fallbackEnv.put("PREFIX", prefix);
                        fallbackEnv.put("TERMUX_PREFIX", prefix);

                        fallbackEnv.put(
                                "PATH",
                                prefix + "/bin:/system/bin:/system/xbin"
                        );

                        fallbackEnv.put(
                                "QEMU_DATA_DIR",
                                prefix + "/share/qemu"
                        );

                        fallbackEnv.put(
                                "QEMU_MODULE_DIR",
                                prefix + "/lib/qemu"
                        );

                        fallbackEnv.put(
                                "HOME",
                                getFilesDir().getAbsolutePath()
                        );

                        fallbackEnv.put(
                                "TMPDIR",
                                getCacheDir().getAbsolutePath()
                        );

                        fallbackEnv.put("QEMU_AUDIO_DRV", "none");

                        fallback.redirectErrorStream(true);

                        fallback.redirectOutput(
                                ProcessBuilder.Redirect.appendTo(log)
                        );

                        if (closing) return;

                        qemu = fallback.start();
                        usedKvm = false;

                        if (closing) {
                            qemu.destroy();
                            return;
                        }
                    }
                }

                final String accel =
                        usedKvm ? "Auto/KVM" : "TCG";

                runOnUiThread(() ->
                        state.setText(
                                accel + " · " +
                                arch + " · " +
                                ram + " МБ RAM"
                        )
                );

                int code = qemu.waitFor();

                runOnUiThread(() -> {
                    state.setText(
                            "ВМ остановлена (код " + code + ")"
                    );

                    Toast.makeText(
                            this,
                            "Виртуальная машина остановлена. Журнал: " +
                                    log.getName(),
                            Toast.LENGTH_LONG
                    ).show();
                });

            } catch (Exception e) {
                runOnUiThread(() -> {
                    state.setText("Ошибка QEMU: " + e.getMessage());

                    Toast.makeText(
                            this,
                            "Не удалось запустить QEMU",
                            Toast.LENGTH_LONG
                    ).show();
                });
            }
        }).start();
    }

    private void confirmExit() {
        new android.app.AlertDialog.Builder(this)
                .setMessage(
                        "Выход остановит виртуальный компьютер. " +
                        "Если Linux ещё работает, сначала выключи его " +
                        "через меню внутри гостевой системы."
                )
                .setNegativeButton("Остаться", null)
                .setPositiveButton(
                        "Остановить ВМ",
                        (d, w) -> finish()
                )
                .show();
    }

    @Override
    public void onBackPressed() {
        confirmExit();
    }

    private class Bridge {
        @JavascriptInterface
        public void stop() {
            runOnUiThread(() -> confirmExit());
        }
    }

    @Override
    public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);

        if (f) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            );
        }
    }

    @Override
    protected void onDestroy() {
        closing = true;

        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
        }

        if (qemu != null && qemu.isAlive()) {
            qemu.destroy();
        }

        super.onDestroy();
    }
}
