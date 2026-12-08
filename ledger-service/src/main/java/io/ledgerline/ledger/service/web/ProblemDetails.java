package io.ledgerline.ledger.service.web;

import io.ledgerline.ledger.domain.LedgerException;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps ledger refusals to RFC 9457 problem responses. The switch is exhaustive over the sealed
 * {@link LedgerException} hierarchy, so adding a new refusal without choosing its HTTP status
 * is a compile error.
 */
@RestControllerAdvice
class ProblemDetails {

    private static final HttpStatusCode UNPROCESSABLE = HttpStatusCode.valueOf(422);

    @ExceptionHandler(LedgerException.class)
    ProblemDetail ledger(LedgerException e) {
        HttpStatusCode status = switch (e) {
            case LedgerException.AccountNotFound x -> HttpStatus.NOT_FOUND;
            case LedgerException.HoldNotFound x -> HttpStatus.NOT_FOUND;
            case LedgerException.AccountAlreadyExists x -> HttpStatus.CONFLICT;
            case LedgerException.AccountNotOpen x -> HttpStatus.CONFLICT;
            case LedgerException.HoldNotPending x -> HttpStatus.CONFLICT;
            case LedgerException.HoldExpired x -> HttpStatus.CONFLICT;
            case LedgerException.IdempotencyConflict x -> UNPROCESSABLE;
            case LedgerException.InsufficientFunds x -> UNPROCESSABLE;
            case LedgerException.CurrencyMismatch x -> UNPROCESSABLE;
            case LedgerException.InvalidAmount x -> UNPROCESSABLE;
            case LedgerException.UnbalancedEntry x -> UNPROCESSABLE;
            case LedgerException.CaptureExceedsHold x -> UNPROCESSABLE;
        };
        return problem(status, e.code(), e.getMessage());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail missingHeader(MissingRequestHeaderException e) {
        return problem(HttpStatus.BAD_REQUEST, "missing_header", e.getHeaderName() + " header is required");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage());
    }

    private static ProblemDetail problem(HttpStatusCode status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("https://github.com/akshathap06/ledgerline/blob/main/docs/errors.md#" + code));
        problem.setTitle(code);
        problem.setProperty("code", code);
        return problem;
    }
}
