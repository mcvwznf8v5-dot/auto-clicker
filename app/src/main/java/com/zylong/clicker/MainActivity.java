package com.zylong.clicker;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 设置页：引导开启无障碍服务与悬浮窗权限，并显示当前状态。
 * 真正的功能都在 ClickService 里。
 */
public class MainActivity extends Activity {

    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(28), pad, dp(24));

        TextView title = new TextView(this);
        title.setText("连点器");
        title.setTextSize(26);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(0, dp(14), 0, dp(18));
        root.addView(status);

        Button overlay = new Button(this);
        overlay.setText("① 授予「显示在其他应用上层」权限");
        overlay.setAllCaps(false);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception ignored) {
                }
            }
        });
        root.addView(overlay);

        Button acc = new Button(this);
        acc.setText("② 打开「无障碍」设置，找到「连点器」并开启");
        acc.setAllCaps(false);
        acc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception ignored) {
                }
            }
        });
        root.addView(acc);

        TextView help = new TextView(this);
        help.setTextSize(13);
        help.setLineSpacing(dp(4), 1f);
        help.setPadding(0, dp(20), 0, 0);
        help.setText(
                "用法\n" +
                "1. 两个权限都开好后，屏幕上会出现蓝色「点」悬浮球（没有就退出重进一次）\n" +
                "2. 把球拖到你要点的位置（比如「立即购买」），轻点球打开面板\n" +
                "3. 点「取当前点」记录这个坐标；最多记 3 个点，会轮流点\n" +
                "4. 用「间隔」调点击频率（默认 100ms），「延迟」是点「开始」后等几秒再点\n" +
                "5. 点「开始连点」→ 球会消失，左上角出现红色「停止」按钮\n" +
                "6. 想停就点红色按钮，球会回来\n\n" +
                "注意事项\n" +
                "· 坐标是绝对屏幕位置：换页面、换分辨率、转屏后都要重新取点\n" +
                "· 一键启动后请自己看着点，别让它乱点其他界面\n" +
                "· 这是通过系统无障碍模拟点击实现的，部分平台会检测自动化，\n" +
                "  可能被限流／砍单／封号，风险自行评估\n" +
                "· 本工具只做模拟点击，不涉及任何绕过验证码或接口的手段");
        help.setMovementMethod(new ScrollingMovementMethod());
        root.addView(help);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    private void updateStatus() {
        boolean acc = isAccessibilityOn();
        boolean ov = Settings.canDrawOverlays(this);
        status.setText("无障碍服务：" + (acc ? "已开启 ✅" : "未开启 ❌")
                + "\n悬浮窗权限：" + (ov ? "已授予 ✅" : "未授予 ❌"));
    }

    private boolean isAccessibilityOn() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String me = getPackageName() + "/";
            return enabled.contains(me);
        } catch (Exception e) {
            return false;
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
