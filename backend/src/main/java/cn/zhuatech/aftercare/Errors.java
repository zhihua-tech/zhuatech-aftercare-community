package cn.zhuatech.aftercare;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** 一致错误响应，不泄露 SQL。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestControllerAdvice
public class Errors {
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    ResponseEntity<?> uploadLimit(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(413).body(Map.of("error", "附件不得超过 4 MB，请缩小文件后重试"));
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ResponseEntity<?> malformedJson(
            org.springframework.http.converter.HttpMessageNotReadableException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "请求内容格式不正确，请检查后重试"));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> status(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode())
                .body(Map.of("error", ex.getReason() == null ? "请求未完成" : ex.getReason()));
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    ResponseEntity<?> validation(RuntimeException ex) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", ex.getMessage() == null ? "请求格式不正确" : ex.getMessage()));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> duplicate(DataIntegrityViolationException ex) {
        return ResponseEntity.status(409).body(Map.of("error", "记录重复或关联数据不符合约束"));
    }

    @ExceptionHandler(java.time.DateTimeException.class)
    ResponseEntity<?> date(java.time.DateTimeException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "日期无效，请使用 YYYY-MM-DD 格式"));
    }
}
