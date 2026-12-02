package zelisline.ub.platform.security;

import java.io.IOException;
import java.net.URI;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.SignupRateLimiter.Bucket;

/**
 * Per-IP limits on the public self-serve sign-up endpoints (ADR 0069): shop
 * creation, registration, email verification and resend. Same shape as
 * {@link LoginRateLimitFilter}.
 */
@RequiredArgsConstructor
public class SignupRateLimitFilter extends OncePerRequestFilter {

    private static final String PROBLEM_BASE = "urn:problem:";

    private final SignupRateLimiter rateLimiter;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        Bucket bucket = HttpMethod.POST.matches(request.getMethod())
                ? bucketFor(request.getRequestURI())
                : null;
        if (bucket == null) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!rateLimiter.tryConsume(bucket, ClientIpResolver.resolve(request))) {
            ProblemDetail body = ProblemDetail.forStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            body.setTitle("Too many sign-up attempts");
            body.setType(URI.create(PROBLEM_BASE + "rate-limited"));
            body.setDetail("Too many attempts from this network. Try again later.");
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.setHeader("Retry-After", "3600");
            response.getWriter().write(objectMapper.writeValueAsString(body));
            return;
        }
        filterChain.doFilter(request, response);
    }

    static Bucket bucketFor(String path) {
        if (path == null) {
            return null;
        }
        if (path.endsWith("/api/v1/public/host/onboard")) {
            return Bucket.ONBOARD_IP;
        }
        if (path.endsWith("/api/v1/auth/register")) {
            return Bucket.REGISTER_IP;
        }
        if (path.endsWith("/api/v1/auth/verify-email")) {
            return Bucket.VERIFY_IP;
        }
        if (path.endsWith("/api/v1/auth/resend-verification")) {
            return Bucket.RESEND_IP;
        }
        return null;
    }
}
