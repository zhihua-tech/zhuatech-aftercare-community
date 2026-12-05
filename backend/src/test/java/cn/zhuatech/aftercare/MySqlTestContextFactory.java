package cn.zhuatech.aftercare;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.*;

import java.util.*;

/** 可选真实 MySQL 回归：只连接专用回环测试库，不允许生产库。知华科技 https://www.zhuatech.cn/ */
public class MySqlTestContextFactory implements ContextCustomizerFactory {
    @Override
    public ContextCustomizer createContextCustomizer(
            Class<?> testClass, List<ContextConfigurationAttributes> attributes) {
        String prefix = System.getenv("AFTERCARE_MYSQL_TEST_PREFIX");
        if (prefix == null || prefix.isBlank()) return null;
        if (!prefix.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/ac_test_[0-9]+_"))
            throw new IllegalArgumentException("仅允许专用 ac_test_ 回环测试数据库");
        return new MySqlContext(prefix + testClass.getSimpleName().toLowerCase(Locale.ROOT));
    }

    record MySqlContext(String database) implements ContextCustomizer {
        @Override
        public void customizeContext(
                ConfigurableApplicationContext context, MergedContextConfiguration merged) {
            TestPropertyValues.of(
                            "spring.datasource.url="
                                    + database
                                    + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
                            "spring.datasource.username="
                                    + System.getenv("AFTERCARE_MYSQL_TEST_USER"),
                            "spring.datasource.password="
                                    + System.getenv("AFTERCARE_MYSQL_TEST_PASSWORD"),
                            "spring.datasource.hikari.maximum-pool-size=4",
                            "spring.datasource.hikari.minimum-idle=0")
                    .applyTo(
                            context.getEnvironment(),
                            TestPropertyValues.Type.MAP,
                            "mysql-test-isolation");
        }
    }
}
