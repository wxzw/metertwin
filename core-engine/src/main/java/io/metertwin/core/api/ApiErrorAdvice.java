package io.metertwin.core.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;
import java.util.NoSuchElementException;

@RestControllerAdvice
public class ApiErrorAdvice {

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, Object>> missing(NoSuchElementException err) {
        return ResponseEntity.status(404).body(Map.of("ok", false, "message", String.valueOf(err.getMessage())));
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<Map<String, Object>> badInput(Exception err) {
        String detail = err instanceof MethodArgumentNotValidException mv
                ? mv.getBindingResult().getFieldErrors().stream()
                    .map(f -> f.getField() + ":" + f.getDefaultMessage())
                    .findFirst().orElse("invalid payload")
                : String.valueOf(err.getMessage());
        return ResponseEntity.badRequest().body(Map.of("ok", false, "message", detail));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> conflict(IllegalStateException err) {
        return ResponseEntity.status(409).body(Map.of("ok", false, "message", String.valueOf(err.getMessage())));
    }
}
