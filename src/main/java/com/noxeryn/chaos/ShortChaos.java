package com.noxeryn.chaos;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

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
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShortChaos implements ModInitializer {
    private static final int PORT = 8767;
    private static final int WHEEL_EVERY = 10;
    private static final long COMMAND_WAIT = 30_000; // milliseconds
    private static final String[] PRIZES = {"تفاح ذهبي", "سيف ألماس", "سرعة", "كريبر!", "جيش زومبي!", "جوع!"};

    private final ConcurrentLinkedQueue<String> subs = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String[]> commands = new ConcurrentLinkedQueue<>();
    private final Map<String, Long> lastUsed = new HashMap<>();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private String apiKey = "";
    private String channelId = "";
    private String video = "";
    private int ticks, total, wheels, spin;

    @Override
    public void onInitialize() {
        loadSettings();
        startLocalServer();
        if (!apiKey.isEmpty() && !video.isEmpty()) start("chaos-chat", this::readChat);
        if (!apiKey.isEmpty() && !channelId.isEmpty()) start("chaos-subs", this::readSubscribers);
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
    }

    private void loadSettings() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("shortchaos.properties");
        try {
            if (!Files.exists(file)) Files.writeString(file, "api_key=\nlive_url=\nchannel_id=\n");
            Properties p = new Properties();
            try (var in = Files.newInputStream(file)) {
                p.load(in);
            }
            apiKey = p.getProperty("api_key", "").trim();
            channelId = p.getProperty("channel_id", "").trim();
            Matcher m = Pattern.compile("(?:v=|youtu\\.be/|/live/|/shorts/)([A-Za-z0-9_-]{11})")
                    .matcher(p.getProperty("live_url", ""));
            if (m.find()) video = m.group(1);
        } catch (IOException e) {
            System.err.println("[ShortChaos] Cannot read settings: " + e.getMessage());
        }
    }

    // for testing: /sub?name=Ahmed and /chat?msg=ظلام
    private void startLocalServer() {
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
            http.createContext("/", ex -> {
                String site = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
                String path = ex.getRequestURI().getPath();
                String query = ex.getRequestURI().getRawQuery();
                boolean ok = (site == null || site.equals("none")) && query != null;
                if (ok && path.equals("/sub") && query.startsWith("name=")) subs.add(safe(decode(query.substring(5))));
                else if (ok && path.equals("/chat") && query.startsWith("msg=")) onChat("تجربة", decode(query.substring(4)));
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

    // removes characters that could break a command
    private static String safe(String s) {
        s = s.replaceAll("[\\p{Cntrl}§\"\\\\]", "").trim();
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    private synchronized void onChat(String user, String msg) {
        String command = msg.trim().replace('أ', 'ا');
        if (!command.equals("تفجير") && !command.equals("ظلام") && !command.equals("اكل")) return;
        long now = System.currentTimeMillis();
        if (now - lastUsed.getOrDefault(command, 0L) < COMMAND_WAIT) return;
        lastUsed.put(command, now);
        commands.add(new String[] {safe(user), command});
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
                    wait = 1000;
                } else {
                    JsonObject body = get("liveChat/messages?part=snippet,authorDetails&liveChatId=" + chatId
                            + (page == null ? "" : "&pageToken=" + page));
                    boolean history = page == null; // ignore messages sent before the game started
                    page = body.get("nextPageToken").getAsString();
                    wait = Math.max(10_000, body.get("pollingIntervalMillis").getAsLong());
                    if (!history) for (var item : body.getAsJsonArray("items")) {
                        JsonObject o = item.getAsJsonObject();
                        var message = o.getAsJsonObject("snippet").get("displayMessage");
                        if (message != null) onChat(o.getAsJsonObject("authorDetails").get("displayName").getAsString(),
                                message.getAsString());
                    }
                }
            } catch (Exception e) {
                System.err.println("[ShortChaos] Live chat: " + e.getMessage());
            }
            if (!pause(wait)) return;
        }
    }

    private void readSubscribers() {
        long last = -1;
        while (true) {
            try {
                long now = get("channels?part=statistics&id=" + channelId)
                        .getAsJsonArray("items").get(0).getAsJsonObject()
                        .getAsJsonObject("statistics").get("subscriberCount").getAsLong();
                for (long i = 0; last >= 0 && i < Math.min(now - last, 10); i++) subs.add("مشترك جديد");
                last = now;
            } catch (Exception e) {
                System.err.println("[ShortChaos] Subscribers: " + e.getMessage());
            }
            if (!pause(60_000)) return;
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

    // runs once a second
    private void tick(MinecraftServer server) {
        if (++ticks % 20 != 0 || server.getPlayerList().getPlayers().isEmpty()) return;

        String[] c = commands.poll();
        if (c != null) {
            switch (c[1]) {
                case "تفجير" -> run(server, "execute at @a rotated ~ 0 run summon minecraft:tnt ^ ^ ^4 {fuse:60}");
                case "ظلام" -> run(server, "effect give @a minecraft:darkness 10");
                default -> run(server, "give @a minecraft:cooked_beef 3");
            }
            run(server, "title @a actionbar {text:\"" + c[0] + " : " + c[1] + "\",color:\"aqua\"}");
        }

        if (spin > 0) {
            wheel(server);
        } else if (wheels > 0) {
            wheels--;
            spin = 5;
        }

        // one subscriber every 3 seconds, so each name is seen
        if (ticks % 60 != 0) return;
        String name = subs.poll();
        if (name == null) return;
        if (++total % WHEEL_EVERY == 0) wheels++;
        run(server, "title @a subtitle {text:\"" + name + "\",color:\"yellow\"}");
        run(server, "title @a title {text:\"مشترك جديد!\",color:\"gold\"}");
        zombie(server, name);
    }

    private void zombie(MinecraftServer server, String name) {
        run(server, "execute at @a rotated ~ 0 run summon minecraft:zombie ^ ^ ^4 {CustomName:\"" + name
                + "\",CustomNameVisible:1b,equipment:{head:{id:\"minecraft:leather_helmet\",count:1}}}");
    }

    private void wheel(MinecraftServer server) {
        int pick = ThreadLocalRandom.current().nextInt(PRIZES.length);
        run(server, "title @a actionbar {text:\"عجلة الحظ: " + PRIZES[pick] + "\",color:\"light_purple\",bold:true}");
        run(server, "execute as @a at @s run playsound minecraft:block.note_block.pling player @s");
        if (--spin > 0) return;
        switch (pick) {
            case 0 -> run(server, "give @a minecraft:golden_apple 3");
            case 1 -> run(server, "give @a minecraft:diamond_sword");
            case 2 -> run(server, "effect give @a minecraft:speed 30 1");
            case 3 -> run(server, "execute at @a rotated ~ 0 run summon minecraft:creeper ^ ^ ^-5");
            case 4 -> {
                for (int i = 0; i < 5; i++) zombie(server, "عقاب العجلة");
            }
            default -> run(server, "effect give @a minecraft:hunger 20 2");
        }
    }

    private static void run(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withSuppressedOutput(), command);
    }
}
