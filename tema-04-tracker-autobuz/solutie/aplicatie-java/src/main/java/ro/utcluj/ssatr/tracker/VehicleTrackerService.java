package ro.utcluj.ssatr.tracker;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public class VehicleTrackerService {
    private static final String EXCHANGE_VEHICLES = "cluj.vehicles";
    private static final String TOPIC_STATUS = "ssatr/kadar-stefania/devices/esp32-tracker/status";
    private static final String TOPIC_BOARDED = "ssatr/kadar-stefania/devices/esp32-tracker/boarded";

    private final CtpApiClient.LineInfo selectedLine;
    private final CtpApiClient.StopInfo selectedStop;
    private final MqttConnection mqtt;
    private final Map<Integer, JSONObject> latestByVehicle = new ConcurrentHashMap<>();
    private final BlockingQueue<String> boardedInbox = new LinkedBlockingQueue<>();

    private Connection rabbitConn;
    private Channel rabbitChannel;
    private volatile boolean running = true;
    private Thread boardedListenerThread;

    public VehicleTrackerService(CtpApiClient.LineInfo selectedLine,
                                 CtpApiClient.StopInfo selectedStop,
                                 MqttConnection mqtt) {
        this.selectedLine = selectedLine;
        this.selectedStop = selectedStop;
        this.mqtt = mqtt;
    }

    public void start() throws Exception {
        mqtt.subscribe(TOPIC_BOARDED, boardedInbox);

        boardedListenerThread = new Thread(() -> {
            while (running) {
                try {
                    String payload = boardedInbox.poll(500, TimeUnit.MILLISECONDS);
                    if (payload != null) {
                        System.out.println("\n[MQTT CONFIRMAT] Urcare de pe placă: " + payload);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }, "boarded-listener");
        boardedListenerThread.setDaemon(true);
        boardedListenerThread.start();

        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(Config.RABBIT_HOST);
        factory.setPort(Config.RABBIT_PORT);
        factory.setUsername(Config.RABBIT_USER);
        factory.setPassword(Config.RABBIT_PASS);

        rabbitConn = factory.newConnection();
        rabbitChannel = rabbitConn.createChannel();
        rabbitChannel.exchangeDeclare(EXCHANGE_VEHICLES, "fanout", false, false, null);

        // Coadă proprie temporară, legată de exchange-ul fanout cluj.vehicles
        String ownQueue = rabbitChannel.queueDeclare().getQueue();
        rabbitChannel.queueBind(ownQueue, EXCHANGE_VEHICLES, "");

        rabbitChannel.basicConsume(ownQueue, true, (consumerTag, delivery) -> {
            try {
                String raw = new String(delivery.getBody(), StandardCharsets.UTF_8);
                JSONObject v = new JSONObject(raw);
                if (v.isNull("id") || v.isNull("lat") || v.isNull("lon")) return;

                int routeId = v.optInt("route_id", -1);
                if (routeId != selectedLine.routeId()) return;

                int vehId = v.getInt("id");
                latestByVehicle.put(vehId, v);

                double distMeters = distanceMeters(
                        v.getDouble("lat"), v.getDouble("lon"),
                        selectedStop.lat(), selectedStop.lon()
                );
                String status = proximityStatus(distMeters);
                long roundedDist = Math.round(distMeters);
                long etaSec = Math.max(1L, Math.round(distMeters / 8.0));
                String label = v.optString("label", String.valueOf(vehId));

                JSONObject out = new JSONObject();
                out.put("status", status);
                out.put("distance_m", roundedDist);
                out.put("eta_sec", etaSec);
                out.put("line", selectedLine.line());
                out.put("stop", selectedStop.name());
                out.put("bus", label);

                mqtt.publish(TOPIC_STATUS, out.toString());

                System.out.printf("[TRACK] Bus #%s | Distanță până la '%s': %d m (~%ds) -> %s%n",
                        label, selectedStop.name(), roundedDist, etaSec, status);
            } catch (Exception ex) {
                System.err.println("[WARN] Mesaj vehicul ignorat: " + ex.getMessage());
            }
        }, tag -> {});
    }

    private static String proximityStatus(double meters) {
        if (meters <= 200) return "ARRIVING";
        if (meters <= 800) return "NEAR";
        return "FAR";
    }

    private static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        final double R = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    public void close() {
        running = false;
        if (boardedListenerThread != null) {
            boardedListenerThread.interrupt();
        }
        try { if (rabbitChannel != null && rabbitChannel.isOpen()) rabbitChannel.close(); } catch (Exception ignored) {}
        try { if (rabbitConn != null && rabbitConn.isOpen()) rabbitConn.close(); } catch (Exception ignored) {}
    }
}