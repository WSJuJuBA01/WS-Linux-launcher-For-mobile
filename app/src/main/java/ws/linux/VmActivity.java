package ws.linux;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebView;
import java.io.*;
import java.util.Scanner;

public class VmActivity extends Activity {
    WebView web;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        setContentView(web);
        try (InputStream in = getAssets().open("vm.html")) {
            String html = new Scanner(in, "UTF-8").useDelimiter("\\A").next();
            web.loadDataWithBaseURL("http://127.0.0.1/", html, "text/html", "utf-8", null);
        } catch (IOException e) { finish(); }
    }

    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
