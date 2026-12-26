package com.joe.dating.common;

import org.apache.tomcat.util.http.fileupload.FileUploadBase;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.security.InvalidLoginException;
import com.joe.dating.security.RateLimitExceededException;

import javax.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;

@ControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler({MultipartException.class,FileUploadBase.FileSizeLimitExceededException.class,java.lang.IllegalStateException.class})
    ResponseEntity handleFileException(HttpServletRequest request, Throwable e) {
        // Oversize / malformed multipart (e.g. full-size camera photo)
        // must be a friendly 413/400, not an opaque 500 "Server error".
        Throwable cause = e;
        while (cause != null) {
            String name = cause.getClass().getSimpleName();
            if (name.equals(FileUploadBase.SizeLimitExceededException.class.getSimpleName())
                    || name.equals(FileUploadBase.FileSizeLimitExceededException.class.getSimpleName())) {
                return new ResponseEntity("Photo is too large. Please try a smaller photo.", HttpStatus.PAYLOAD_TOO_LARGE);
            }
            cause = cause.getCause();
        }
        if (e instanceof MultipartException) {
            return new ResponseEntity("Photo upload could not be read. Please try again.", HttpStatus.BAD_REQUEST);
        }
        throw new RuntimeException(e);
    }

    @ExceptionHandler({RateLimitExceededException.class})
    ResponseEntity rateLimitExceeded(WebRequest request, Exception e) {
        return handleExceptionInternal(e, "Too Many Requests", new HttpHeaders(), HttpStatus.TOO_MANY_REQUESTS, request);
    }

    @ExceptionHandler({InvalidLoginException.class})
    ResponseEntity invalidLogin(WebRequest request, Exception e) {
        return handleExceptionInternal(e, "Invalid login", new HttpHeaders(), HttpStatus.UNAUTHORIZED, request);
    }

    /**
     * Phase 2 paywall: structured 402 the client can render as a
     * contextual upgrade prompt and log as paywall_viewed with
     * {@code reason} as the trigger. Shape is a client contract;
     * see docs/PHASE-2.md.
     */
    @ExceptionHandler({PaywallException.class})
    public ResponseEntity paywall(PaywallException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "PAYWALL");
        body.put("reason", e.getDecision().getReason().name());
        body.put("message", "Upgrade to continue messaging.");
        body.put("recipientUserId", e.getRecipientUserId());
        body.put("freeIntroLimit", e.getDecision().getFreeIntroLimit());
        body.put("freeIntrosUsed", e.getDecision().getFreeIntrosUsed());
        body.put("freeIntrosRemaining", e.getDecision().getFreeIntrosRemaining());
        body.put("upgradePath", "/upgrade");
        return new ResponseEntity(body, HttpStatus.PAYMENT_REQUIRED);
    }

    @ExceptionHandler({NiceTryException.class})
    ResponseEntity niceTry(WebRequest request, Exception e) {
        return handleExceptionInternal(e, "Forbidden", new HttpHeaders(), HttpStatus.FORBIDDEN, request);
    }

    @ExceptionHandler({ValidationException.class})
    ResponseEntity validation(WebRequest request, ValidationException e) {
        return handleExceptionInternal(e, e.getMessage(), new HttpHeaders(), HttpStatus.BAD_REQUEST, request);
    }

    @ExceptionHandler({NotFoundException.class})
    ResponseEntity NotFoundException(WebRequest request, Exception e) {
        String bodyOfResponse = "Not Found";
        return handleExceptionInternal(e, bodyOfResponse, new HttpHeaders(), HttpStatus.NOT_FOUND, request);
    }
}
