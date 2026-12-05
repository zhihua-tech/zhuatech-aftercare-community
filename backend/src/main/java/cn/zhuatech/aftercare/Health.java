package cn.zhuatech.aftercare;

import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 数据库就绪检查，不暴露连接地址、账号或异常内容。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class Health {
    private final Store s;

    public Health(Store s) {
        this.s = s;
    }

    @GetMapping("/api/health")
    public ResponseEntity<Map<String, String>> check() {
        try {
            if (Integer.valueOf(1).equals(s.db.queryForObject("SELECT 1", Integer.class)))
                return ResponseEntity.ok(Map.of("status", "UP"));
        } catch (DataAccessException unavailable) {
            // 运维仅获得就绪状态；数据库异常不写入公开响应。
        }
        return ResponseEntity.status(503).body(Map.of("status", "DOWN"));
    }
}
