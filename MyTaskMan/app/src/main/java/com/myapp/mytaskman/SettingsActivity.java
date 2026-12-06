package com.myapp.mytaskman;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Toast;

public class SettingsActivity extends Activity {

    private CheckBox cbShowSystem;

    private static final String PREFS = "settings";
    private static final String KEY_SHOW_SYSTEM = "show_system";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        getActionBar().setDisplayHomeAsUpEnabled(true);

        cbShowSystem = (CheckBox) findViewById(R.id.cbShowSystem);
        Button btnSave = (Button) findViewById(R.id.btnSave);

        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        cbShowSystem.setChecked(p.getBoolean(KEY_SHOW_SYSTEM, true));

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
    }

    private void save() {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_SHOW_SYSTEM, cbShowSystem.isChecked())
                .apply();
        Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == android.R.id.home) { finish(); return true; }
        return super.onOptionsItemSelected(item);
    }
}
