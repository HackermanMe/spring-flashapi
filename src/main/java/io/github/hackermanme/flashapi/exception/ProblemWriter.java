package io.github.hackermanme.flashapi.exception;

import jakarta.servlet.http.HttpServletRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

import java.io.IOException;

/** Sends a problem from a filter or an interceptor, where no exception handler applies. */
public final class ProblemWriter {

    private final ErrorMessages errors;
    private final ObjectMapper json;

    public ProblemWriter(ErrorMessages errors, ObjectMapper json) {
        this.errors = errors;
        this.json = json;
    }

    public void write(HttpServletRequest request, HttpServletResponse response, FlashApiException failure)
            throws IOException {
        ProblemDetail problem = errors.problem(failure, request);
        response.setStatus(problem.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getOutputStream().write(json.writeValueAsBytes(problem));
    }
}
