
package ws.linux;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.UUID;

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
            "debian", "Debian 13 · Trixie",
            "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz",
            "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918"
        ),
        new Distro(
            "ubuntu", "Ubuntu 24.04 LTS",
            "https://github.com/termux/proot-distro/releases/download/v4.18.0/ubuntu-noble-aarch64-pd-v4.18.0.tar.xz",
            "91acaa786b8e2fbba56a9fd0f8a1188cee482b5c7baeed707b29ddaa9a294daa"
        ),
        new Distro(
            "archlinux", "Arch Linux ARM",
            "https://github.com/termux/proot-distro/releases/download/v4.29.0/archlinux-aarch64-pd-v4.29.0.tar.xz",
            "08d74365213e647c558e561b0a2a7afb6fa3dfe345a1994c62ccac5af1a1cdc6"
        )
    };

    private FrameLayout frame;
    private ScrollView scroll;
    private LinearLayout list;
    private TextView emptyText;
    private TextView globalStatus;
    private BroadcastReceiver receiver;

    private static class Distro {
        final String alias, title, url, sha256;

        Distro(String alias, String title, String url, String sha256) {
            this.alias = alias;
            this.title = title;
            this.url = url;
            this.sha256 = sha256;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildHome();
        registerUpdates();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshEnvironments();
    }

    @Override
    protected void onDestroy() {
        if (receiver != null) {
            try {
                unregisterReceiver(receiver);
            } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    private void registerUpdates() {
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                refreshEnvironments();
            }
        };

        IntentFilter filter = new IntentFilter();
        filter.addAction(LinuxInstallService.ACTION_UPDATED);
        filter.addAction(LinuxSessionService.ACTION_CHANGED);

        registerReceiver(receiver, filter);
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

        addTop(
            content,
            text("Linux-окружения · PRoot", 14, C_MUTED, false),
            3
        );

        globalStatus = text(
            "Создайте Linux-систему. Rootfs загрузится автоматически.",
            12,
            0xFFB7C7E8,
            false
        );

        addTop(content, globalStatus, 18);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        addTop(content, list, 16);

        emptyText = text(
            "Создайте Linux в «+».\n\nЗдесь появятся ваши Debian, Ubuntu или Arch.",
            16,
            C_MUTED,
            false
        );
        emptyText.setGravity(Gravity.CENTER);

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
        fab.setOnClickListener(v -> showCreateDialog());

        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(
            dp(64),
            dp(64),
            Gravity.BOTTOM | Gravity.RIGHT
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
        name.setText("Linux " + (LinuxStore.load(this).size() + 1));
        name.setHint("Например, Debian рабочий");
        box.addView(name, fullWidth());

        addTop(
            box,
            text("Дистрибутив · ARM64", 13, C_MUTED, true),
            14
        );

        Spinner spinner = new Spinner(this);

        String[] names = new String[DISTROS.length];
        for (int i = 0; i < DISTROS.length; i++) {
            names[i] = DISTROS[i].title;
        }

        spinner.setAdapter(new ArrayAdapter<>(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            names
        ));

        box.addView(spinner, fullWidth());

        addTop(
            box,
            text(
                "Установка продолжится в фоне. После загрузки rootfs можно запускать терминал и устанавливать XFCE или KDE.",
                12,
                C_MUTED,
                false
            ),
            12
        );

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("Создать Linux")
            .setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Создать", null)
            .create();

        dialog.setOnShowListener(d ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {

                    String entered = name.getText().toString().trim();
                    if (entered.isEmpty()) entered = "Linux";

                    Distro distro = DISTROS[
                        spinner.getSelectedItemPosition()
                    ];

                    LinuxStore.Env env = new LinuxStore.Env();
                    env.id = UUID.randomUUID().toString();
                    env.name = entered;
                    env.distro = distro.alias;
                    env.distroTitle = distro.title;
                    env.url = distro.url;
                    env.sha256 = distro.sha256;
                    env.state = "queued";
                    env.status = "Добавлено в очередь установки…";

                    LinuxStore.upsert(this, env);
                    refreshEnvironments();

                    LinuxInstallService.startInstall(this, env);
                    dialog.dismiss();
                })
        );

        dialog.show();
    }

    private void refreshEnvironments() {
        if (list == null) return;

        int previousScroll = scroll == null ? 0 : scroll.getScrollY();
        list.removeAllViews();

        ArrayList<LinuxStore.Env> environments =
            LinuxStore.load(this);

        if (!LinuxStore.isInstallerActive(this)) {
            for (LinuxStore.Env env : environments) {
                if ("downloading".equals(env.state)
                    || "verifying".equals(env.state)
                    || "extracting".equals(env.state)
                    || "queued".equals(env.state)) {

                    env.state = "error";
                    env.progress = 0;
                    env.status =
                        "Установка была прервана системой. Нажми «Повторить установку».";

                    LinuxStore.upsert(this, env);
                }
            }

            environments = LinuxStore.load(this);
        }

        if (environments.isEmpty()) {
            list.addView(
                emptyText,
                new LinearLayout.LayoutParams(-1, dp(360))
            );

        } else {
            String activeId = LinuxStore.activeSessionId(this);

            if (!activeId.isEmpty()) {
                LinuxStore.Env active = LinuxStore.find(this, activeId);

                globalStatus.setText(active == null
                    ? "Linux работает в фоне. Откройте окружение, чтобы вернуться."
                    : "В фоне работает «" + active.name + "». Можно вернуться в любой момент.");

            } else {
                globalStatus.setText(
                    "Создайте Linux-систему. Rootfs загрузится автоматически."
                );
            }

            for (LinuxStore.Env env : environments) {
                addEnvironmentCard(env, activeId);
            }
        }

        if (scroll != null) {
            scroll.post(() -> scroll.scrollTo(0, previousScroll));
        }
    }

    private void addEnvironmentCard(
        LinuxStore.Env env,
        String activeId
    ) {
        LinearLayout card = card();

        LinearLayout.LayoutParams cardParams =
            new LinearLayout.LayoutParams(-1, -2);
        cardParams.bottomMargin = dp(12);
        list.addView(card, cardParams);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(titleRow);

        titleRow.addView(
            text(env.name, 18, C_TEXT, true),
            new LinearLayout.LayoutParams(0, -2, 1)
        );

        titleRow.addView(text("ARM64", 11, C_ACCENT, true));

        addTop(card, text(env.distroTitle, 13, C_MUTED, false), 5);

        addTop(
            card,
            text("PRoot · Linux userland · Android kernel", 11, C_MUTED, false),
            4
        );

        boolean active = env.id.equals(activeId);

        int statusColor = "ready".equals(env.state) ? C_GREEN
            : "error".equals(env.state) ? C_RED
            : active ? C_GREEN : C_ORANGE;

        String shownStatus = active
            ? "Linux работает в фоне · можно вернуться"
            : env.status;

        TextView status = text(shownStatus, 12, statusColor, false);
        status.setLineSpacing(dp(2), 1f);
        addTop(card, status, 10);

        if ("downloading".equals(env.state)
            || "verifying".equals(env.state)) {

            ProgressBar p = new ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal
            );

            p.setMax(100);
            p.setIndeterminate(env.progress < 0);

            if (env.progress >= 0) p.setProgress(env.progress);

            addTop(card, p, 7);

        } else if ("extracting".equals(env.state)) {

            ProgressBar p = new ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal
            );

            p.setIndeterminate(true);
            addTop(card, p, 7);

        } else if ("ready".equals(env.state)) {

            ProgressBar p = new ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal
            );

            p.setMax(100);
            p.setProgress(100);
            addTop(card, p, 7);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(actions, topParams(12));

        Button main = button(mainActionLabel(env, active));

        actions.addView(
            main,
            new LinearLayout.LayoutParams(0, dp(46), 1)
        );

        boolean installing =
            "downloading".equals(env.state)
            || "verifying".equals(env.state)
            || "extracting".equals(env.state)
            || "queued".equals(env.state);

        main.setEnabled(!installing);
        main.setOnClickListener(v -> onMainAction(env, active));

        if (installing) {
            Button cancel = button("Отмена");

            LinearLayout.LayoutParams cp =
                new LinearLayout.LayoutParams(dp(90), dp(46));

            cp.leftMargin = dp(7);
            actions.addView(cancel, cp);

            cancel.setOnClickListener(v ->
                LinuxInstallService.cancelInstall(this, env.id)
            );

        } else if (active) {
            Button stop = button("Стоп");

            LinearLayout.LayoutParams sp =
                new LinearLayout.LayoutParams(dp(78), dp(46));

            sp.leftMargin = dp(7);
            actions.addView(stop, sp);

            stop.setOnClickListener(v ->
                new AlertDialog.Builder(this)
                    .setMessage("Остановить Linux «" + env.name + "»?")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton(
                        "Остановить",
                        (d, w) -> LinuxSessionService.stopSession(this)
                    )
                    .show()
            );

        } else {
            Button delete = button("Удалить");

            LinearLayout.LayoutParams deleteParams =
                new LinearLayout.LayoutParams(dp(90), dp(46));

            deleteParams.leftMargin = dp(7);
            actions.addView(delete, deleteParams);

            delete.setOnClickListener(v -> confirmDelete(env));
        }
    }

    private String mainActionLabel(
        LinuxStore.Env env,
        boolean active
    ) {
        if (active) return "↩ Вернуться";
        if ("ready".equals(env.state)) return "▶ Запустить Linux";
        if ("error".equals(env.state)) return "Повторить установку";
        if ("downloading".equals(env.state)) return "Загружается…";
        if ("verifying".equals(env.state)) return "Проверка…";
        if ("extracting".equals(env.state)) return "Распаковка…";
        return "Подготовка…";
    }

    private void onMainAction(
        LinuxStore.Env env,
        boolean active
    ) {
        if (active) {
            openSession(env.id);
            return;
        }

        if ("ready".equals(env.state)) {
            String current = LinuxStore.activeSessionId(this);

            if (!current.isEmpty() && !current.equals(env.id)) {
                new AlertDialog.Builder(this)
                    .setMessage(
                        "Уже работает другое Linux-окружение. Остановить его и запустить «"
                            + env.name + "»?"
                    )
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Переключить", (d, w) -> {
                        LinuxSessionService.stopSession(this);

                        new android.os.Handler().postDelayed(
                            () -> startSession(env),
                            500
                        );
                    })
                    .show();

            } else {
                startSession(env);
            }

        } else if ("error".equals(env.state)) {
            LinuxInstallService.startInstall(this, env);
        }
    }

    private void startSession(LinuxStore.Env env) {
        LinuxSessionService.startSession(this, env);
        openSession(env.id);
    }

    private void openSession(String id) {
        Intent i = new Intent(this, ProotActivity.class);
        i.putExtra("envId", id);
        startActivity(i);
    }

    private void confirmDelete(LinuxStore.Env env) {
        new AlertDialog.Builder(this)
            .setMessage(
                "Удалить «" + env.name
                    + "» вместе со всеми установленными пакетами и файлами?"
            )
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить", (d, w) -> {
                LinuxInstallService.cancelInstall(this, env.id);
                LinuxStore.remove(this, env.id);

                new Thread(() ->
                    deleteTree(new File(
                        new File(getFilesDir(), "linux-envs"),
                        env.id
                    ))
                ).start();

                refreshEnvironments();
            })
            .show();
    }

    private void deleteTree(File file) {
        if (file == null) return;

        try {
            boolean exists =
                file.exists() || Files.isSymbolicLink(file.toPath());

            if (!exists) return;

            if (file.isDirectory()
                && !Files.isSymbolicLink(file.toPath())) {

                File[] children = file.listFiles();

                if (children != null) {
                    for (File child : children) deleteTree(child);
                }
            }

        } catch (Exception ignored) {}

        file.delete();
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

        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);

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
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private LinearLayout.LayoutParams topParams(int topDp) {
        LinearLayout.LayoutParams p =
            new LinearLayout.LayoutParams(-1, -2);

        p.topMargin = dp(topDp);
        return p;
    }

    private void addTop(
        LinearLayout parent,
        View child,
        int topDp
    ) {
        parent.addView(child, topParams(topDp));
    }

    private int dp(int value) {
        return (int) (
            value * getResources().getDisplayMetrics().density + 0.5f
        );
    }
}
