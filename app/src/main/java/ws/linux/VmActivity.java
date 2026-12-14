package ws.linux;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.webkit.WebView;
import java.io.*;
import java.util.Scanner;

public class VmActivity extends Activity {
    WebView web;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        hideSystemUi();
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        setContentView(web);
        try (InputStream in = getAssets().open("vm.html")) {
            String html = new Scanner(in, "UTF-8").useDelimiter("\\A").next();
            web.loadDataWithBaseURL("http://127.0.0.1/", html, "text/html", "utf-8", null);
        } catch (IOException e) { finish(); }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
