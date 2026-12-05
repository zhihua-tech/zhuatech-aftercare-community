package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

/** 就绪检查必须反映数据库状态。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
class HealthTest {
    @Test
    void readyDatabaseReturnsOnlyUp() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        var response = new Health(new Store(db)).check();
        assertEquals(200, response.getStatusCode().value());
        assertEquals(Map.of("status", "UP"), response.getBody());
    }

    @Test
    void unavailableDatabaseIs503WithoutSensitiveException() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForObject("SELECT 1", Integer.class))
                .thenThrow(
                        new DataAccessResourceFailureException(
                                "jdbc:private-host secret-password"));
        var response = new Health(new Store(db)).check();
        assertEquals(503, response.getStatusCode().value());
        assertEquals(Map.of("status", "DOWN"), response.getBody());
    }
}
