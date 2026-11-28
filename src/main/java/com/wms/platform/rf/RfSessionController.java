package com.wms.platform.rf;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/v1/rf")
@Profile("dev & !prod")
@ConditionalOnExpression("${wms.rf.mock.enabled:false} || ${wms.rf.oracle-test.enabled:false}")
class RfSessionController {
    private final RfSessionService service;

    RfSessionController(RfSessionService service) {
        this.service = service;
    }

    @GetMapping("/csrf")
    ResponseEntity<CsrfView> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new CsrfView(token.getHeaderName(), token.getToken()));
    }

    @PostMapping("/sessions")
    ResponseEntity<RfSessionService.Opened> open(Principal principal, @Valid @RequestBody CreateSession request) {
        var opened = service.open(principal.getName(), request.connectionId());
        return ResponseEntity.created(URI.create("/api/v1/rf/sessions/" + opened.session().sessionId()))
            .cacheControl(CacheControl.noStore()).body(opened);
    }

    @GetMapping("/sessions/{id}")
    ResponseEntity<RfSessionService.Metadata> get(Principal principal, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.get(principal.getName(), id));
    }

    @GetMapping("/sessions/{id}/screen")
    ResponseEntity<RfSessionAdapter.Screen> screen(Principal principal, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.screen(principal.getName(), id));
    }

    @PostMapping("/sessions/{id}/confirm-replacement")
    ResponseEntity<RfSessionService.Opened> confirmReplacement(Principal principal, @PathVariable UUID id,
                                                              @Valid @RequestBody ConfirmReplacement request) {
        if (!"YES".equals(request.decision())) {
            throw new RfSessionProblem(HttpStatus.BAD_REQUEST, "CONFIRMATION_REQUIRED",
                "Explicitly choose YES to replace the existing Oracle session.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.confirmReplacement(principal.getName(), id, request.screenRevision()));
    }

    @PostMapping("/sessions/{id}/menu-choice")
    ResponseEntity<RfSessionService.Opened> selectMenuItem(Principal principal, @PathVariable UUID id,
                                                          @Valid @RequestBody SelectMenuItem request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.selectMenuItem(principal.getName(), id, request.screenRevision(), request.choice()));
    }

    @PostMapping("/sessions/{id}/putaway-entry")
    ResponseEntity<RfSessionService.Opened> submitPutawayEntry(Principal principal, @PathVariable UUID id,
                                                              @Valid @RequestBody PutawayEntry request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.submitPutawayEntry(principal.getName(), id, request.screenRevision(), request.value()));
    }

    @DeleteMapping("/sessions/{id}")
    ResponseEntity<Void> close(Principal principal, @PathVariable UUID id) {
        service.close(principal.getName(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @ExceptionHandler(RfSessionProblem.class)
    ResponseEntity<ProblemDetail> problem(RfSessionProblem exception) {
        var problem = exception.body();
        return ResponseEntity.status(problem.getStatus()).cacheControl(CacheControl.noStore()).body(problem);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalidRequest() {
        return problem(new RfSessionProblem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid RF session request."));
    }

    record CreateSession(@NotNull @Positive Long connectionId) {}

    record ConfirmReplacement(@NotNull @Positive Integer screenRevision, @NotNull String decision) {}

    record SelectMenuItem(@NotNull @Positive Integer screenRevision, @NotNull @Positive Integer choice) {}

    record PutawayEntry(@NotNull @Positive Integer screenRevision, @NotBlank @Size(max = 200) String value) {}

    record CsrfView(String headerName, String token) {}
}
