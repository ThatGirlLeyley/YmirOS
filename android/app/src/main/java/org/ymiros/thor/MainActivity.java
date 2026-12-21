package org.ymiros.thor;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

/**
 * Minimal YmirOS screen for the AYN Thor.
 *
 * Shows status, accepts a firmware request from Cocoon, and calls the
 * QEMU launcher hook when the native QEMU build is bundled later.
 */
public final class MainActivity extends Activity {
    private TextView launchSource;
    private Button startButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        launchSource = findViewById(R.id.launch_source);
        startButton = findViewById(R.id.start_button);

        startButton.setEnabled(QemuLauncher.isBundled(this));
        startButton.setOnClickListener(view -> QemuLauncher.launch(this, firmwareUri()));

        showLaunchRequest();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showLaunchRequest();
    }

    private Uri firmwareUri() {
        Intent intent = getIntent();
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return null;
        }
        return intent.getData();
    }

    private void showLaunchRequest() {
        Uri uri = firmwareUri();
        if (uri != null) {
            launchSource.setText(getString(R.string.cocoon_request, uri.toString()));
        } else {
            launchSource.setText(R.string.no_firmware);
        }
    }
}
