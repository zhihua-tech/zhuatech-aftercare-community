package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 公式版本查阅与试算，不生成费用或发起支付。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api/formulas")
public class FormulaApi {
    final Store s;
    final Accounts accounts;
    final Business business;

    public FormulaApi(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    @PostMapping("/{id}/preview")
    @Transactional(readOnly = true)
    Object preview(
            HttpServletRequest request,
            @PathVariable String id,
            @RequestBody Map<String, Object> body) {
        User user = accounts.auth(request);
        business.read(user, "formulas");
        check(s.json(body).length() <= 4000, "试算参数过长");
        Item rule = business.related(user, id, "formulas");
        if (Business.integer(body, "version", 0, Long.MAX_VALUE) != rule.version())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "公式已变化，请刷新后试算");
        return Map.of(
                "formulaId",
                rule.id(),
                "ruleVersion",
                FormulaVersions.number(rule),
                "status",
                rule.status(),
                "calculation",
                FormulaVersions.calculate(rule.data(), body),
                "notice",
                "仅按所选版本试算，不生成费用，不保证该版本可用于新工单。");
    }

    @GetMapping("/{id}/versions")
    @Transactional(readOnly = true)
    Object versions(
            HttpServletRequest request,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(request);
        business.read(user, "formulas");
        check(page > 0 && page <= 100000, "页码无效");
        Item source = business.related(user, id, "formulas");
        var rows =
                FormulaVersions.family(s, user, source).stream()
                        .sorted(Comparator.comparingLong(FormulaVersions::number).reversed())
                        .toList();
        return Map.of(
                "items",
                rows.stream().skip((long) (page - 1) * 20).limit(20).toList(),
                "total",
                rows.size(),
                "page",
                page,
                "pageSize",
                20);
    }
}
