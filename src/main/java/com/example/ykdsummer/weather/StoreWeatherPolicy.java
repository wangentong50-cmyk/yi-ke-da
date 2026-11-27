package com.example.ykdsummer.weather;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Store city is configuration, never extracted from customer language. */
@Service
public class StoreWeatherPolicy {
    private final WeatherService service;
    private final String city;
    private final Duration maximumAge;
    private volatile Snapshot cached;
    public StoreWeatherPolicy(WeatherService service,
            @Value("${app.storefront.city:武汉}") String city,
            @Value("${app.storefront.weather-report-max-age:3h}") Duration maximumAge) {
        this.service=service; this.city=city; this.maximumAge=maximumAge;
    }
    public synchronized Snapshot current() {
        Instant now=Instant.now();
        if(cached!=null && cached.fetchedAt().plus(Duration.ofMinutes(10)).isAfter(now)
                && cached.reportedAt().plus(maximumAge).isAfter(now)) return cached;
        WeatherInfo info=service.getCurrentWeather(city);
        cached=validate(info,city,now,maximumAge);
        return cached;
    }
    public static Snapshot validate(WeatherInfo info,String city,Instant now,Duration maximumAge) {
        if(info==null || !normalize(city).equals(normalize(info.city())) || info.temperatureCelsius()==null
                || info.temperatureCelsius() < -60 || info.temperatureCelsius()>60)
            throw new IllegalStateException("当地天气数据不完整");
        Instant reported=parseReport(info.reportTime(),now);
        if(reported.isAfter(now.plusSeconds(300)) || reported.plus(maximumAge).isBefore(now))
            throw new IllegalStateException("天气报告已过期或时间异常");
        return new Snapshot(city,info.temperatureCelsius(),info.weather(),reported,now,"uapis.cn",info.reportTime());
    }
    static Instant parseReport(String value,Instant receivedAt) {
        if(value==null || value.isBlank()) throw new IllegalStateException("天气没有报告时间");
        // This is the provider's response format, not a customer-intent keyword rule.
        var relative=java.util.regex.Pattern.compile("^(\\d{1,3})\\s*(分钟|小时)前(?:更新|发布)?$").matcher(value.strip());
        if(relative.matches())return receivedAt.minusSeconds(Long.parseLong(relative.group(1))*("分钟".equals(relative.group(2))?60:3600));
        if("刚刚更新".equals(value.strip()))return receivedAt;
        try { return Instant.parse(value); } catch(Exception ignored) { }
        try { return OffsetDateTime.parse(value).toInstant(); } catch(Exception ignored) { }
        for(String format:List.of("yyyy-MM-dd HH:mm:ss","yyyy-MM-dd HH:mm","yyyy/MM/dd HH:mm:ss"))
            try { return LocalDateTime.parse(value,DateTimeFormatter.ofPattern(format)).atZone(ZoneId.of("Asia/Shanghai")).toInstant(); }
            catch(Exception ignored) { }
        throw new IllegalStateException("天气报告时间无法核实");
    }
    private static String normalize(String city) { return city==null?"":city.strip().replace("市",""); }
    public record Snapshot(String city,int temperature,String description,Instant reportedAt,Instant fetchedAt,String source,String sourceReportTime) {
        public Snapshot(String city,int temperature,String description,Instant reportedAt,Instant fetchedAt,String source){this(city,temperature,description,reportedAt,fetchedAt,source,reportedAt.toString());}
    }
}
