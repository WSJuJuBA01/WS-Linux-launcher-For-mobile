
package ws.linux;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;

public final class LinuxStore {
    private static final String PREFS = "ws-linux-state";
    private static final String KEY_ENVS = "environments";
    private static final String KEY_SESSION_ID = "session_id";
    private static final String KEY_SESSION_PID = "session_pid";
    private static final String KEY_SESSION_RUNNING = "session_running";
    private static final String KEY_INSTALLER_RUNNING = "installer_running";
    private static final String KEY_INSTALLER_PID = "installer_pid";

    private LinuxStore() {}

    public static final class Env {
        public String id = "";
        public String name = "Linux";
        public String distro = "debian";
        public String distroTitle = "Debian";
        public String url = "";
        public String sha256 = "";
        public String state = "queued";
        public String status = "Ожидает установки";
        public int progress = 0;
        public long downloaded = 0;
        public long totalBytes = -1;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("distro", distro);
            o.put("distroTitle", distroTitle);
            o.put("url", url);
            o.put("sha256", sha256);
            o.put("state", state);
            o.put("status", status);
            o.put("progress", progress);
            o.put("downloaded", downloaded);
            o.put("totalBytes", totalBytes);
            return o;
        }

        static Env fromJson(JSONObject o) {
            Env e = new Env();
            e.id = o.optString("id", "");
            e.name = o.optString("name", "Linux");
            e.distro = o.optString("distro", "debian");
            e.distroTitle = o.optString("distroTitle", e.distro);
            e.url = o.optString("url", "");
            e.sha256 = o.optString("sha256", "");
            e.state = o.optString("state", "error");
            e.status = o.optString("status", "Состояние неизвестно");
            e.progress = o.optInt("progress", 0);
            e.downloaded = o.optLong("downloaded", 0);
            e.totalBytes = o.optLong("totalBytes", -1);
            return e;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized ArrayList<Env> load(Context context) {
        ArrayList<Env> result = new ArrayList<>();
        String raw = prefs(context).getString(KEY_ENVS, "[]");

        try {
            JSONArray array = new JSONArray(raw);

            for (int i = 0; i < array.length(); i++) {
                Env e = Env.fromJson(array.getJSONObject(i));
                if (!e.id.isEmpty()) result.add(e);
            }

        } catch (Exception ignored) {}

        return result;
    }

    public static synchronized void save(Context context, ArrayList<Env> envs) {
        JSONArray array = new JSONArray();

        try {
            for (Env e : envs) array.put(e.toJson());

            prefs(context).edit()
                .putString(KEY_ENVS, array.toString())
                .apply();

        } catch (Exception ignored) {}
    }

    public static synchronized void upsert(Context context, Env changed) {
        ArrayList<Env> all = load(context);
        boolean replaced = false;

        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(changed.id)) {
                all.set(i, changed);
                replaced = true;
                break;
            }
        }

        if (!replaced) all.add(changed);

        save(context, all);
    }

    public static synchronized Env find(Context context, String id) {
        for (Env e : load(context)) {
            if (e.id.equals(id)) return e;
        }
        return null;
    }

    public static synchronized void remove(Context context, String id) {
        ArrayList<Env> all = load(context);
        ArrayList<Env> kept = new ArrayList<>();

        for (Env e : all) {
            if (!e.id.equals(id)) kept.add(e);
        }

        save(context, kept);
    }

    public static void setSession(
        Context context,
        String id,
        long pid,
        boolean running
    ) {
        prefs(context).edit()
            .putString(KEY_SESSION_ID, running ? id : "")
            .putLong(KEY_SESSION_PID, running ? pid : -1)
            .putBoolean(KEY_SESSION_RUNNING, running)
            .apply();
    }

    public static String activeSessionId(Context context) {
        SharedPreferences p = prefs(context);

        if (!p.getBoolean(KEY_SESSION_RUNNING, false)) return "";

        String id = p.getString(KEY_SESSION_ID, "");
        long pid = p.getLong(KEY_SESSION_PID, -1);

        if (id.isEmpty() || pid <= 0) return "";

        File commandLine = new File("/proc/" + pid + "/cmdline");

        if (!commandLine.isFile()) {
            setSession(context, "", -1, false);
            return "";
        }

        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(
                commandLine.toPath()
            );

            String command = new String(
                bytes,
                java.nio.charset.StandardCharsets.UTF_8
            );

            if (!command.contains("libwspty.so")) {
                setSession(context, "", -1, false);
                return "";
            }

        } catch (Exception e) {
            setSession(context, "", -1, false);
            return "";
        }

        return id;
    }

    public static boolean isSessionRunning(Context context, String id) {
        return id != null && id.equals(activeSessionId(context));
    }

    public static void setInstallerActive(Context context, boolean active) {
        prefs(context).edit()
            .putBoolean(KEY_INSTALLER_RUNNING, active)
            .putInt(
                KEY_INSTALLER_PID,
                active ? android.os.Process.myPid() : -1
            )
            .apply();
    }

    public static boolean isInstallerActive(Context context) {
        SharedPreferences p = prefs(context);

        if (!p.getBoolean(KEY_INSTALLER_RUNNING, false)) return false;

        int pid = p.getInt(KEY_INSTALLER_PID, -1);

        return pid > 0
            && pid == android.os.Process.myPid()
            && new File("/proc/" + pid + "/cmdline").exists();
    }
}
