package com.example.ykdsummer.storefront;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.*;

/** Storefront code changes must be visible on a normal refresh on shared local devices. */
@Configuration
public class StorefrontResourceConfiguration implements WebMvcConfigurer {
    @Override public void addResourceHandlers(ResourceHandlerRegistry registry){registry.addResourceHandler("/storefront/**").addResourceLocations("classpath:/static/storefront/").setCacheControl(CacheControl.noStore());}
}
