package node.config;

import domain.zone.ZoneId;

public record NodeConfig(int zoneRow, int zoneCol, int gridRows, int gridCols, double mapLatMin, double mapLatMax,
                         double mapLonMin, double mapLonMax, int httpPort, double timeScale, String vehiclesConfigPath,
                         String dbPath, int neighborTimeoutMs, int reservationTimeoutMs,
                         int loanRetryIntervalMs) {

    private static final int DEFAULT_NEIGHBOR_TIMEOUT_MS = 2000;
    private static final int DEFAULT_RESERVATION_TIMEOUT_MS = 5000;
    private static final int DEFAULT_LOAN_RETRY_INTERVAL_MS = 2000;
    private static final double DEFAULT_TIME_SCALE = 1.0;

    public static NodeConfig fromEnvironment() {
        return new NodeConfig(
                parseIntEnv("ZONE_ROW"),
                parseIntEnv("ZONE_COL"),
                parseIntEnv("GRID_ROWS"),
                parseIntEnv("GRID_COLS"),
                parseDoubleEnv("MAP_LAT_MIN"),
                parseDoubleEnv("MAP_LAT_MAX"),
                parseDoubleEnv("MAP_LON_MIN"),
                parseDoubleEnv("MAP_LON_MAX"),
                parseIntEnv("HTTP_PORT"),
                parseDoubleEnvOrDefault("TIME_SCALE", DEFAULT_TIME_SCALE),
                parseStringEnv("VEHICLES_CONFIG_PATH"),
                parseStringEnv("DB_PATH"),
                parseIntEnvOrDefault("NEIGHBOR_TIMEOUT_MS", DEFAULT_NEIGHBOR_TIMEOUT_MS),
                parseIntEnvOrDefault("RESERVATION_TIMEOUT_MS", DEFAULT_RESERVATION_TIMEOUT_MS),
                parseIntEnvOrDefault("LOAN_RETRY_INTERVAL_MS", DEFAULT_LOAN_RETRY_INTERVAL_MS)
        );
    }

    private static int parseIntEnv(String name) {
        String value = System.getenv(name);
        if (value == null) {
            throw new IllegalStateException("Missing required environment variable: " + name);
        }
        return Integer.parseInt(value);
    }

    private static double parseDoubleEnv(String name) {
        String value = System.getenv(name);
        if (value == null) {
            throw new IllegalStateException("Missing required environment variable: " + name);
        }
        return Double.parseDouble(value);
    }

    private static String parseStringEnv(String name) {
        String value = System.getenv(name);
        if (value == null) {
            throw new IllegalStateException("Missing required environment variable: " + name);
        }
        return value;
    }

    private static int parseIntEnvOrDefault(String name, int defaultValue) {
        String value = System.getenv(name);
        return value != null ? Integer.parseInt(value) : defaultValue;
    }

    private static double parseDoubleEnvOrDefault(String name, double defaultValue) {
        String value = System.getenv(name);
        return value != null ? Double.parseDouble(value) : defaultValue;
    }

    public String addressFor(ZoneId zoneId) {
        return zoneId.value() + ":" + httpPort;
    }
}