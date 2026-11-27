package com.example.ykdsummer.ai.tool;

import com.example.ykdsummer.weather.WeatherInfo;
import com.example.ykdsummer.weather.WeatherObservationStore;
import com.example.ykdsummer.weather.WeatherService;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Spring AI 暴露给模型的天气工具边界。业务查询仍由 WeatherService 完成。
 */
@Component
public class WeatherTools implements AiTool {

    private final WeatherService weatherService;
    private final AiTraceLogger trace;
    private final WeatherObservationStore observations;

    public WeatherTools(WeatherService weatherService) {
        this(weatherService, AiTraceLogger.disabled(), null);
    }

    public WeatherTools(WeatherService weatherService, AiTraceLogger trace) {
        this(weatherService, trace, null);
    }

    @Autowired
    public WeatherTools(
            WeatherService weatherService,
            AiTraceLogger trace,
            WeatherObservationStore observations
    ) {
        this.weatherService = weatherService;
        this.trace = trace;
        this.observations = observations;
    }

    @Tool(
            name = "get_current_weather",
            description = "查询指定城市当前的实时天气、温度、湿度和风力。"
                    + "仅在用户询问现在或当前天气时调用；城市不明确时应先追问，不能猜测。"
    )
    public WeatherInfo getCurrentWeather(
            @ToolParam(
                    required = true,
                    description = "用户明确提供的城市名称，例如杭州、北京、上海，不要附加问题或说明文字。"
            )
            String city
    ) {
        String requestedCity = cityFromCurrentPrompt(city);
        trace.toolCall("get_current_weather", "city=" + requestedCity);
        try {
            WeatherInfo result = weatherService.getCurrentWeather(requestedCity);
            if (observations != null) {
                observations.record(AgentSessionContext.currentUserId(), result);
            }
            trace.toolResult("get_current_weather", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("get_current_weather", failure);
            throw failure;
        }
    }

    /**
     * The model is allowed to choose the tool, but it must not be allowed to
     * silently replace an explicitly named city.  In particular, a short
     * weather-only prompt can otherwise produce a valid answer for a different
     * city.  Use a bounded common-city vocabulary and fall back to the model's
     * argument when the prompt does not contain one.
     */
    private static String cityFromCurrentPrompt(String modelCity) {
        String request = AgentSessionContext.currentRequest();
        if (request == null || request.isBlank()) return modelCity;
        List<String> cities = List.of("北京", "上海", "广州", "深圳", "杭州", "南京", "苏州", "武汉",
                "成都", "重庆", "西安", "天津", "青岛", "厦门", "福州", "长沙", "郑州", "合肥",
                "济南", "沈阳", "大连", "昆明", "贵阳", "南昌", "宁波", "东莞", "佛山", "珠海",
                "无锡", "常州", "哈尔滨", "长春", "石家庄", "太原", "南宁", "海口", "兰州",
                "银川", "拉萨", "乌鲁木齐", "呼和浩特");
        return cities.stream().filter(request::contains).findFirst().orElse(modelCity);
    }
}
