package com.myapp.mybtshare;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;

public class App extends Application {

    public static final String CHANNEL_ID = "btshare";

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                // 旧版本用的是 IMPORTANCE_LOW，系统会把通知文字渲染成灰色；
                // 通道的重要性创建后不能再改，所以发现是低重要性就删掉重建一次。
                NotificationChannel old = nm.getNotificationChannel(CHANNEL_ID);
                if (old != null && old.getImportance() < NotificationManager.IMPORTANCE_DEFAULT) {
                    nm.deleteNotificationChannel(CHANNEL_ID);
                }
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "蓝牙文件传输", NotificationManager.IMPORTANCE_DEFAULT);
                channel.setDescription("蓝牙连接与文件传输状态");
                channel.setSound(null, null);      // 不加声音，进度刷新时不打扰
                channel.enableVibration(false);
                channel.setShowBadge(false);
                nm.createNotificationChannel(channel);
            }
        }
    }
}
