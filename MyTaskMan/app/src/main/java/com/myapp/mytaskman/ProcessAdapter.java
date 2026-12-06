package com.myapp.mytaskman;

import android.content.Context;
import android.graphics.Color;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** ListView 适配器：图标 + 名称 + 内存/PID + 多选复选框 */
public class ProcessAdapter extends BaseAdapter {
    private final Context ctx;
    private final LayoutInflater inflater;
    private List<ProcessInfo> data;

    public ProcessAdapter(Context ctx, List<ProcessInfo> data) {
        this.ctx = ctx;
        this.inflater = (LayoutInflater) ctx.getSystemService(Context.LAYOUT_INFLATER_SERVICE);
        this.data = data != null ? data : new ArrayList<ProcessInfo>();
    }

    public void setData(List<ProcessInfo> data) {
        this.data = data != null ? data : new ArrayList<ProcessInfo>();
        notifyDataSetChanged();
    }

    public List<ProcessInfo> getData() { return data; }

    /** 根据选中状态设置行背景 */
    private static void applyRowBackground(View row, boolean selected) {
        row.setBackgroundColor(selected ? Color.parseColor("#E8EAF6") : Color.TRANSPARENT);
    }

    @Override public int getCount() { return data.size(); }
    @Override public Object getItem(int position) { return data.get(position); }
    @Override public long getItemId(int position) { return position; }

    static class VH {
        ImageView icon;
        TextView name;
        TextView cpu;
        TextView mem;
        TextView pid;
        CheckBox check;
    }

    @Override
    public View getView(final int position, View convertView, ViewGroup parent) {
        VH h;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_process, parent, false);
            h = new VH();
            h.icon = (ImageView) convertView.findViewById(R.id.icon);
            h.name = (TextView) convertView.findViewById(R.id.name);
            h.cpu = (TextView) convertView.findViewById(R.id.cpu);
            h.mem = (TextView) convertView.findViewById(R.id.mem);
            h.pid = (TextView) convertView.findViewById(R.id.pid);
            h.check = (CheckBox) convertView.findViewById(R.id.check);
            convertView.setTag(h);
        } else {
            h = (VH) convertView.getTag();
        }
        final View row = convertView;

        final ProcessInfo pi = data.get(position);
        if (pi.icon != null) {
            h.icon.setImageDrawable(pi.icon);
        } else {
            h.icon.setImageResource(R.drawable.ic_app_default);
        }
        // 聚合行标注进程数，便于区分单进程/多进程应用
        h.name.setText(pi.displayName() + (pi.processCount > 1 ? "  (" + pi.processCount + ")" : ""));

        // CPU：>=0.1 显示一位小数，否则显示 0%
        h.cpu.setText(pi.cpuPercent >= 0.05
                ? String.format(java.util.Locale.US, "%.1f%%", pi.cpuPercent) : "0%");
        // 内存
        h.mem.setText(pi.memoryKb >= 1024
                ? (pi.memoryKb / 1024) + "M" : pi.memoryKb + "K");
        h.pid.setText(String.valueOf(pi.pid));

        // 行背景：选中高亮
        applyRowBackground(convertView, pi.selected);

        // 关键：先移除 listener 再设置，避免复用时触发错误回调
        h.check.setOnCheckedChangeListener(null);
        h.check.setChecked(pi.selected);
        h.check.setOnCheckedChangeListener((buttonView, isChecked) -> {
            pi.selected = isChecked;
            applyRowBackground(row, isChecked);
        });
        // 不在行 View 上设置点击监听——它会拦截复选框点击。
        // 整行点击改由 ListView 的 setOnItemClickListener 处理（见 MainActivity）。
        return convertView;
    }
}
