
package ws.linux;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.webkit.WebSettings;
import android.webkit.WebView;

public class DesktopActivity extends Activity {

    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        getWindow().addFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(3), dp(8), dp(3));
        top.setBackgroundColor(0xFF151B28);

        Button back = new Button(this);
        back.setText("← Терминал");
        back.setTextSize(11);
        back.setAllCaps(false);

        top.addView(
            back,
            new LinearLayout.LayoutParams(-2, dp(44))
        );

        back.setOnClickListener(v -> finish());

        TextView title = new TextView(this);
        String name = getIntent().getStringExtra("name");

        title.setText(
            name == null ? "Рабочий стол Linux" : name
        );

        title.setTextColor(Color.WHITE);
        title.setTextSize(12);
        title.setPadding(dp(10), 0, 0, 0);

        top.addView(
            title,
            new LinearLayout.LayoutParams(0, -2, 1)
        );

        Button reconnect = new Button(this);
        reconnect.setText("Переподключить");
        reconnect.setTextSize(10);
        reconnect.setAllCaps(false);

        top.addView(
            reconnect,
            new LinearLayout.LayoutParams(-2, dp(44))
        );

        reconnect.setOnClickListener(v -> {
            if (web != null) web.reload();
        });

        root.addView(
            top,
            new LinearLayout.LayoutParams(-1, dp(50))
        );

        web = new WebView(this);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);

        web.setBackgroundColor(Color.BLACK);

        root.addView(
            web,
            new LinearLayout.LayoutParams(-1, 0, 1)
        );

        setContentView(root);

        web.loadUrl("file:///android_asset/vm.html");
    }

    private int dp(int value) {
        return (int) (
            value * getResources().getDisplayMetrics().density + 0.5f
        );
    }

    @Override
    public void onBackPressed() {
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

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);

        if (focused) {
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
}
