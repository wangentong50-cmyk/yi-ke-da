package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;

class FashionColorReviewServiceTest {
    @Test void publishingRequiresExplicitHumanConfirmationBeforeAnyReadOrWrite(){
        var jdbc=mock(JdbcTemplate.class);var images=mock(LocalImageAssetStore.class);
        var service=new FashionColorReviewService(jdbc,new ObjectMapper(),images);
        assertThatThrownBy(()->service.publish(1,new FashionColorReviewService.Review("v","BLUE",List.of(),List.of(),true,false),"reviewer")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("确认");
        verifyNoInteractions(jdbc,images);
    }
    @Test void stalePageCannotSampleOrOverwriteNewCatalogData()throws Exception {
        var jdbc=mock(JdbcTemplate.class);var images=mock(LocalImageAssetStore.class);
        var rs=mock(ResultSet.class);when(rs.getString(3)).thenReturn("ref");when(rs.getString(4)).thenReturn("BLUE");when(rs.getString(5)).thenReturn("[]");when(rs.getString(6)).thenReturn("{}");when(rs.getString(7)).thenReturn("original");when(rs.getString(9)).thenReturn("a".repeat(64));
        when(jdbc.query(anyString(),any(RowMapper.class),eq(1L))).thenAnswer(a->List.of(((RowMapper<?>)a.getArgument(1)).mapRow(rs,0)));
        var service=new FashionColorReviewService(jdbc,new ObjectMapper(),images);
        assertThatThrownBy(()->service.publish(1,new FashionColorReviewService.Review("old","BLUE",List.of(),List.of(),true,true),"reviewer")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("资料已更新");
        verifyNoInteractions(images);verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
}
