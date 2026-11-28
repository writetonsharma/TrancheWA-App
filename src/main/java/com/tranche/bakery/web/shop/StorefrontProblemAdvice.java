package com.tranche.bakery.web.shop;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.tranche.bakery.customer.Customer;

import jakarta.servlet.http.HttpServletRequest;

/** Scoped to this controller so existing WhatsApp/admin error handling is unaffected. */
@RestControllerAdvice(assignableTypes = {StorefrontController.class, WebCartController.class, WebAccountController.class,
        WebSubscriptionController.class})
public class StorefrontProblemAdvice {
    private static final Logger log = LoggerFactory.getLogger(StorefrontProblemAdvice.class);

    @ExceptionHandler(StorefrontProblemException.class)
    public ResponseEntity<StorefrontDtos.Error> problem(StorefrontProblemException exception, HttpServletRequest request) {
        // 401 is the normal anonymous/expired-session answer; logging it would drown real failures.
        if (exception.status() != HttpStatus.UNAUTHORIZED) {
            log.warn("Storefront {} {} -> {} {} (customer {})", request.getMethod(), request.getRequestURI(),
                    exception.status().value(), exception.code(), customerId(request));
        }
        return response(exception.status(), exception.code(), exception.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<StorefrontDtos.Error> malformedJson(HttpServletRequest request) {
        log.warn("Storefront {} {} -> 400 INVALID_REQUEST malformed JSON (customer {})", request.getMethod(),
                request.getRequestURI(), customerId(request));
        return response(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Supply a valid JSON quote request.");
    }

    @ExceptionHandler({org.springframework.dao.DataAccessException.class,
            org.springframework.transaction.TransactionException.class})
    public ResponseEntity<StorefrontDtos.Error> unavailable(RuntimeException exception, HttpServletRequest request) {
        log.error("Storefront {} {} -> 503 UNAVAILABLE (customer {})", request.getMethod(), request.getRequestURI(),
                customerId(request), exception);
        return response(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "Website ordering is temporarily unavailable.");
    }

    private static Object customerId(HttpServletRequest request) {
        return request.getAttribute(StorefrontCustomerContext.CUSTOMER_ATTRIBUTE) instanceof Customer c ? c.getId() : "-";
    }

    private ResponseEntity<StorefrontDtos.Error> response(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status.value()).cacheControl(CacheControl.noStore().cachePrivate())
                .body(new StorefrontDtos.Error(false, List.of(new StorefrontDtos.Problem(code, message))));
    }
}