package com.example.ykdsummer.storefront;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.containsString;

@SpringJUnitWebConfig(StorefrontResourceConfigurationTest.Config.class)
class StorefrontResourceConfigurationTest {
    @Configuration @EnableWebMvc @Import(StorefrontResourceConfiguration.class) static class Config{}
    @Autowired WebApplicationContext context;
    @Test void versionedStorefrontFilesCannotReuseAnOldCachedScript()throws Exception{var mvc=MockMvcBuilders.webAppContextSetup(context).build();mvc.perform(get("/storefront/photo-recognition.js?v=20261014-colors-503-1")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(content().string(containsString("showConversation=v=>isPending")));mvc.perform(get("/storefront/index.html")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(content().string(containsString("storefront-colors.js?v=20261023-compact-cards-1")));}
}
