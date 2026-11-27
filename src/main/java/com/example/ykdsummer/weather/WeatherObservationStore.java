package com.example.ykdsummer.weather;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Request-adjacent authoritative weather facts for downstream fashion tools. */
@Component
public class WeatherObservationStore {
    private final Cache<String, Observation> observations = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(10))
            .build();

    public void record(String userId, WeatherInfo weather) {
        if (!validUser(userId) || weather == null) return;
        observations.put(userId, new Observation(weather, Instant.now()));
    }

    public Optional<Observation> latest(String userId) {
        return validUser(userId) ? Optional.ofNullable(observations.getIfPresent(userId)) : Optional.empty();
    }

    public Optional<String> summaryFor(String userId, String requestedCity) {
        return latest(userId)
                .filter(value -> requestedCity == null || requestedCity.isBlank()
                        || sameCity(value.weather().city(), requestedCity))
                .map(Observation::summary);
    }

    private static boolean sameCity(String observed, String requested) {
        String left = city(observed);
        String right = city(requested);
        return !left.isBlank() && !right.isBlank()
                && (left.equals(right) || left.contains(right) || right.contains(left));
    }

    private static String city(String value) {
        return safe(value).toLowerCase(Locale.ROOT).replace("市", "");
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank()
                && !"anonymous".equalsIgnoreCase(userId) && !"unknown".equalsIgnoreCase(userId);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    public record Observation(WeatherInfo weather, Instant observedAt) {
        public String summary() {
            return safe(weather.city()) + "当前实况："
                    + safe(weather.weather()) + "，"
                    + (weather.temperatureCelsius() == null ? "" : weather.temperatureCelsius() + "°C，")
                    + safe(weather.windDirection()) + safe(weather.windPower()) + "，湿度"
                    + (weather.humidityPercent() == null ? "未知" : weather.humidityPercent() + "%")
                    + "；发布时间=" + safe(weather.reportTime()) + "；不是未来天气预报";
        }
    }
}
