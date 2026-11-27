package com.example.ykdsummer.weather;

import java.time.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoreWeatherPolicyTest {
    private static final Instant NOW=Instant.parse("2026-10-01T08:00:00Z");
    private static WeatherInfo info(String city,Integer temp,String time){return new WeatherInfo("湖北",city,"晴",temp,"东","2",60,time);}
    @Test void acceptsOnlyCorrectFreshObservation(){
        var value=StoreWeatherPolicy.validate(info("武汉市",25,"2026-10-01 15:30:00"),"武汉",NOW,Duration.ofHours(3));
        assertThat(value.temperature()).isEqualTo(25);assertThat(value.reportedAt()).isEqualTo(NOW.minusSeconds(1800));
    }
    @Test void cityMismatchFails(){assertThatThrownBy(()->StoreWeatherPolicy.validate(info("北京",25,NOW.toString()),"武汉",NOW,Duration.ofHours(3))).isInstanceOf(IllegalStateException.class);}
    @Test void providerRelativeReportUsesReceiptTimeAndStillExpires(){
        assertThat(StoreWeatherPolicy.validate(info("武汉",14,"9分钟前更新"),"武汉",NOW,Duration.ofHours(3)).reportedAt()).isEqualTo(NOW.minusSeconds(540));
        assertThat(StoreWeatherPolicy.validate(info("武汉",14,"9 分钟前发布"),"武汉",NOW,Duration.ofHours(3)).reportedAt()).isEqualTo(NOW.minusSeconds(540));
        assertThatThrownBy(()->StoreWeatherPolicy.validate(info("武汉",14,"4小时前更新"),"武汉",NOW,Duration.ofHours(3))).isInstanceOf(IllegalStateException.class);
    }
    @Test void missingTemperatureFails(){assertThatThrownBy(()->StoreWeatherPolicy.validate(info("武汉",null,NOW.toString()),"武汉",NOW,Duration.ofHours(3))).isInstanceOf(IllegalStateException.class);}
    @ParameterizedTest @ValueSource(strings={"","2020-01-01 08:00:00","2027-01-01 08:00:00","15:30","bad"})
    void staleFutureOrUnverifiableTimeFails(String time){assertThatThrownBy(()->StoreWeatherPolicy.validate(info("武汉",25,time),"武汉",NOW,Duration.ofHours(3))).isInstanceOf(IllegalStateException.class);}
    @Test void validSnapshotIsCachedButFailureIsNotFabricated(){
        var upstream=mock(WeatherService.class);when(upstream.getCurrentWeather("武汉")).thenReturn(info("武汉",24,Instant.now().toString()));
        var service=new StoreWeatherPolicy(upstream,"武汉",Duration.ofHours(3));service.current();service.current();verify(upstream,times(1)).getCurrentWeather("武汉");
    }
}
