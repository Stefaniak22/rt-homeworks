package ro.utcluj.ssatr.tracker;

public class Config {
    public static String envOrDefault(String key, String def) {
        String val = System.getenv(key);
        return (val == null || val.isBlank()) ? def : val.trim();
    }

    public static String requiredEnv(String key) {
        String val = System.getenv(key);
        if (val == null || val.isBlank()) {
            throw new IllegalStateException("Lipseste variabila de mediu: " + key);
        }
        return val.trim();
    }

    public static final String API_BASE = envOrDefault(
            "URL_APLICATIE", "https://control.aut.utcluj.ro/publictransport");
    public static final String API_KEY = requiredEnv("CHEIE_API");

    public static final String RABBIT_HOST = envOrDefault(
            "RABBIT_HOST", "control.aut.utcluj.ro");
    public static final int RABBIT_PORT = Integer.parseInt(
            envOrDefault("RABBIT_PORT", "11156"));
    public static final String RABBIT_USER = requiredEnv("RABBIT_USER");
    public static final String RABBIT_PASS = requiredEnv("RABBIT_PASS");

    public static final String MQTT_BROKER = envOrDefault(
            "MQTT_BROKER", "tcp://control.aut.utcluj.ro:11188");
    public static final String STUDENT = envOrDefault(
            "STUDENT", "kadar-stefania");
    public static final String DEVICE_ID = envOrDefault(
            "DEVICE_ID", "esp32-tracker");
}