package com.example.ykdsummer.weather;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WeatherObservationStoreTest {

    @Test
    void exposesOnlyTheRecordedCityAndLabelsItAsCurrentConditions() {
        WeatherObservationStore store = new WeatherObservationStore();
        store.record("wechat-user", new WeatherInfo(
                "浙江省", "杭州市", "阴", 30, "东北风", "4级", 73, "10分钟前"));

        assertThat(store.summaryFor("wechat-user", "杭州")).get()
                .asString()
                .contains("当前实况", "阴", "30°C", "湿度73%", "不是未来天气预报")
                .doesNotContain("雷阵雨", "24-30");
        assertThat(store.summaryFor("wechat-user", "上海")).isEmpty();
    }
}
