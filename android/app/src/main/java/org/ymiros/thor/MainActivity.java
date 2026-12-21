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
 * QEMU binary with the firmware and an SD image. QEMU's text output is shown on
 * the status line.
 */
public final class MainActivity extends Activity {
    private static final int MAX_OUTPUT_CHARS = 4000;

    private TextView status;
    private TextView launchSource;
    private Button startButton;
    private final StringBuilder output = new StringBuilder();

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

    @Override
    protected void onDestroy() {
        QemuLauncher.stop();
        super.onDestroy();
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
        if (QemuLauncher.isRunning()) {
            QemuLauncher.stop();
            return;
        }
        output.setLength(0);
        status.setText(R.string.starting_qemu);
        startButton.setText(R.string.stop_qemu);
        final Uri uri = firmwareUri();
        new Thread(() -> {
            final String result = QemuLauncher.launch(this, uri, line ->
                    runOnUiThread(() -> appendOutput(line)));
            runOnUiThread(() -> {
                if (result != null) {
                    appendOutput("\n" + result);
                }
                startButton.setText(R.string.start_auroraos);
                startButton.setEnabled(QemuLauncher.isBundled(this));
            });
        }, "qemu-launch").start();
    }

    private void appendOutput(String text) {
        output.append(text);
        if (output.length() > MAX_OUTPUT_CHARS) {
            output.delete(0, output.length() - MAX_OUTPUT_CHARS);
        }
        status.setText(output.toString().trim());
    }
}
