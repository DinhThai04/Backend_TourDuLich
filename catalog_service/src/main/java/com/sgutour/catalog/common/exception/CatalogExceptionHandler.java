package com.sgutour.catalog.common.exception;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.file.exception.MediaStorageException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;

@RestControllerAdvice
@Slf4j
public class CatalogExceptionHandler {

    private static final String MIN_ATTRIBUTE = "min";

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResponse<?>> unreadableBody(HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest().body(ApiResponse.builder()
                .code(1400)
                .message("Dữ liệu JSON không hợp lệ; sức chứa/phiên bản phải là số nguyên và ngày giờ theo ISO")
                .build());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ApiResponse<?>> missingParameter(MissingServletRequestParameterException exception) {
        return badRequest("Thiếu tham số bắt buộc: " + exception.getParameterName());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ApiResponse<?>> missingHeader(MissingRequestHeaderException exception) {
        return badRequest("Thiếu header bắt buộc: " + exception.getHeaderName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<?>> invalidParameterType(MethodArgumentTypeMismatchException exception) {
        return badRequest("Tham số không hợp lệ: " + exception.getName());
    }

    @ExceptionHandler({MultipartException.class, MissingServletRequestPartException.class})
    ResponseEntity<ApiResponse<?>> malformedUpload(Exception exception) {
        return badRequest("Yêu cầu tải tệp không hợp lệ");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiResponse<?>> missingResource(NoResourceFoundException exception) {
        return ResponseEntity.status(404).body(ApiResponse.builder()
                .code(1404)
                .message("Không tìm thấy tài nguyên")
                .build());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiResponse<?>> unsupportedMethod(HttpRequestMethodNotSupportedException exception) {
        return ResponseEntity.status(405).body(ApiResponse.builder()
                .code(1405)
                .message("Phương thức HTTP không được hỗ trợ")
                .build());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiResponse<?>> unsupportedMediaType(HttpMediaTypeNotSupportedException exception) {
        return ResponseEntity.status(415).body(ApiResponse.builder()
                .code(1415)
                .message("Định dạng nội dung không được hỗ trợ")
                .build());
    }

    @ExceptionHandler(BindException.class)
    ResponseEntity<ApiResponse<?>> invalidBinding(BindException exception) {
        return badRequest("Dữ liệu gửi lên không hợp lệ");
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ApiResponse<?>> invalidConstraint(ConstraintViolationException exception) {
        return badRequest("Dữ liệu gửi lên không hợp lệ");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResponse<?>> statusException(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).body(ApiResponse.builder()
                .code(1000 + exception.getStatusCode().value())
                .message(exception.getReason())
                .build());
    }

    @ExceptionHandler(org.springframework.dao.OptimisticLockingFailureException.class)
    ResponseEntity<ApiResponse<?>> staleDeparture(Exception exception) {
        return ResponseEntity.status(409).body(ApiResponse.builder()
                .code(1409)
                .message("Lịch đã thay đổi; vui lòng tải lại")
                .build());
    }

    @ExceptionHandler(MediaStorageException.class)
    ResponseEntity<ApiResponse<?>> failedDeletion(MediaStorageException exception) {
        return ResponseEntity.status(502).body(ApiResponse.builder()
                .code(1502)
                .message(exception.getMessage())
                .build());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiResponse<?>> invalidArgument(IllegalArgumentException exception) {
        return badRequest(exception.getMessage());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiResponse<?>> imageTooLarge(MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(413).body(ApiResponse.builder()
                .code(1413)
                .message("Mỗi ảnh tối đa 5 MB; tối đa 10 ảnh và tổng 25 MB mỗi lần")
                .build());
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<ApiResponse<?>> storageUnavailable(IOException exception) {
        log.warn("Image storage request failed: {}", exception.getClass().getSimpleName());
        return ResponseEntity.status(502).body(ApiResponse.builder()
                .code(1502)
                .message("Chưa xử lý được ảnh Cloudinary. Vui lòng thử lại")
                .build());
    }

    @ExceptionHandler(AppException.class)
    ResponseEntity<ApiResponse<?>> handlingAppException(AppException exception) {
        ErrorCode errorCode = exception.getErrorCode();
        return ResponseEntity.status(errorCode.getStatusCode()).body(ApiResponse.builder()
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiResponse<?>> handlingAccessDeniedException(AccessDeniedException exception) {
        ErrorCode errorCode = ErrorCode.UNAUTHORIZED;
        return ResponseEntity.status(errorCode.getStatusCode()).body(ApiResponse.builder()
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiResponse<?>> handlingValidation(MethodArgumentNotValidException exception) {
        var fieldError = exception.getBindingResult().getFieldError();
        if (fieldError != null && "typeMismatch".equals(fieldError.getCode())) {
            return badRequest("Tham số không hợp lệ: " + fieldError.getField());
        }

        String enumKey = fieldError == null ? null : fieldError.getDefaultMessage();
        ErrorCode errorCode = ErrorCode.INVALID_KEY;
        Map<String, Object> attributes = null;
        if (enumKey != null) {
            try {
                errorCode = ErrorCode.valueOf(enumKey);
                var constraintViolation = exception.getBindingResult().getAllErrors().getFirst()
                        .unwrap(ConstraintViolation.class);
                attributes = constraintViolation.getConstraintDescriptor().getAttributes();
            } catch (IllegalArgumentException | NullPointerException ignored) {
                // Literal validation messages are already suitable for display to the user.
            }
        }

        String message = Objects.nonNull(attributes)
                ? mapAttribute(errorCode.getMessage(), attributes)
                : (enumKey == null ? errorCode.getMessage() : enumKey);

        return ResponseEntity.badRequest().body(ApiResponse.builder()
                .code(errorCode.getCode())
                .message(message)
                .build());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiResponse<?>> handlingUnexpectedException(Exception exception) {
        if (storageFailure(exception)) {
            log.warn("Image storage request failed: {}", exception.getClass().getSimpleName());
            return ResponseEntity.status(502).body(ApiResponse.builder()
                    .code(1502)
                    .message("Chưa xử lý được ảnh Cloudinary. Vui lòng thử lại")
                    .build());
        }
        log.error("Exception: ", exception);
        ErrorCode errorCode = ErrorCode.UNCATEGORIZED_EXCEPTION;
        return ResponseEntity.status(errorCode.getStatusCode()).body(ApiResponse.builder()
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build());
    }

    private static ResponseEntity<ApiResponse<?>> badRequest(String message) {
        return ResponseEntity.badRequest().body(ApiResponse.builder()
                .code(1400)
                .message(message)
                .build());
    }

    private static boolean storageFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof MediaStorageException
                    || cause.getClass().getName().startsWith("com.cloudinary.")) {
                return true;
            }
            if (cause.getCause() == cause) {
                return false;
            }
        }
        return false;
    }

    private String mapAttribute(String message, Map<String, Object> attributes) {
        String minValue = String.valueOf(attributes.get(MIN_ATTRIBUTE));
        return message.replace("{" + MIN_ATTRIBUTE + "}", minValue);
    }
}
