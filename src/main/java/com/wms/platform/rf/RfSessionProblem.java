package com.wms.platform.rf;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

final class RfSessionProblem extends RuntimeException {
    static final String ORACLE_OUTCOME_UNKNOWN = "ORACLE_OUTCOME_UNKNOWN";
    private final ProblemDetail problem;
    private final String code;

    RfSessionProblem(HttpStatus status, String code, String detail) {
        super(detail);
        this.code = code;
        problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
    }

    ProblemDetail body() {
        return problem;
    }

    boolean requiresOracleReconciliation() {
        return ORACLE_OUTCOME_UNKNOWN.equals(code);
    }
}
