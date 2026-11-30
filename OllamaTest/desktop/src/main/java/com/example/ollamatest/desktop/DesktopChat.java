package com.example.ollamatest.desktop;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DesktopChat {
    private static final String DEFAULT_SERVER = "http://localhost:11434";
    private static final String DEFAULT_MODEL = "lfm2.5:8b";
    private static final Gson GSON = new Gson();

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Preferences preferences = Preferences.userNodeForPackage(DesktopChat.class);
    private final List<JsonObject> history = new ArrayList<>();
    private final JTextField serverField = new JTextField(25);
    private final JTextField modelField = new JTextField(14);
    private final JTextField promptField = new JTextField();
    private final JTextArea conversation = new JTextArea();
    private final JLabel status = new JLabel("Ready to chat");
    private final JButton connectButton = new JButton("Test connection");
    private final JButton sendButton = new JButton("Send");
    private String activeServer;
    private String activeModel;
    private boolean busy;

    private DesktopChat() {
        serverField.setText(preferences.get("server", DEFAULT_SERVER));
        modelField.setText(preferences.get("model", DEFAULT_MODEL));
        createWindow();
    }

    private void createWindow() {
        JFrame frame = new JFrame("Ollama Chat");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setMinimumSize(new Dimension(620, 480));
        frame.setSize(800, 620);
        frame.setLocationByPlatform(true);

        JPanel connection = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        connection.add(new JLabel("Server"));
        connection.add(serverField);
        connection.add(new JLabel("Model"));
        connection.add(modelField);
        connection.add(connectButton);

        conversation.setEditable(false);
        conversation.setLineWrap(true);
        conversation.setWrapStyleWord(true);
        conversation.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        conversation.setMargin(new java.awt.Insets(12, 12, 12, 12));

        JPanel composer = new JPanel(new BorderLayout(8, 0));
        composer.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        composer.add(promptField, BorderLayout.CENTER);
        composer.add(sendButton, BorderLayout.EAST);

        JPanel footer = new JPanel(new BorderLayout());
        footer.setBorder(BorderFactory.createEmptyBorder(0, 10, 8, 10));
        footer.add(status, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(composer, BorderLayout.CENTER);
        bottom.add(footer, BorderLayout.SOUTH);

        frame.add(connection, BorderLayout.NORTH);
        frame.add(new JScrollPane(conversation), BorderLayout.CENTER);
        frame.add(bottom, BorderLayout.SOUTH);

        connectButton.addActionListener(event -> testConnection());
        sendButton.addActionListener(event -> sendMessage());
        promptField.addActionListener(event -> sendMessage());
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                executor.shutdownNow();
            }
        });
        frame.setVisible(true);
    }

    private void testConnection() {
        final String server;
        try {
            server = getServer();
        } catch (IllegalArgumentException e) {
            setStatus(e.getMessage(), true);
            return;
        }

        String model = modelField.getText().trim();
        setBusy(true);
        setStatus("Checking Ollama connection...", false);
        executor.execute(() -> {
            try {
                String version = get(server + "/api/version").get("version").getAsString();
                setStatus("Connected to Ollama " + version, false);
            } catch (IOException | RuntimeException e) {
                setStatus("Connection failed: " + errorMessage(e), true);
            } finally {
                setBusy(false);
            }
        });
        saveSettings(server, model);
    }

    private void sendMessage() {
        if (busy) {
            return;
        }

        final String server;
        try {
            server = getServer();
        } catch (IllegalArgumentException e) {
            setStatus(e.getMessage(), true);
            return;
        }

        String model = modelField.getText().trim();
        String prompt = promptField.getText().trim();
        if (model.isEmpty()) {
            setStatus("Enter a model name, such as llama3.2", true);
            modelField.requestFocusInWindow();
            return;
        }
        if (prompt.isEmpty()) {
            return;
        }

        promptField.setText("");
        appendText("You: " + prompt + "\n\nAssistant: ");
        setBusy(true);
        setStatus("Generating with " + model + "...", false);
        saveSettings(server, model);

        executor.execute(() -> {
            try {
                if (!server.equals(activeServer) || !model.equals(activeModel)) {
                    history.clear();
                    activeServer = server;
                    activeModel = model;
                }

                JsonObject userMessage = new JsonObject();
                userMessage.addProperty("role", "user");
                userMessage.addProperty("content", prompt);
                history.add(userMessage);

                JsonObject request = new JsonObject();
                request.addProperty("model", model);
                request.add("messages", messages());
                request.addProperty("stream", true);

                StringBuilder answer = new StringBuilder();
                stream(server + "/api/chat", request, answer);

                JsonObject assistantMessage = new JsonObject();
                assistantMessage.addProperty("role", "assistant");
                assistantMessage.addProperty("content", answer.toString());
                history.add(assistantMessage);
                appendText("\n\n");
                setStatus("Ready to chat", false);
            } catch (IOException | RuntimeException e) {
                if (!history.isEmpty()) {
                    history.remove(history.size() - 1);
                }
                appendText("\n\nRequest failed: " + errorMessage(e) + "\n\n");
                setStatus("The message could not be completed", true);
            } finally {
                setBusy(false);
            }
        });
    }

    private JsonArray messages() {
        JsonArray messages = new JsonArray();
        for (JsonObject message : history) {
            messages.add(message);
        }
        return messages;
    }

    private static JsonObject get(String url) throws IOException {
        HttpURLConnection connection = open(url, "GET");
        try {
            checkResponse(connection);
            try (InputStream input = connection.getInputStream()) {
                return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8))
                        .getAsJsonObject();
            }
        } finally {
            connection.disconnect();
        }
    }

    private void stream(String url, JsonObject request, StringBuilder answer) throws IOException {
        HttpURLConnection connection = open(url, "POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(GSON.toJson(request).getBytes(StandardCharsets.UTF_8));
            }
            checkResponse(connection);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        continue;
                    }
                    JsonObject chunk = JsonParser.parseString(line).getAsJsonObject();
                    if (chunk.has("error")) {
                        throw new IOException(chunk.get("error").getAsString());
                    }
                    JsonObject message = chunk.getAsJsonObject("message");
                    if (message != null && message.has("content")) {
                        String token = message.get("content").getAsString();
                        answer.append(token);
                        appendText(token);
                    }
                    if (chunk.has("done") && chunk.get("done").getAsBoolean()) {
                        break;
                    }
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(String url, String method) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(300_000);
        return connection;
    }

    private static void checkResponse(HttpURLConnection connection) throws IOException {
        int code = connection.getResponseCode();
        if (code < 200 || code >= 300) {
            InputStream errorStream = connection.getErrorStream();
            String response = "";
            if (errorStream != null) {
                try (InputStream input = errorStream) {
                    response = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            throw new IOException("HTTP " + code + (response.isEmpty() ? "" : ": " + response));
        }
    }

    private String getServer() {
        String value = serverField.getText().trim();
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (uri.getHost() == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (uri.getPath() != null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath()))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Enter a server URL, such as http://localhost:11434");
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private void saveSettings(String server, String model) {
        preferences.put("server", server);
        preferences.put("model", model);
    }

    private void setBusy(boolean value) {
        SwingUtilities.invokeLater(() -> {
            busy = value;
            connectButton.setEnabled(!value);
            sendButton.setEnabled(!value);
        });
    }

    private void setStatus(String text, boolean error) {
        SwingUtilities.invokeLater(() -> {
            status.setText(text);
            status.setForeground(error ? new java.awt.Color(180, 35, 35) : java.awt.Color.DARK_GRAY);
        });
    }

    private void appendText(String text) {
        SwingUtilities.invokeLater(() -> {
            conversation.append(text);
            conversation.setCaretPosition(conversation.getDocument().getLength());
        });
    }

    private static String errorMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty() ? "Unknown error" : message;
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(DesktopChat::new);
    }
}
