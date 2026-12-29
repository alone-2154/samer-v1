package com.noxeryn.chaos;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShortChaos implements ModInitializer {
    private static final int PORT = 8767;
    private static final long COMMAND_WAIT = 2_000; // milliseconds
    // read by Pilot on the client side (works in single player and LAN host)
    static final ConcurrentLinkedQueue<String> COMMANDS = new ConcurrentLinkedQueue<>();
    private static final java.util.Set<String> WORDS = java.util.Set.of("امام", "خلف", "يمين", "شمال",
            "انفنتوري", "قاتل", "كل", "خشب", "بيكاكس", "ستون", "ايرون", "شيلد", "كهف", "قرية", "العب", "وقف");
    private final Map<String, Long> lastUsed = new HashMap<>();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private String apiKey = "";
    private String video = "";

    @Override
    public void onInitialize() {
        loadSettings();
        startLocalServer();
        // never print the key itself
        System.out.println("[ShortChaos] key found: " + !apiKey.isEmpty() + ", video: " + video);
        if (!apiKey.isEmpty() && !video.isEmpty()) start("chaos-chat", this::readChat);
    }

    private void loadSettings() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("shortchaos.properties");
        System.out.println("[ShortChaos] settings file: " + file.toAbsolutePath());
        try {
            if (!Files.exists(file)) Files.writeString(file, "api_key=\nlive_url=\n");
            Properties p = new Properties();
            try (var in = Files.newInputStream(file)) {
                p.load(in);
            }
            apiKey = p.getProperty("api_key", "").trim();
            Matcher m = Pattern.compile("(?:v=|youtu\\.be/|/live/|/shorts/)([A-Za-z0-9_-]{11})")
                    .matcher(p.getProperty("live_url", ""));
            if (m.find()) video = m.group(1);
        } catch (IOException e) {
            System.err.println("[ShortChaos] Cannot read settings: " + e.getMessage());
        }
    }

    // for testing: /chat?msg=امام
    private void startLocalServer() {
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            http.createContext("/", ex -> {
                String site = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
                String path = ex.getRequestURI().getPath();
                String query = ex.getRequestURI().getRawQuery();
                boolean ok = (site == null || site.equals("none")) && query != null;
                if (ok && path.equals("/chat") && query.startsWith("msg=")) onChat(decode(query.substring(4)));
                else ok = false;
                byte[] body = (ok ? "OK" : "ERROR").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(ok ? 200 : 400, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            http.start();
        } catch (IOException e) {
            System.err.println("[ShortChaos] Port " + PORT + " is busy. Remove the old mod.");
        }
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    private synchronized void onChat(String msg) {
        // remove hidden direction marks that can come with Arabic text
        String command = msg.replaceAll("\\p{Cf}", "").trim().replace('أ', 'ا').replace('إ', 'ا');
        if (!WORDS.contains(command)) return;
        long now = System.currentTimeMillis();
        if (now - lastUsed.getOrDefault(command, 0L) < COMMAND_WAIT) return;
        lastUsed.put(command, now);
        COMMANDS.add(command);
        System.out.println("[ShortChaos] command: " + command);
    }

    private static void start(String name, Runnable job) {
        Thread t = new Thread(job, name);
        t.setDaemon(true);
        t.start();
    }

    private void readChat() {
        String chatId = null, page = null;
        while (true) {
            long wait = 30_000;
            try {
                if (chatId == null) {
                    chatId = get("videos?part=liveStreamingDetails&id=" + video)
                            .getAsJsonArray("items").get(0).getAsJsonObject()
                            .getAsJsonObject("liveStreamingDetails").get("activeLiveChatId").getAsString();
                    System.out.println("[ShortChaos] connected to live chat");
                    wait = 1000;
                } else {
                    JsonObject body = get("liveChat/messages?part=snippet&liveChatId=" + chatId
                            + (page == null ? "" : "&pageToken=" + page));
                    boolean history = page == null; // ignore messages sent before the game started
                    page = body.get("nextPageToken").getAsString();
                    wait = Math.max(3_000, body.get("pollingIntervalMillis").getAsLong());
                    if (!history) for (var item : body.getAsJsonArray("items")) {
                        JsonObject o = item.getAsJsonObject();
                        var message = o.getAsJsonObject("snippet").get("displayMessage");
                        if (message != null) {
                            System.out.println("[ShortChaos] chat: " + message.getAsString());
                            onChat(message.getAsString());
                        }
                    }
                }
            } catch (Exception e) {
                System.err.println("[ShortChaos] Live chat: " + e);
            }
            if (!pause(wait)) return;
        }
    }

    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    private JsonObject get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                "https://www.googleapis.com/youtube/v3/" + path + "&key=" + apiKey))
                .timeout(Duration.ofSeconds(10)).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("YouTube answered " + response.statusCode());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
