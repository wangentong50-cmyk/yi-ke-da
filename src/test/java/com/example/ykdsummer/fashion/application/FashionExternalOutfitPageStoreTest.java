package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FashionExternalOutfitPageStoreTest {
    FashionSelectedOutfitStore.Option option(int version) {
        var top=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"top-1","白上衣","TOP","SHIRT","WHITE","public","img-top",version);
        var bottom=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"bottom-1","黑裤子","BOTTOM","PANTS","BLACK","public","img-bottom",1);
        return new FashionSelectedOutfitStore.Option(1,List.of(top,bottom),"白上衣+黑裤子","test",List.of());
    }
    @Test void applicationsWithoutPersistenceStillHaveUserScopedSelectionPages() {
        var pages=new FashionExternalOutfitPageStore((JdbcTemplate)null,new ObjectMapper());
        pages.save("user-a","page-a",List.of(option(1)));
        assertThat(pages.find("user-a","page-a")).hasSize(1);
        assertThat(pages.find("user-b","page-a")).isEmpty();
        assertThat(pages.find("user-a","page-b")).isEmpty();
    }
    @Test void optionIdentityChangesWhenAnImageVersionChanges() {
        assertThat(FashionExternalOutfitPageStore.optionKey(option(1))).isNotEqualTo(FashionExternalOutfitPageStore.optionKey(option(2)));
        assertThat(FashionExternalOutfitPageStore.optionKey(option(1))).isEqualTo(FashionExternalOutfitPageStore.optionKey(option(1)));
    }
}
