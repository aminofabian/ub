package zelisline.ub.inventory.api;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.inventory.api.dto.RestockDigestDtos.RestockDigestPdfFile;
import zelisline.ub.inventory.application.RestockDigestService;
import zelisline.ub.inventory.application.RestockShareToken;
import zelisline.ub.inventory.domain.RestockRun;
import zelisline.ub.inventory.repository.RestockRunRepository;

/**
 * Sessionless entry point for the daily restock PDF link.
 *
 * <p>The signed token in the path is the credential. It names one run and
 * expires; it does not identify a user or grant access to any other endpoint.
 * The response is an inline PDF, so opening the WhatsApp link shows the
 * document on a phone instead of downloading a blob into Files.
 */
@RestController
@RequestMapping("/api/v1/public/restock")
@RequiredArgsConstructor
public class PublicRestockShareController {

    private final RestockShareToken shareToken;
    private final RestockRunRepository restockRunRepository;
    private final RestockDigestService restockDigestService;

    @GetMapping("/{token}")
    public ResponseEntity<byte[]> pdf(@PathVariable String token) {
        RestockShareToken.Claims claims = shareToken.verify(token)
                .orElseThrow(() -> invalidLink());
        RestockRun run = restockRunRepository.findById(claims.runId())
                .orElseThrow(() -> invalidLink());
        RestockDigestPdfFile file =
                restockDigestService.renderSupplierPlanPdf(run.getBusinessId(), run.getId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + file.filename().replace("\"", "") + "\"")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex, nofollow")
                .contentType(MediaType.APPLICATION_PDF)
                .body(file.body());
    }

    private static ResponseStatusException invalidLink() {
        return new ResponseStatusException(
                HttpStatus.NOT_FOUND, "This restock link is invalid or has expired.");
    }
}
