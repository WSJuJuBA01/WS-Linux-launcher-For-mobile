
package ws.linux;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private static final int PICK_ISO = 4102;

    private static final int C_BG = 0xFF0D111B;
    private static final int C_CARD = 0xFF171E2B;
    private static final int C_TEXT = 0xFFF4F6FC;
    private static final int C_MUTED = 0xFF9AA7BD;
    private static final int C_ACCENT = 0xFF718FFF;
    private static final int C_GREEN = 0xFF74D99A;
    private static final int C_ORANGE = 0xFFFFC875;
    private static final int C_RED = 0xFFFF7777;

    private static final long MIN_VARS_SIZE = 4096;
    private static final long MAX_VARS_SIZE = 8L * 1024L * 1024L;

    private final ArrayList<VM> machines = new ArrayList<>();

    private final ConcurrentHashMap<String, AtomicBoolean>
            downloadJobs = new ConcurrentHashMap<>();

    private final Handler handler =
            new Handler(Looper.getMainLooper());

    private FrameLayout frame;
    private ScrollView scroll;
    private LinearLayout content;
    private LinearLayout list;

    private TextView emptyText;
    private TextView globalStatus;

    private VM pendingVm;
    private boolean preparing;

    private static class VM {

        String id;
        String name;

        String arch = "aarch64";
        String osName = "Своя ISO";

        String iso = "";
        String downloadUrl = "";
        String sourceUri = "";

        String state = "queued";
        String statusText = "Ожидает подготовки";

        long downloaded = 0;
        long totalBytes = -1;

        int progress = 0;
        int ram = 2048;
        int cores = 2;
        int disk = 32;

        boolean installed = false;

        JSONObject toJson() throws JSONException {

            JSONObject o = new JSONObject();

            o.put("id", id);
            o.put("name", name);
            o.put("arch", arch);
            o.put("osName", osName);

            o.put("iso", iso);
            o.put("downloadUrl", downloadUrl);
            o.put("sourceUri", sourceUri);

            o.put("state", state);
            o.put("statusText", statusText);

            o.put("downloaded", downloaded);
            o.put("totalBytes", totalBytes);

            o.put("progress", progress);

            o.put("ram", ram);
            o.put("cores", cores);
            o.put("disk", disk);

            o.put("installed", installed);

            return o;
        }

        static VM fromJson(JSONObject o)
                throws JSONException {

            VM vm = new VM();

            vm.id = o.getString("id");

            vm.name = o.optString(
                    "name",
                    "Linux VM"
            );

            vm.arch = o.optString(
                    "arch",
                    "aarch64"
            );

            vm.osName = o.optString(
                    "osName",
                    "Своя ISO"
            );

            vm.iso = o.optString("iso", "");
            vm.downloadUrl = o.optString("downloadUrl", "");
            vm.sourceUri = o.optString("sourceUri", "");

            vm.state = o.optString("state", "ready");

            vm.statusText = o.optString(
                    "statusText",
                    "Готово к запуску"
            );

            vm.downloaded = o.optLong("downloaded", 0);
            vm.totalBytes = o.optLong("totalBytes", -1);

            vm.progress = o.optInt("progress", 0);

            vm.ram = o.optInt("ram", 2048);
            vm.cores = o.optInt("cores", 2);
            vm.disk = o.optInt("disk", 32);

            vm.installed = o.optBoolean("installed", false);

            return vm;
        }
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);

        loadMachines();
        buildHome();
    }

    @Override
    protected void onResume() {
        super.onResume();

        for (VM vm : machines) {

            if (getSharedPreferences("vm-state", 0)
                    .getBoolean(vm.id, false)) {

                vm.installed = true;
                vm.state = "ready";

                vm.statusText =
                        "ОС установлена · запуск с виртуального диска";
            }
        }

        refreshMachines();
    }

    // =====================================================
    // MAIN SCREEN
    // =====================================================

    private void buildHome() {

        frame = new FrameLayout(this);
        frame.setBackgroundColor(C_BG);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        content.setPadding(
                dp(20),
                dp(28),
                dp(20),
                dp(112)
        );

        scroll.addView(
                content,
                new FrameLayout.LayoutParams(-1, -1)
        );

        TextView title = text(
                "WS Linux",
                30,
                C_TEXT,
                true
        );

        content.addView(title);

        TextView subtitle = text(
                "Виртуальные компьютеры · QEMU",
                14,
                C_MUTED,
                false
        );

        addTop(content, subtitle, 3);

        globalStatus = text(
                "Выбери готовую ОС или подключи собственный ISO.",
                12,
                0xFFB7C7E8,
                false
        );

        addTop(content, globalStatus, 18);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        addTop(content, list, 16);

        emptyText = text(
                "Создайте VM в «+».\n\nЗдесь появятся ваши виртуальные компьютеры.",
                16,
                C_MUTED,
                false
        );

        emptyText.setGravity(Gravity.CENTER);
        emptyText.setLineSpacing(dp(5), 1f);

        list.addView(
                emptyText,
                new LinearLayout.LayoutParams(-1, dp(360))
        );

        frame.addView(
                scroll,
                new FrameLayout.LayoutParams(-1, -1)
        );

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

        fab.setContentDescription(
                "Создать виртуальную машину"
        );

        fab.setOnClickListener(v -> showCreateDialog());

        FrameLayout.LayoutParams fabParams =
                new FrameLayout.LayoutParams(
                        dp(64),
                        dp(64),
                        Gravity.BOTTOM | Gravity.RIGHT
                );

        fabParams.setMargins(
                0,
                0,
                dp(22),
                dp(22)
        );

        frame.addView(fab, fabParams);

        setContentView(frame);

        refreshMachines();
    }

    // =====================================================
    // CREATE VM
    // =====================================================

    private void showCreateDialog() {

        ScrollView outer = new ScrollView(this);

        LinearLayout box = new LinearLayout(this);

        box.setOrientation(LinearLayout.VERTICAL);

        box.setPadding(
                dp(20),
                dp(8),
                dp(20),
                dp(12)
        );

        outer.addView(box);

        TextView nameLabel = text(
                "Название виртуальной машины",
                13,
                C_MUTED,
                true
        );

        box.addView(nameLabel);

        EditText name = new EditText(this);

        name.setSingleLine(true);
        name.setText("Linux VM " + (machines.size() + 1));
        name.setHint("Например, Debian KDE");

        box.addView(name, fullWidth());

        addTop(
                box,
                text(
                        "Архитектура гостевой ОС",
                        13,
                        C_MUTED,
                        true
                ),
                14
        );

        Spinner arch = new Spinner(this);

        String[] archChoices = {
                "ARM64 — быстрее на телефоне",
                "x86_64 — эмуляция ПК"
        };

        arch.setAdapter(
                new ArrayAdapter<String>(
                        this,
                        android.R.layout.simple_spinner_dropdown_item,
                        archChoices
                )
        );

        box.addView(arch, fullWidth());

        TextView ramLabel = text(
                "Оперативная память: 2048 МБ",
                13,
                C_TEXT,
                false
        );

        addTop(box, ramLabel, 14);

        SeekBar ram = new SeekBar(this);

        ram.setMax(6);
        ram.setProgress(2);

        box.addView(ram, fullWidth());

        ram.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {

            @Override
            public void onProgressChanged(
                    SeekBar s,
                    int p,
                    boolean user
            ) {
                ramLabel.setText(
                        "Оперативная память: " +
                        (1024 + p * 512) + " МБ"
                );
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });

        TextView cpuLabel = text(
                "Ядра CPU: 2",
                13,
                C_TEXT,
                false
        );

        addTop(box, cpuLabel, 10);

        SeekBar cpu = new SeekBar(this);

        cpu.setMax(3);
        cpu.setProgress(1);

        box.addView(cpu, fullWidth());

        cpu.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {

            @Override
            public void onProgressChanged(
                    SeekBar s,
                    int p,
                    boolean user
            ) {
                cpuLabel.setText(
                        "Ядра CPU: " + (p + 1)
                );
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });

        TextView diskLabel = text(
                "Виртуальный диск: 32 ГБ",
                13,
                C_TEXT,
                false
        );

        addTop(box, diskLabel, 10);

        SeekBar disk = new SeekBar(this);

        disk.setMax(5);
        disk.setProgress(1);

        box.addView(disk, fullWidth());

        disk.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {

            @Override
            public void onProgressChanged(
                    SeekBar s,
                    int p,
                    boolean user
            ) {
                diskLabel.setText(
                        "Виртуальный диск: " +
                        (24 + p * 8) + " ГБ"
                );
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });

        final String[] selectedOs = {null};

        TextView osInfo = text(
                "ОС не выбрана",
                12,
                C_MUTED,
                false
        );

        Button chooseOs = button("Выберите OS");

        addTop(
                box,
                text(
                        "Операционная система",
                        13,
                        C_MUTED,
                        true
                ),
                16
        );

        addTop(box, chooseOs, 7);
        addTop(box, osInfo, 6);

        Button localIso = button("Загрузить ISO файл");

        addTop(box, localIso, 12);

        TextView localHint = text(
                "Можно скачать готовый образ или выбрать ISO из памяти телефона.",
                11,
                C_MUTED,
                false
        );

        addTop(box, localHint, 5);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Создать виртуальную машину")
                .setView(outer)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Создать VM", null)
                .create();

        chooseOs.setOnClickListener(v ->
                showOsCatalog(arch, selectedOs, osInfo)
        );

        localIso.setOnClickListener(v -> {

            VM vm = buildVmDraft(
                    name,
                    arch,
                    ram,
                    cpu,
                    disk,
                    selectedOs[0]
            );

            pendingVm = vm;

            dialog.dismiss();

            openIsoPicker();
        });

        dialog.setOnShowListener(d ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(v -> {

            if (selectedOs[0] == null) {

                Toast.makeText(
                        this,
                        "Сначала выбери ОС или загрузи собственный ISO.",
                        Toast.LENGTH_LONG
                ).show();

                return;
            }

            VM vm = buildVmDraft(
                    name,
                    arch,
                    ram,
                    cpu,
                    disk,
                    selectedOs[0]
            );

            Preset preset = presetFor(
                    vm.osName,
                    vm.arch
            );

            if (preset == null) {

                Toast.makeText(
                        this,
                        "Эта ОС пока недоступна для выбранной архитектуры.",
                        Toast.LENGTH_LONG
                ).show();

                return;
            }

            vm.downloadUrl = preset.url;
            vm.osName = preset.displayName;

            vm.state = "queued";

            vm.statusText =
                    "Виртуальная машина создана. Подготовка установочного образа…";

            dialog.dismiss();

            addVmAndDownload(vm);
        }));

        dialog.show();

        dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        );
    }

    // =====================================================
    // OS CATALOG
    // =====================================================

    private void showOsCatalog(
            Spinner arch,
            String[] selectedOs,
            TextView info
    ) {

        String[] names = {
                "Debian 13",
                "Ubuntu 26.04.1 Desktop",
                "Arch Linux",
                "Debian 13 + KDE Plasma"
        };

        String[] details = {
                "Официальный Debian netinst. Во время установки нужен интернет.",
                "Полноценный графический установщик Ubuntu Desktop.",
                "Официальный установочный ISO Arch Linux (x86_64).",
                "KDE Live ISO для x86_64; на ARM64 — Debian netinst."
        };

        new AlertDialog.Builder(this)
                .setTitle("Выберите OS")
                .setItems(names, (d, which) -> {

                    selectedOs[0] = names[which];

                    if (which == 2 &&
                            arch.getSelectedItemPosition() == 0) {

                        arch.setSelection(1);

                        Toast.makeText(
                                this,
                                "Для Arch Linux выбран x86_64.",
                                Toast.LENGTH_LONG
                        ).show();
                    }

                    info.setText(
                            "Выбрано: " + names[which] +
                            "\n" + details[which]
                    );
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private VM buildVmDraft(
            EditText name,
            Spinner arch,
            SeekBar ram,
            SeekBar cpu,
            SeekBar disk,
            String osName
    ) {

        VM vm = new VM();

        vm.id = UUID.randomUUID().toString();

        String entered = name.getText().toString().trim();

        vm.name = entered.isEmpty()
                ? "Linux VM"
                : entered;

        vm.arch = arch.getSelectedItemPosition() == 0
                ? "aarch64"
                : "x86_64";

        vm.ram = 1024 + ram.getProgress() * 512;
        vm.cores = cpu.getProgress() + 1;
        vm.disk = 24 + disk.getProgress() * 8;

        vm.osName = osName == null
                ? "Своя ISO"
                : osName;

        return vm;
    }

    private static class Preset {

        final String displayName;
        final String url;

        Preset(String name, String url) {
            this.displayName = name;
            this.url = url;
        }
    }

    private Preset presetFor(
            String osName,
            String arch
    ) {

        boolean arm = "aarch64".equals(arch);

        if (osName == null) return null;

        if (osName.startsWith("Debian 13 + KDE")) {

            if (arm) {

                return new Preset(
                        "Debian 13 + KDE Plasma (ARM64 · выбрать KDE при установке)",
                        "https://cdimage.debian.org/debian-cd/current/arm64/iso-cd/debian-13.8.0-arm64-netinst.iso"
                );
            }

            return new Preset(
                    "Debian 13 + KDE Plasma",
                    "https://cdimage.debian.org/debian-cd/current-live/amd64/iso-hybrid/debian-live-13.8.0-amd64-kde.iso"
            );
        }

        if (osName.startsWith("Debian 13")) {

            return arm
                    ? new Preset(
                            "Debian 13 ARM64",
                            "https://cdimage.debian.org/debian-cd/current/arm64/iso-cd/debian-13.8.0-arm64-netinst.iso"
                    )
                    : new Preset(
                            "Debian 13 x86_64",
                            "https://cdimage.debian.org/debian-cd/current/amd64/iso-cd/debian-13.8.0-amd64-netinst.iso"
                    );
        }

        if (osName.startsWith("Ubuntu")) {

            return arm
                    ? new Preset(
                            "Ubuntu 26.04.1 Desktop ARM64",
                            "https://cdimage.ubuntu.com/ubuntu/releases/26.04.1/release/ubuntu-26.04.1-desktop-arm64.iso"
                    )
                    : new Preset(
                            "Ubuntu 26.04.1 Desktop x86_64",
                            "https://releases.ubuntu.com/26.04/ubuntu-26.04.1-desktop-amd64.iso"
                    );
        }

        if (osName.startsWith("Arch Linux")) {

            if (arm) return null;

            return new Preset(
                    "Arch Linux x86_64",
                    "https://geo.mirror.pkgbuild.com/iso/2026.12.01/archlinux-2026.12.01-x86_64.iso"
            );
        }

        return null;
    }

    // =====================================================
    // ISO PICKER
    // =====================================================

    private void openIsoPicker() {

        Intent i = new Intent(
                Intent.ACTION_OPEN_DOCUMENT
        );

        i.setType("*/*");

        i.addCategory(Intent.CATEGORY_OPENABLE);

        i.putExtra(
                Intent.EXTRA_MIME_TYPES,
                new String[]{
                        "application/x-iso9660-image",
                        "application/octet-stream",
                        "application/x-cd-image"
                }
        );

        startActivityForResult(i, PICK_ISO);
    }

    @Override
    protected void onActivityResult(
            int requestCode,
            int resultCode,
            Intent data
    ) {

        super.onActivityResult(
                requestCode,
                resultCode,
                data
        );

        if (requestCode != PICK_ISO) return;

        if (resultCode != RESULT_OK ||
                data == null ||
                data.getData() == null) {

            pendingVm = null;

            Toast.makeText(
                    this,
                    "Выбор ISO отменён.",
                    Toast.LENGTH_SHORT
            ).show();

            return;
        }

        if (pendingVm == null) return;

        Uri uri = data.getData();

        VM vm = pendingVm;
        pendingVm = null;

        try {

            getContentResolver().takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            );

        } catch (Exception ignored) {}

        vm.osName = "Своя ISO · " + displayName(uri);

        vm.state = "importing";

        vm.statusText =
                "Импортирую установочный образ из памяти телефона…";

        vm.sourceUri = uri.toString();

        if (!machines.contains(vm)) {
            machines.add(vm);
        }

        saveMachines();
        refreshMachines();

        importIso(vm, uri);
    }

    // =====================================================
    // DOWNLOAD PRESET ISO
    // =====================================================

    private void addVmAndDownload(VM vm) {

        machines.add(vm);

        vm.state = "queued";

        vm.statusText =
                "VM создана · готовлю виртуальный диск…";

        saveMachines();
        refreshMachines();

        startPresetDownload(vm);
    }

    private void startPresetDownload(VM vm) {

        AtomicBoolean cancel = new AtomicBoolean(false);

        downloadJobs.put(vm.id, cancel);

        vm.state = "downloading";
        vm.progress = 0;
        vm.downloaded = 0;
        vm.totalBytes = -1;

        vm.statusText = "Скачивание установочного образа ОС…";

        saveMachines();
        refreshMachines();

        new Thread(() -> {

            File part = null;
            HttpURLConnection connection = null;

            try {

                File dir = vmDir(vm);

                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException(
                            "Не удалось создать каталог VM"
                    );
                }

                ensureDisk(vm);

                part = new File(
                        dir,
                        "installer.iso.part"
                );

                if (part.exists()) {
                    part.delete();
                }

                URL url = new URL(vm.downloadUrl);

                connection = (HttpURLConnection)
                        url.openConnection();

                connection.setInstanceFollowRedirects(true);

                connection.setConnectTimeout(30000);
                connection.setReadTimeout(60000);

                connection.setRequestProperty(
                        "User-Agent",
                        "WS-Linux-VM/2.1 Android"
                );

                connection.connect();

                int code = connection.getResponseCode();

                if (code < 200 || code >= 300) {

                    throw new IOException(
                            "Сервер ответил HTTP " + code
                    );
                }

                long total =
                        connection.getContentLengthLong();

                long downloaded = 0;
                long lastUiBytes = 0;
                long lastUiTime = System.currentTimeMillis();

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

                        if (cancel.get()) {
                            throw new DownloadCancelledException();
                        }

                        out.write(buffer, 0, count);

                        downloaded += count;

                        long now = System.currentTimeMillis();

                        boolean percentChanged =
                                total > 0 &&
                                downloaded * 100L / total >
                                lastUiBytes * 100L /
                                Math.max(1L, total);

                        if (percentChanged ||
                                downloaded - lastUiBytes >=
                                4L * 1024L * 1024L ||
                                now - lastUiTime >= 1200) {

                            String message = total > 0
                                    ? "Скачивание ISO · " +
                                      (downloaded * 100L / total) +
                                      "% · " +
                                      formatBytes(downloaded) +
                                      " / " +
                                      formatBytes(total)
                                    : "Скачивание ISO · " +
                                      formatBytes(downloaded);

                            postDownloadProgress(
                                    vm,
                                    downloaded,
                                    total,
                                    message,
                                    false
                            );

                            lastUiBytes = downloaded;
                            lastUiTime = now;
                        }
                    }

                    out.flush();
                }

                if (cancel.get()) {
                    throw new DownloadCancelledException();
                }

                if (part.length() <
                        16L * 1024L * 1024L) {

                    throw new IOException(
                            "Скачанный файл слишком маленький. Возможно, сервер вернул страницу ошибки."
                    );
                }

                if (total > 0 &&
                        part.length() != total) {

                    throw new IOException(
                            "Размер ISO не совпал с размером, сообщённым сервером."
                    );
                }

                File iso = new File(
                        dir,
                        "installer.iso"
                );

                if (iso.exists() && !iso.delete()) {
                    throw new IOException(
                            "Не удалось заменить старый ISO"
                    );
                }

                if (!part.renameTo(iso)) {
                    throw new IOException(
                            "Не удалось сохранить ISO файл"
                    );
                }

                vm.iso = iso.getAbsolutePath();

                vm.state = "ready";
                vm.progress = 100;

                vm.downloaded = iso.length();
                vm.totalBytes = iso.length();

                vm.statusText =
                        "Установочный образ скачан · " +
                        formatBytes(iso.length()) +
                        " · готово к установке";

                saveMachines();

                handler.post(this::refreshMachines);

            } catch (DownloadCancelledException e) {

                if (part != null) {
                    part.delete();
                }

                vm.state = "error";

                vm.statusText =
                        "Загрузка отменена. Нажми «Повторить», чтобы скачать ISO заново.";

                saveMachines();

                handler.post(this::refreshMachines);

            } catch (Exception e) {

                if (part != null) {
                    part.delete();
                }

                vm.state = "error";

                vm.statusText =
                        "Ошибка загрузки ISO: " +
                        safeMessage(e);

                saveMachines();

                handler.post(() -> {

                    setGlobalStatus(
                            "Не удалось скачать " +
                            vm.osName +
                            ". Проверь интернет или попробуй ещё раз."
                    );

                    refreshMachines();
                });

            } finally {

                if (connection != null) {
                    connection.disconnect();
                }

                downloadJobs.remove(vm.id);
            }

        }, "WSVM-ISO-Download").start();
    }

    private static class DownloadCancelledException
            extends IOException {}

    private void postDownloadProgress(
            VM vm,
            long downloaded,
            long total,
            String message,
            boolean finalUpdate
    ) {

        handler.post(() -> {

            if (!machines.contains(vm)) return;

            vm.downloaded = downloaded;
            vm.totalBytes = total;

            vm.progress = total > 0
                    ? (int) Math.min(
                            99,
                            downloaded * 100L / total
                      )
                    : -1;

            vm.statusText = message;

            if (finalUpdate) {
                vm.progress = 100;
            }

            refreshMachines();
        });
    }

    // =====================================================
    // IMPORT LOCAL ISO
    // =====================================================

    private void importIso(VM vm, Uri uri) {

        new Thread(() -> {

            File part = null;

            try {

                File dir = vmDir(vm);

                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException(
                            "Не удалось создать каталог VM"
                    );
                }

                part = new File(
                        dir,
                        "installer.iso.part"
                );

                if (part.exists()) {
                    part.delete();
                }

                long total = querySize(uri);
                long copied = 0;

                InputStream source =
                        getContentResolver().openInputStream(uri);

                if (source == null) {
                    throw new IOException(
                            "Не удалось открыть выбранный файл"
                    );
                }

                try (
                        InputStream in = new BufferedInputStream(
                                source
                        );

                        OutputStream out = new BufferedOutputStream(
                                new FileOutputStream(part)
                        )
                ) {

                    byte[] buffer = new byte[256 * 1024];

                    int count;

                    long lastUi = 0;

                    while ((count = in.read(buffer)) != -1) {

                        out.write(buffer, 0, count);

                        copied += count;

                        if (copied - lastUi >=
                                4L * 1024L * 1024L) {

                            final long done = copied;

                            handler.post(() -> {

                                vm.downloaded = done;
                                vm.totalBytes = total;

                                vm.progress = total > 0
                                        ? (int) Math.min(
                                                99,
                                                done * 100L / total
                                          )
                                        : -1;

                                vm.statusText = total > 0
                                        ? "Импорт ISO · " +
                                          (done * 100L / total) +
                                          "% · " +
                                          formatBytes(done) +
                                          " / " +
                                          formatBytes(total)
                                        : "Импорт ISO · " +
                                          formatBytes(done);

                                refreshMachines();
                            });

                            lastUi = copied;
                        }
                    }

                    out.flush();
                }

                if (part.length() <
                        16L * 1024L * 1024L) {

                    throw new IOException(
                            "Файл слишком маленький для установочного ISO"
                    );
                }

                File iso = new File(
                        dir,
                        "installer.iso"
                );

                if (iso.exists() && !iso.delete()) {
                    throw new IOException(
                            "Не удалось заменить предыдущий ISO"
                    );
                }

                if (!part.renameTo(iso)) {
                    throw new IOException(
                            "Не удалось сохранить ISO"
                    );
                }

                ensureDisk(vm);

                vm.iso = iso.getAbsolutePath();

                vm.sourceUri = "";
                vm.state = "ready";
                vm.progress = 100;

                vm.downloaded = iso.length();
                vm.totalBytes = iso.length();

                vm.statusText =
                        "ISO импортирован · " +
                        formatBytes(iso.length()) +
                        " · готово к установке";

                saveMachines();

                handler.post(this::refreshMachines);

            } catch (Exception e) {

                if (part != null) {
                    part.delete();
                }

                vm.state = "error";
                vm.sourceUri = "";

                vm.statusText =
                        "Ошибка импорта ISO: " +
                        safeMessage(e) +
                        ". Можно выбрать файл заново.";

                saveMachines();

                handler.post(this::refreshMachines);
            }

        }, "WSVM-ISO-Import").start();
    }

    private long querySize(Uri uri) {

        try (
                Cursor c = getContentResolver().query(
                        uri,
                        new String[]{
                                OpenableColumns.SIZE
                        },
                        null,
                        null,
                        null
                )
        ) {

            if (c != null &&
                    c.moveToFirst() &&
                    !c.isNull(0)) {

                return c.getLong(0);
            }

        } catch (Exception ignored) {}

        return -1;
    }

    private String displayName(Uri uri) {

        try (
                Cursor c = getContentResolver().query(
                        uri,
                        new String[]{
                                OpenableColumns.DISPLAY_NAME
                        },
                        null,
                        null,
                        null
                )
        ) {

            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }

        } catch (Exception ignored) {}

        String last = uri.getLastPathSegment();

        return last == null ? "ISO" : last;
    }

    // =====================================================
    // VM CARDS
    // =====================================================

    private void refreshMachines() {

        if (list == null) return;

        int oldScroll =
                scroll == null ? 0 : scroll.getScrollY();

        list.removeAllViews();

        if (machines.isEmpty()) {

            emptyText.setVisibility(View.VISIBLE);

            list.addView(
                    emptyText,
                    new LinearLayout.LayoutParams(-1, dp(360))
            );

        } else {

            emptyText.setVisibility(View.GONE);

            for (VM vm : new ArrayList<>(machines)) {
                addVmCard(vm);
            }
        }

        if (scroll != null) {
            scroll.post(() ->
                    scroll.scrollTo(0, oldScroll)
            );
        }
    }

    private void addVmCard(VM vm) {

        LinearLayout card = card();

        LinearLayout.LayoutParams cardParams =
                new LinearLayout.LayoutParams(-1, -2);

        cardParams.bottomMargin = dp(12);

        list.addView(card, cardParams);

        LinearLayout titleRow = new LinearLayout(this);

        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);

        card.addView(titleRow);

        TextView name = text(
                vm.name,
                18,
                C_TEXT,
                true
        );

        titleRow.addView(
                name,
                new LinearLayout.LayoutParams(0, -2, 1)
        );

        TextView archTag = text(
                vm.arch.equals("aarch64")
                        ? "ARM64"
                        : "x86_64",
                11,
                C_ACCENT,
                true
        );

        titleRow.addView(archTag);

        TextView os = text(
                vm.osName,
                12,
                C_MUTED,
                false
        );

        addTop(card, os, 5);

        TextView meta = text(
                vm.ram + " МБ RAM · " +
                vm.cores + " CPU · диск " +
                vm.disk + " ГБ",
                12,
                C_MUTED,
                false
        );

        addTop(card, meta, 4);

        int statusColor =
                vm.state.equals("ready") || vm.installed
                        ? C_GREEN
                        : vm.state.equals("error")
                                ? C_RED
                                : C_ORANGE;

        TextView status = text(
                vm.statusText,
                12,
                statusColor,
                false
        );

        status.setLineSpacing(dp(2), 1f);

        addTop(card, status, 10);

        if (vm.state.equals("downloading") ||
                vm.state.equals("importing")) {

            ProgressBar progress = new ProgressBar(
                    this,
                    null,
                    android.R.attr.progressBarStyleHorizontal
            );

            progress.setMax(100);
            progress.setIndeterminate(vm.progress < 0);

            if (vm.progress >= 0) {
                progress.setProgress(vm.progress);
            }

            addTop(card, progress, 7);

        } else if (vm.state.equals("ready") ||
                vm.installed) {

            ProgressBar progress = new ProgressBar(
                    this,
                    null,
                    android.R.attr.progressBarStyleHorizontal
            );

            progress.setMax(100);
            progress.setProgress(100);

            addTop(card, progress, 7);
        }

        LinearLayout actions = new LinearLayout(this);

        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        addTop(card, actions, 12);

        Button action = button(actionLabel(vm));

        actions.addView(
                action,
                new LinearLayout.LayoutParams(
                        0,
                        dp(46),
                        1
                )
        );

        action.setEnabled(
                !vm.state.equals("downloading") &&
                !vm.state.equals("importing") &&
                !preparing
        );

        action.setOnClickListener(
                v -> handleVmAction(vm)
        );

        Button delete = button("Удалить");

        LinearLayout.LayoutParams deleteParams =
                new LinearLayout.LayoutParams(
                        dp(94),
                        dp(46)
                );

        deleteParams.leftMargin = dp(7);

        actions.addView(delete, deleteParams);

        delete.setOnClickListener(
                v -> deleteVm(vm)
        );

        if (vm.state.equals("downloading")) {

            Button cancel = button("Отмена");

            LinearLayout.LayoutParams cancelParams =
                    new LinearLayout.LayoutParams(
                            dp(90),
                            dp(46)
                    );

            cancelParams.leftMargin = dp(7);

            actions.addView(cancel, cancelParams);

            cancel.setOnClickListener(
                    v -> cancelDownload(vm)
            );
        }
    }

    private String actionLabel(VM vm) {

        if (vm.installed) {
            return "▶ Запустить";
        }

        if (vm.state.equals("ready")) {
            return "▶ Установить ОС";
        }

        if (vm.state.equals("error")) {

            return vm.downloadUrl.isEmpty()
                    ? "Выбрать ISO"
                    : "Повторить";
        }

        if (vm.state.equals("downloading")) {
            return "Скачивается…";
        }

        if (vm.state.equals("importing")) {
            return "Импорт…";
        }

        return "Подготовка…";
    }

    private void handleVmAction(VM vm) {

        if (vm.installed ||
                vm.state.equals("ready")) {

            launchVm(vm);

        } else if (vm.state.equals("error")) {

            if (!vm.downloadUrl.isEmpty()) {

                startPresetDownload(vm);

            } else {

                pendingVm = vm;
                openIsoPicker();
            }
        }
    }

    private void cancelDownload(VM vm) {

        AtomicBoolean cancel =
                downloadJobs.get(vm.id);

        if (cancel != null) {
            cancel.set(true);
        }
    }

    private void deleteVm(VM vm) {

        new AlertDialog.Builder(this)

                .setMessage(
                        "Удалить VM «" +
                        vm.name +
                        "» вместе с виртуальным диском и ISO?"
                )

                .setNegativeButton(
                        "Отмена",
                        null
                )

                .setPositiveButton(
                        "Удалить",
                        (d, w) -> {

                    cancelDownload(vm);

                    machines.remove(vm);

                    getSharedPreferences(
                            "vm-state",
                            0
                    )
                    .edit()
                    .remove(vm.id)
                    .apply();

                    saveMachines();
                    refreshMachines();

                    new Thread(() ->
                            deleteTree(vmDir(vm))
                    ).start();
                })

                .show();
    }

    // =====================================================
    // FIRMWARE VALIDATION
    // =====================================================

    private boolean validFile(File file) {
        return file != null &&
                file.isFile() &&
                file.length() > 0;
    }

    private boolean validVarsFile(File file) {

        if (!validFile(file)) {
            return false;
        }

        long size = file.length();

        return size >= MIN_VARS_SIZE &&
                size <= MAX_VARS_SIZE;
    }

    private void prepareFirmware()
            throws IOException {

        File firmwareDir = new File(
                getFilesDir(),
                "firmware"
        );

        File marker = new File(
                firmwareDir,
                ".ready"
        );

        File ovmfCode = new File(
                firmwareDir,
                "OVMF_CODE.fd"
        );

        File ovmfVars = new File(
                firmwareDir,
                "OVMF_VARS.fd"
        );

        File aavmfCode = new File(
                firmwareDir,
                "AAVMF_CODE.fd"
        );

        File aavmfVars = new File(
                firmwareDir,
                "AAVMF_VARS.fd"
        );

        boolean complete =
                validFile(ovmfCode) &&
                validVarsFile(ovmfVars) &&
                validFile(aavmfCode) &&
                validVarsFile(aavmfVars);

        if (!complete) {

            if (firmwareDir.exists()) {
                deleteTree(firmwareDir);
            }

            if (!firmwareDir.mkdirs() &&
                    !firmwareDir.exists()) {

                throw new IOException(
                        "Не удалось создать каталог UEFI"
                );
            }

            copyAssetTree(
                    "firmware",
                    firmwareDir
            );

            if (!validFile(ovmfCode) ||
                    !validVarsFile(ovmfVars) ||
                    !validFile(aavmfCode) ||
                    !validVarsFile(aavmfVars)) {

                throw new IOException(
                        "Не все файлы UEFI найдены в APK. Проверь GitHub Actions и папку assets/firmware."
                );
            }

            if (marker.exists()) {
                marker.delete();
            }

            if (!marker.createNewFile()) {
                throw new IOException(
                        "Не удалось создать маркер UEFI"
                );
            }
        }
    }

    // =====================================================
    // QEMU PREPARATION AND VM START
    // =====================================================

    private void launchVm(VM vm) {

        if (preparing) return;

        if (!vm.installed &&
                (vm.iso == null ||
                vm.iso.isEmpty() ||
                !new File(vm.iso).exists())) {

            Toast.makeText(
                    this,
                    "Установочный ISO ещё не готов.",
                    Toast.LENGTH_LONG
            ).show();

            return;
        }

        preparing = true;

        setGlobalStatus(
                "Подготавливаю QEMU и UEFI для «" +
                vm.name +
                "»…"
        );

        refreshMachines();

        new Thread(() -> {

            try {

                boolean arm64Host = false;

                for (String abi : Build.SUPPORTED_ABIS) {

                    if ("arm64-v8a".equals(abi)) {
                        arm64Host = true;
                    }
                }

                if (!arm64Host) {

                    throw new IOException(
                            "Эта версия WS Linux VM собрана для 64-битного ARM Android-устройства."
                    );
                }

                // -----------------------------------------
                // QEMU RUNTIME
                // -----------------------------------------

                File prefix = new File(
                        getFilesDir(),
                        "qemu-prefix"
                );

                File armBinary = new File(
                        prefix,
                        "bin/qemu-system-aarch64"
                );

                File x86Binary = new File(
                        prefix,
                        "bin/qemu-system-x86_64"
                );

                File engineMarker = new File(
                        prefix,
                        ".ready"
                );

                boolean runtimeComplete =
                        validFile(armBinary) &&
                        validFile(x86Binary);

                if (!runtimeComplete) {

                    if (prefix.exists()) {
                        deleteTree(prefix);
                    }

                    copyAssetTree(
                            "qemu-prefix",
                            prefix
                    );

                    if (!validFile(armBinary) ||
                            !validFile(x86Binary)) {

                        throw new IOException(
                                "В APK отсутствуют QEMU-бинарники ARM64 или x86_64."
                        );
                    }

                    if (!engineMarker.createNewFile()) {

                        throw new IOException(
                                "Не удалось создать маркер QEMU"
                        );
                    }
                }

                // -----------------------------------------
                // UEFI FIRMWARE
                // -----------------------------------------

                prepareFirmware();

                File firmwareDir = new File(
                        getFilesDir(),
                        "firmware"
                );

                File firmwareTemplate = new File(
                        firmwareDir,
                        vm.arch.equals("aarch64")
                                ? "AAVMF_CODE.fd"
                                : "OVMF_CODE.fd"
                );

                File varsTemplate = new File(
                        firmwareDir,
                        vm.arch.equals("aarch64")
                                ? "AAVMF_VARS.fd"
                                : "OVMF_VARS.fd"
                );

                if (!validFile(firmwareTemplate)) {

                    throw new IOException(
                            "Не найдена UEFI CODE прошивка для " +
                            vm.arch
                    );
                }

                if (!validVarsFile(varsTemplate)) {

                    throw new IOException(
                            "Не найден корректный UEFI VARS шаблон для " +
                            vm.arch
                    );
                }

                // -----------------------------------------
                // VM DIRECTORY
                // -----------------------------------------

                File vmFolder = vmDir(vm);

                if (!vmFolder.exists() &&
                        !vmFolder.mkdirs()) {

                    throw new IOException(
                            "Не удалось открыть каталог VM"
                    );
                }

                File firmware = new File(
                        vmFolder,
                        "uefi-code.fd"
                );

                File vars = new File(
                        vmFolder,
                        "uefi-vars.fd"
                );

                // -----------------------------------------
                // COPY UEFI CODE
                // -----------------------------------------

                if (!validFile(firmware)) {

                    if (firmware.exists()) {
                        firmware.delete();
                    }

                    copyFile(
                            firmwareTemplate,
                            firmware
                    );
                }

                // -----------------------------------------
                // COPY UEFI VARIABLES
                //
                // Старый код мог создать пустой файл
                // размером 64 МБ. Такой файл недействителен.
                // В этом случае заменяем его настоящим шаблоном.
                // -----------------------------------------

                if (!validVarsFile(vars)) {

                    if (vars.exists()) {
                        vars.delete();
                    }

                    copyFile(
                            varsTemplate,
                            vars
                    );
                }

                if (!validFile(firmware) ||
                        !validVarsFile(vars)) {

                    throw new IOException(
                            "Не удалось подготовить UEFI-файлы для VM."
                    );
                }

                // -----------------------------------------
                // VIRTUAL DISK
                // -----------------------------------------

                File disk = new File(
                        vmFolder,
                        "disk.raw"
                );

                if (!disk.exists()) {
                    ensureDisk(vm);
                }

                // -----------------------------------------
                // QEMU BINARY
                // -----------------------------------------

                File qemu = vm.arch.equals("aarch64")
                        ? armBinary
                        : x86Binary;

                qemu.setExecutable(true, false);

                // -----------------------------------------
                // LAUNCH INTENT
                // -----------------------------------------

                Intent intent = new Intent(
                        this,
                        VmActivity.class
                );

                intent.putExtra(
                        "qemu",
                        qemu.getAbsolutePath()
                );

                intent.putExtra(
                        "prefix",
                        prefix.getAbsolutePath()
                );

                intent.putExtra(
                        "firmware",
                        firmware.getAbsolutePath()
                );

                intent.putExtra(
                        "vars",
                        vars.getAbsolutePath()
                );

                intent.putExtra(
                        "disk",
                        disk.getAbsolutePath()
                );

                intent.putExtra(
                        "iso",
                        vm.installed ? "" : vm.iso
                );

                intent.putExtra("arch", vm.arch);
                intent.putExtra("ram", vm.ram);
                intent.putExtra("cores", vm.cores);

                intent.putExtra("name", vm.name);
                intent.putExtra("vmId", vm.id);

                intent.putExtra(
                        "kvm",
                        new File("/dev/kvm").canRead() &&
                        new File("/dev/kvm").canWrite()
                );

                handler.post(() -> {

                    preparing = false;

                    setGlobalStatus(
                            "Запускаю «" +
                            vm.name +
                            "»…"
                    );

                    refreshMachines();

                    startActivity(intent);
                });

            } catch (Exception e) {

                handler.post(() -> {

                    preparing = false;

                    setGlobalStatus(
                            "Не удалось подготовить QEMU: " +
                            safeMessage(e)
                    );

                    refreshMachines();

                    Toast.makeText(
                            this,
                            safeMessage(e),
                            Toast.LENGTH_LONG
                    ).show();
                });
            }

        }, "WSVM-Prepare").start();
    }

    // =====================================================
    // VIRTUAL DISK
    // =====================================================

    private void ensureDisk(VM vm)
            throws IOException {

        File dir = vmDir(vm);

        if (!dir.exists() && !dir.mkdirs()) {

            throw new IOException(
                    "Не удалось создать каталог виртуального диска"
            );
        }

        File disk = new File(
                dir,
                "disk.raw"
        );

        long required =
                (long) vm.disk *
                1024L *
                1024L *
                1024L;

        try (
                RandomAccessFile raf =
                        new RandomAccessFile(disk, "rw")
        ) {

            if (raf.length() < required) {
                raf.setLength(required);
            }
        }
    }

    // =====================================================
    // PERSISTENCE
    // =====================================================

    private void loadMachines() {

        machines.clear();

        String raw = getPreferences(0)
                .getString("vms", "[]");

        try {

            JSONArray array = new JSONArray(raw);

            for (int i = 0; i < array.length(); i++) {

                VM vm = VM.fromJson(
                        array.getJSONObject(i)
                );

                vm.installed =
                        vm.installed ||
                        getSharedPreferences(
                                "vm-state",
                                0
                        ).getBoolean(vm.id, false);

                if (vm.installed) {

                    vm.state = "ready";

                    vm.statusText =
                            "ОС установлена · запуск с виртуального диска";
                }

                if (vm.state.equals("downloading")) {

                    vm.state = "error";
                    vm.progress = 0;

                    vm.statusText =
                            "Загрузка прервалась. Нажми «Повторить», чтобы скачать ISO заново.";

                    File part = new File(
                            vmDir(vm),
                            "installer.iso.part"
                    );

                    if (part.exists()) {
                        part.delete();
                    }

                } else if (vm.state.equals("importing")) {

                    vm.state = "error";
                    vm.progress = 0;

                    vm.statusText =
                            "Импорт был прерван. Выбери ISO файл заново.";

                    vm.sourceUri = "";
                }

                machines.add(vm);
            }

        } catch (Exception e) {

            Toast.makeText(
                    this,
                    "Не удалось загрузить список VM: " +
                    safeMessage(e),
                    Toast.LENGTH_LONG
            ).show();
        }
    }

    private void saveMachines() {

        if (Looper.myLooper() !=
                Looper.getMainLooper()) {

            handler.post(this::saveMachines);
            return;
        }

        try {

            JSONArray array = new JSONArray();

            for (VM vm : machines) {
                array.put(vm.toJson());
            }

            getPreferences(0)
                    .edit()
                    .putString(
                            "vms",
                            array.toString()
                    )
                    .apply();

        } catch (Exception ignored) {}
    }

    private File vmDir(VM vm) {

        return new File(
                new File(
                        getFilesDir(),
                        "vms"
                ),
                vm.id
        );
    }

    // =====================================================
    // ASSETS
    // =====================================================

    private void copyAssetTree(
            String asset,
            File dest
    ) throws IOException {

        InputStream probe;

        try {

            probe = getAssets().open(asset);

        } catch (IOException isDirectory) {

            probe = null;
        }

        if (probe != null) {

            if (dest.getParentFile() != null) {
                dest.getParentFile().mkdirs();
            }

            try (
                    InputStream in = probe;

                    OutputStream out = new BufferedOutputStream(
                            new FileOutputStream(dest)
                    )
            ) {

                byte[] buffer = new byte[65536];

                int n;

                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                }
            }

            dest.setExecutable(true, false);

            return;
        }

        if (!dest.exists() && !dest.mkdirs()) {

            throw new IOException(
                    "Не удалось создать " + dest
            );
        }

        String[] children = getAssets().list(asset);

        if (children != null) {

            for (String child : children) {

                copyAssetTree(
                        asset + "/" + child,
                        new File(dest, child)
                );
            }
        }
    }

    private void copyFile(
            File src,
            File dst
    ) throws IOException {

        if (!validFile(src)) {

            throw new IOException(
                    "Исходный файл отсутствует: " +
                    src.getAbsolutePath()
            );
        }

        if (dst.getParentFile() != null) {
            dst.getParentFile().mkdirs();
        }

        try (
                InputStream in =
                        new java.io.FileInputStream(src);

                OutputStream out =
                        new FileOutputStream(dst)
        ) {

            byte[] buffer = new byte[65536];

            int n;

            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }

            out.flush();
        }
    }

    private void deleteTree(File file) {

        if (file == null || !file.exists()) {
            return;
        }

        if (file.isDirectory()) {

            File[] files = file.listFiles();

            if (files != null) {

                for (File child : files) {
                    deleteTree(child);
                }
            }
        }

        file.delete();
    }

    // =====================================================
    // HELPERS
    // =====================================================

    private void setGlobalStatus(String message) {

        if (globalStatus != null) {
            globalStatus.setText(message);
        }
    }

    private String safeMessage(Exception e) {

        String message = e.getMessage();

        if (message == null ||
                message.trim().isEmpty()) {

            return e.getClass().getSimpleName();
        }

        return message;
    }

    private String formatBytes(long bytes) {

        if (bytes < 0) {
            return "размер неизвестен";
        }

        double gb =
                bytes /
                (1024.0 * 1024.0 * 1024.0);

        if (gb >= 1.0) {

            return String.format(
                    Locale.US,
                    "%.2f ГБ",
                    gb
            );
        }

        double mb =
                bytes /
                (1024.0 * 1024.0);

        return String.format(
                Locale.US,
                "%.0f МБ",
                mb
        );
    }

    // =====================================================
    // UI HELPERS
    // =====================================================

    private LinearLayout card() {

        LinearLayout c = new LinearLayout(this);

        c.setOrientation(
                LinearLayout.VERTICAL
        );

        c.setPadding(
                dp(16),
                dp(15),
                dp(16),
                dp(15)
        );

        GradientDrawable bg = new GradientDrawable();

        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(18));

        c.setBackground(bg);

        return c;
    }

    private TextView text(
            String value,
            int size,
            int color,
            boolean bold
    ) {

        TextView view = new TextView(this);

        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);

        if (bold) {

            view.setTypeface(
                    Typeface.DEFAULT,
                    Typeface.BOLD
            );
        }

        return view;
    }

    private Button button(String value) {

        Button b = new Button(this);

        b.setText(value);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setMinHeight(dp(44));

        b.setBackgroundTintList(
                ColorStateList.valueOf(0xFF293650)
        );

        return b;
    }

    private LinearLayout.LayoutParams fullWidth() {

        return new LinearLayout.LayoutParams(
                -1,
                -2
        );
    }

    private void addTop(
            LinearLayout parent,
            View child,
            int topDp
    ) {

        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        -1,
                        -2
                );

        params.topMargin = dp(topDp);

        parent.addView(child, params);
    }

    private int dp(int value) {

        return (int) (
                value *
                getResources().getDisplayMetrics().density +
                0.5f
        );
    }
}
