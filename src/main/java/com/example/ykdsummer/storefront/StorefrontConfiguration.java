package com.example.ykdsummer.storefront;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({StorefrontProperties.class, StorefrontSpeechProperties.class})
public class StorefrontConfiguration { }
