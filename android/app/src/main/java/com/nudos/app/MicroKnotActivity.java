package com.nudos.app;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputFilter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.util.UUID;

public class MicroKnotActivity extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setTitle("Crear un micronudo");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        EditText input = new EditText(this);
        input.setId(android.R.id.edit);
        input.setHint("Ej. Abrir el documento");
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        box.addView(input);
        Button save = new Button(this);
        save.setText("Guardar · 2 min");
        save.setOnClickListener(view -> {
            String title = input.getText().toString().trim();
            if (title.isEmpty()) {
                input.setError("Escribí el primer paso");
                return;
            }
            save.setEnabled(false);
            LockScreenNotifier.enqueue(this, "MICRO", UUID.randomUUID().toString(), title);
            LockScreenPlugin plugin = LockScreenPlugin.getInstance();
            if (plugin != null) plugin.notifyPending();
            Toast.makeText(this, "Micronudo guardado", Toast.LENGTH_SHORT).show();
            finish();
        });
        box.addView(save);
        setContentView(box);
    }
}
