package cn.zhuatech.aftercare;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.*;

/** 仅显示实际开关和配置存在性，不暴露凭据或把配置齐全当作联调成功。知华科技 https://www.zhuatech.cn/ */
@Component
public class ConfigurationStatus {
    final Environment env;

    public ConfigurationStatus(Environment env) {
        this.env = env;
    }

    String value(String key) {
        return env.getProperty(key, "").strip();
    }

    boolean enabled(String key) {
        return "true".equals(value(key));
    }

    String channel(String flag, List<String> fields) {
        if (!enabled(flag)) return "未启用，不调用外部服务";
        var missing = fields.stream().filter(k -> value(k).isBlank()).toList();
        return missing.isEmpty()
                ? "已启用，所需配置项已填写；不代表正式联调通过"
                : "开关已开启，但缺少配置：" + String.join("、", missing);
    }

    Map<String, String> status() {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("deployment", "单企业部署");
        result.put("kingdee", "提供云星空项目/合同只读适配器及标准入站接口；客户账套与字段映射需联调");
        result.put(
                "thirdParty",
                !value("INTEGRATION_CLIENTS_FILE").isBlank()
                        ? "已指定独立来源授权文件；共用密钥已禁用。文件有效性和各来源权限在每次请求时校验，仍需联调验证"
                        : value("app.integration-secret").length() >= 32
                                ? "共用签名接收已配置，仅用于可信集成桥；外部结果查询关闭。正式多方接入请配置独立来源授权文件"
                                : "签名密钥未配置或长度不足；外部写入被拒绝");
        result.put("softtong", "已支持核对资料导出、渠道回执登记与复核；未接入软通自动收发");
        result.put(
                "authenticity",
                value("app.authenticity-secret").isBlank()
                        ? "内部签发码未启用；厂商凭证可人工复核"
                        : "内部签发码已启用；厂商凭证人工复核，不替代厂商在线验真");
        result.put(
                "manufacturerEvidence",
                value("MANUFACTURER_TRUST_FILE").isBlank()?"未配置厂商公钥，仅支持人工凭证复核":
                        "已指定本地公钥清单；仅匹配的租户与制造商可提交签名声明，不做在线验真");
        result.put(
                "payment",
                channel(
                        "WECHAT_TRANSFER_ENABLED",
                        List.of(
                                "WECHAT_MCH_ID",
                                "WECHAT_APP_ID",
                                "WECHAT_CERT_SERIAL",
                                "WECHAT_PRIVATE_KEY_FILE",
                                "WECHAT_PUBLIC_KEY_ID",
                                "WECHAT_PUBLIC_KEY_FILE",
                                "WECHAT_SCENE_ID",
                                "WECHAT_SCENE_REPORT_JSON")));
        result.put(
                "wechatIdentity",
                channel(
                        "WECHAT_OAUTH_ENABLED",
                        List.of("WECHAT_APP_ID", "WECHAT_APP_SECRET", "WECHAT_WEB_URL")));
        result.put(
                "wechatConfirmation",
                channel(
                        "WECHAT_WEB_ENABLED",
                        List.of(
                                "WECHAT_APP_ID",
                                "WECHAT_APP_SECRET",
                                "WECHAT_WEB_URL",
                                "WECHAT_MCH_ID")));
        if (enabled("WECHAT_OAUTH_ENABLED") || enabled("WECHAT_WEB_ENABLED")) {
            boolean valid = false;
            try {
                URI url = URI.create(value("WECHAT_WEB_URL"));
                valid =
                        "https".equals(url.getScheme())
                                && url.getHost() != null
                                && url.getUserInfo() == null
                                && url.getQuery() == null
                                && url.getFragment() == null;
            } catch (IllegalArgumentException ignored) {
            }
            if (!valid) {
                if (enabled("WECHAT_OAUTH_ENABLED"))
                    result.put("wechatIdentity", "已开启但本站 HTTPS 返回地址不符合要求，无法授权");
                if (enabled("WECHAT_WEB_ENABLED"))
                    result.put("wechatConfirmation", "已开启但本站 HTTPS 地址不符合要求，无法签名");
            }
        }
        result.put(
                "paymentReconciliation",
                enabled("WECHAT_RECONCILE_ENABLED")
                        ? (enabled("WECHAT_TRANSFER_ENABLED")
                                ? "已启用原单号定时查单；不是银行对账"
                                : "查单开关已开启，但真实付款开关关闭，任务不会请求网关")
                        : "未启用自动查单；可按权限手动查询原单");
        return result;
    }
}
