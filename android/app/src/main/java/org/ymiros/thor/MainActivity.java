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
 * Shows status, accepts a firmware request from Cocoon, and starts the bundled
 * QEMU binary. This first version runs "qemu-system-arm -version" to show that
 * the binary works.
 */
public final class MainActivity extends Activity {
    private TextView status;
    private TextView launchSource;
    private Button startButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        status = findViewById(R.id.status);
        launchSource = findViewById(R.id.launch_source);
        startButton = findViewById(R.id.start_button);

        boolean bundled = QemuLauncher.isBundled(this);
        status.setText(bundled ? R.string.qemu_ready : R.string.qemu_missing);
        startButton.setEnabled(bundled);
        startButton.setOnClickListener(view -> startQemu());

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

    private void startQemu() {
        startButton.setEnabled(false);
        status.setText(R.string.starting_qemu);
        final Uri uri = firmwareUri();
        new Thread(() -> {
            final String result = QemuLauncher.launch(this, uri);
            runOnUiThread(() -> {
                if (result == null) {
                    status.setText(R.string.qemu_missing);
                } else {
                    status.setText(result);
                }
                startButton.setEnabled(QemuLauncher.isBundled(this));
            });
        }, "qemu-launch").start();
    }
}
