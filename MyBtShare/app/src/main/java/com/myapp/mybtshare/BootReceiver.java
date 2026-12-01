package com.myapp.mybtshare;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机自启：设置页开关打开时，开机后拉起前台监听服务。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent intent) {
        if (!Prefs.isAutoStart(c)) {
            return;
        }
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        // 开机广播属于后台启动前台服务的豁免场景
        TransferService.start(c,
                new Intent(c, TransferService.class).setAction(BtConst.ACTION_SYNC));
    }
}
