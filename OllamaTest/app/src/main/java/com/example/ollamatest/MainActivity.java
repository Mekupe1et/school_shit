package com.example.ollamatest;

import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ollama4school.Ollama4School;
import com.ollama4school.OllamaOkHttpClient;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final String PREFERENCES = "ollama_chat";
    private static final String DEFAULT_SERVER = "auto";
    private static final String LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK";
    private static final String SYSTEM_PROMPT =
            "You are a patient, helpful tutor for school students. Explain ideas clearly and encourage learning.";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private EditText serverUrlInput;
    private EditText modelInput;
    private EditText messageInput;
    private Button connectButton;
    private Button sendButton;
    private Button newChatButton;
    private Button stopButton;
    private TextView statusText;
    private LinearLayout messagesContainer;
    private ScrollView messagesScroll;
    private ActivityResultLauncher<String> localNetworkPermissionLauncher;
    private Runnable pendingNetworkAction;
    private Ollama4School ollama;
    private String connectedServer;
    private String connectedModel;
    private boolean busy;
    private boolean generating;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        localNetworkPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    Runnable action = pendingNetworkAction;
                    pendingNetworkAction = null;
                    if (granted && action != null) {
                        action.run();
                    } else {
                        setBusy(false);
                        showStatus(getString(R.string.error_local_network_permission), true);
                    }
                });
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_main);

        View root = findViewById(R.id.main);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        serverUrlInput = findViewById(R.id.serverUrlInput);
        modelInput = findViewById(R.id.modelInput);
        messageInput = findViewById(R.id.messageInput);
        connectButton = findViewById(R.id.connectButton);
        sendButton = findViewById(R.id.sendButton);
        newChatButton = findViewById(R.id.newChatButton);
        stopButton = findViewById(R.id.stopButton);
        statusText = findViewById(R.id.statusText);
        messagesContainer = findViewById(R.id.messagesContainer);
        messagesScroll = findViewById(R.id.messagesScroll);

        SharedPreferences preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE);
        serverUrlInput.setText(preferences.getString("server", DEFAULT_SERVER));
        modelInput.setText(preferences.getString("model", ""));

        addMessage(getString(R.string.welcome_message), false);
        connectButton.setOnClickListener(v -> testConnection());
        sendButton.setOnClickListener(v -> sendMessage());
        newChatButton.setOnClickListener(v -> startNewChat());
        stopButton.setOnClickListener(v -> stopGeneration());
        messageInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendMessage();
                return true;
            }
            return false;
        });
    }

    private void testConnection() {
        final String server;
        try {
            server = getServerUrl();
        } catch (IllegalArgumentException e) {
            showStatus(e.getMessage(), true);
            return;
        }

        runWithLocalNetworkPermission(() -> connectToServer(server));
    }

    private void connectToServer(String server) {
        String model = modelInput.getText().toString().trim();
        saveSettings(server, model);
        setBusy(true);
        showStatus(getString(R.string.status_connecting), false);
        executor.execute(() -> {
            try {
                Ollama4School client = createClient(server, model);
                ollama = client;
                connectedServer = server;
                connectedModel = client.getModel();
                saveSettings(server, connectedModel);
                runOnUiThread(() -> {
                    modelInput.setText(client.getModel());
                    setBusy(false);
                    showStatus(getString(R.string.status_connected,
                            client.getModel(), client.getServers().size()), false);
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    setBusy(false);
                    showStatus(getString(R.string.status_connection_failed, errorMessage(e)), true);
                });
            }
        });
    }

    private void sendMessage() {
        if (busy) return;

        final String server;
        try {
            server = getServerUrl();
        } catch (IllegalArgumentException e) {
            showStatus(e.getMessage(), true);
            return;
        }

        String model = modelInput.getText().toString().trim();

        String prompt = messageInput.getText().toString().trim();
        if (prompt.isEmpty()) return;

        runWithLocalNetworkPermission(() -> sendPrompt(server, model, prompt));
    }

    private void sendPrompt(String server, String model, String prompt) {
        saveSettings(server, model);
        messageInput.setText("");
        addMessage(prompt, true);
        setBusy(true);
        generating = true;
        updateStopButton();
        showStatus(getString(R.string.status_generating, model), false);

        StringBuilder answer = new StringBuilder();
        TextView answerView = addMessage("", false);
        executor.execute(() -> {
            try {
                Ollama4School client = getOrConnect(server, model);
                if (model.isEmpty()) {
                    saveSettings(server, client.getModel());
                    runOnUiThread(() -> modelInput.setText(client.getModel()));
                }
                runOnUiThread(() ->
                        showStatus(getString(R.string.status_generating, client.getModel()), false));
                OllamaOkHttpClient.Reply reply = client.askStream(prompt, token ->
                        runOnUiThread(() -> {
                            answer.append(token);
                            answerView.setText(answer);
                            scrollToBottom();
                        }));
                runOnUiThread(() -> {
                    if (answer.length() == 0 && !reply.content.isEmpty()) {
                        answer.append(reply.content);
                        answerView.setText(answer);
                    } else if (answer.length() == 0) {
                        answerView.setText(getString(R.string.empty_answer));
                    }
                    generating = false;
                    updateStopButton();
                    setBusy(false);
                    showStatus(getString(R.string.status_ready), false);
                    scrollToBottom();
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    String error = getString(R.string.error_request_failed, errorMessage(e));
                    if (answer.length() == 0) {
                        answerView.setText(error);
                        answerView.setTextColor(getColor(R.color.error));
                    } else {
                        answer.append("\n\n").append(error);
                        answerView.setText(answer);
                    }
                    generating = false;
                    updateStopButton();
                    setBusy(false);
                    showStatus(getString(R.string.status_request_failed), true);
                    scrollToBottom();
                });
            }
        });
    }

    private Ollama4School getOrConnect(String server, String model) throws IOException {
        if (ollama == null || !server.equals(connectedServer) || !model.equals(connectedModel)) {
            Ollama4School client = createClient(server, model);
            ollama = client;
            connectedServer = server;
            connectedModel = client.getModel();
        }
        return ollama;
    }

    private Ollama4School createClient(String server, String model) throws IOException {
        Ollama4School client = "auto".equalsIgnoreCase(server)
                ? Ollama4School.connect(this)
                : Ollama4School.connect(this, server);
        client.setSystemPrompt(SYSTEM_PROMPT);
        if (!model.isEmpty()) {
            client.setModel(model);
        }
        return client;
    }

    private void startNewChat() {
        if (busy) return;
        if (ollama != null) {
            ollama.reset();
        }
        messagesContainer.removeAllViews();
        addMessage(getString(R.string.welcome_message), false);
        showStatus(getString(R.string.status_ready), false);
    }

    private void stopGeneration() {
        if (generating && ollama != null) {
            ollama.cancel();
            stopButton.setEnabled(false);
            showStatus(getString(R.string.status_stopping), false);
        }
    }

    private void updateStopButton() {
        stopButton.setEnabled(generating && ollama != null);
    }

    private void runWithLocalNetworkPermission(Runnable action) {
        if (Build.VERSION.SDK_INT < 37
                || checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            action.run();
            return;
        }

        pendingNetworkAction = action;
        setBusy(true);
        showStatus(getString(R.string.status_requesting_local_network_permission), false);
        localNetworkPermissionLauncher.launch(LOCAL_NETWORK_PERMISSION);
    }

    private String getServerUrl() {
        String value = serverUrlInput.getText().toString().trim();
        if (value.isEmpty() || "auto".equalsIgnoreCase(value)) {
            return "auto";
        }
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme();
        if (value.isEmpty() || uri.getHost() == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getQuery() != null || uri.getFragment() != null
                || (uri.getPath() != null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath()))) {
            throw new IllegalArgumentException(getString(R.string.error_invalid_server));
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private void saveSettings(String server, String model) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                .putString("server", server)
                .putString("model", model)
                .apply();
    }

    private TextView addMessage(String text, boolean user) {
        TextView bubble = new TextView(this);
        bubble.setText(text);
        bubble.setTextSize(15);
        bubble.setTextColor(getColor(user ? R.color.user_message_text : R.color.text_primary));
        bubble.setBackgroundResource(user ? R.drawable.bg_user_bubble : R.drawable.bg_assistant_bubble);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        bubble.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.78f));
        bubble.setTextIsSelectable(true);
        LinearLayout.LayoutParams bubbleParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        bubbleParams.gravity = user ? Gravity.END : Gravity.START;
        bubbleParams.topMargin = dp(5);
        bubbleParams.bottomMargin = dp(5);
        messagesContainer.addView(bubble, bubbleParams);
        scrollToBottom();
        return bubble;
    }

    private void setBusy(boolean value) {
        busy = value;
        connectButton.setEnabled(!value);
        sendButton.setEnabled(!value);
        newChatButton.setEnabled(!value);
        sendButton.setAlpha(value ? 0.6f : 1f);
        connectButton.setAlpha(value ? 0.6f : 1f);
        newChatButton.setAlpha(value ? 0.6f : 1f);
        updateStopButton();
    }

    private void showStatus(String text, boolean error) {
        statusText.setText(text);
        statusText.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
    }

    private void scrollToBottom() {
        messagesScroll.post(() -> messagesScroll.fullScroll(View.FOCUS_DOWN));
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String errorMessage(IOException e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty() ? "Unknown error" : message;
    }
}
