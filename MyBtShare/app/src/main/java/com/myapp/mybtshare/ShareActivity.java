package com.myapp.mybtshare;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 系统分享入口（无界面）。收到 ACTION_SEND / SEND_MULTIPLE 后：
 * 复制文件到私有缓存 → 交给前台服务入队 → 未连接时自动连接默认/最近设备，连上后自动补发。
 */
public class ShareActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent it = getIntent();
        List<Uri> uris = new ArrayList<>();
        if (it != null) {
            String action = it.getAction();
            if (Intent.ACTION_SEND.equals(action)) {
                Uri u = it.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) {
                    uris.add(u);
                }
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                ArrayList<Uri> list = it.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) {
                    uris.addAll(list);
                }
            }
        }

        if (uris.isEmpty()) {
            Toast.makeText(this, "分享内容里没有文件", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        ShareStager.Result staged = ShareStager.stage(this, uris);
        if (staged.empty()) {
            Toast.makeText(this, "读取分享文件失败", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        boolean connected = BtEngine.get().isConnected();
        String target = DeviceStore.autoConnectTarget(this);
        final boolean willConnect = !connected && !target.isEmpty();

        // 先把文件放进队列（未连接会暂存，连上后 flushPending 自动补发）
        TransferService.start(this, ShareStager.buildIntent(this, staged));
        // 未连接则自动连默认地址 / 最近连过的设备；无界面入口不弹选择框
        if (willConnect) {
            TransferService.start(this, new Intent(this, TransferService.class)
                    .setAction(BtConst.ACTION_CONNECT)
                    .putExtra(BtConst.EXTRA_MAC, target));
        }

        String obj = staged.describe();
        String msg;
        if (connected) {
            msg = "正在发送 " + obj;
        } else if (willConnect) {
            msg = "未连接，正在自动连接 " + DeviceStore.label(this, target, "")
                    + "，连上后自动发送 " + obj;
        } else {
            msg = "已排队 " + obj + "，请到设置里填写/扫描对端地址后连接";
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }
}
