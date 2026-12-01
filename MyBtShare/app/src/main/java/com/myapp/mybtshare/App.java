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
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "蓝牙文件传输", NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("蓝牙连接与文件传输状态");
                channel.setSound(null, null);
                nm.createNotificationChannel(channel);
            }
        }
    }
}
