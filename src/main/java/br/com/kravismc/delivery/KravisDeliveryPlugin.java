package br.com.kravismc.delivery;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

public final class KravisDeliveryPlugin extends JavaPlugin {

    private final Gson gson = new Gson();
    private HttpClient httpClient;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        long intervalTicks = Math.max(3, getConfig().getLong("poll-seconds", 5)) * 20L;
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::pollQueue, 60L, intervalTicks);
        getLogger().info("KravisDelivery ativado! Conectado a fila da loja.");
    }

    private void pollQueue() {
        var onlinePlayers = Bukkit.getOnlinePlayers();
        if (onlinePlayers.isEmpty()) return;

        String apiUrl = getConfig().getString("api-url", "").replaceAll("/+$", "");
        String token = getConfig().getString("token", "");
        if (apiUrl.isEmpty() || token.isEmpty()) return;

        JsonArray onlineArray = new JsonArray();
        for (Player player : onlinePlayers) {
            onlineArray.add(player.getName());
        }

        String claimId = UUID.randomUUID().toString();
        JsonObject payload = new JsonObject();
        payload.add("online", onlineArray);
        payload.addProperty("claim", claimId);

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl + "/api/public/minecraft/poll"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(payload)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return;

            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            if (!body.has("job") || body.get("job").isJsonNull()) return;

            JsonObject job = body.getAsJsonObject("job");
            String jobId = job.get("id").getAsString();
            String nick = job.get("nick").getAsString();
            String group = job.get("group").getAsString().toLowerCase();
            String claim = job.get("claim").getAsString();
            boolean isTemp = job.has("expires") && !job.get("expires").isJsonNull();

            Bukkit.getScheduler().runTask(this, () -> executeDelivery(apiUrl, token, jobId, claim, nick, group, isTemp));
        } catch (Exception e) {
            getLogger().warning("Falha ao consultar fila de entregas: " + e.getMessage());
        }
    }

    private void executeDelivery(String apiUrl, String token, String jobId, String claim, String nick, String group, boolean isTemp) {
        String section = isTemp ? "commands-30d." + group : "commands-permanent." + group;
        List<String> commands = getConfig().getStringList(section);

        boolean success = false;
        if (!commands.isEmpty()) {
            try {
                for (String rawCmd : commands) {
                    String cmd = rawCmd.replace("{nick}", nick);
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                }
                Player target = Bukkit.getPlayerExact(nick);
                if (target != null && target.isOnline()) {
                    target.sendMessage("§a§l[KravisMC] §fSeu pacote §e" + group.toUpperCase() + " §ffoi ativado automaticamente!");
                }
                getLogger().info("Entrega concluida para " + nick + " (" + group + ")");
                success = true;
            } catch (Exception e) {
                getLogger().severe("Erro ao executar comandos para " + nick + ": " + e.getMessage());
            }
        } else {
            getLogger().warning("Nenhum comando configurado em " + section);
        }

        final boolean finalSuccess = success;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> sendAck(apiUrl, token, jobId, claim, finalSuccess));
    }

    private void sendAck(String apiUrl, String token, String jobId, String claim, boolean success) {
        JsonObject ackPayload = new JsonObject();
        ackPayload.addProperty("id", jobId);
        ackPayload.addProperty("claim", claim);
        ackPayload.addProperty("success", success);

        try {
            HttpRequest request = new HttpRequest.Builder()
                    .uri(URI.create(apiUrl + "/api/public/minecraft/ack"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(ackPayload)))
                    .build();

            httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            getLogger().warning("Erro ao confirmar entrega (ack) do pedido " + jobId + ": " + e.getMessage());
        }
    }
}
