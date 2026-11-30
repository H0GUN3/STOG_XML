package com.stog.backend;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/trips/{tripId}/recommendations")
public class TripRecommendationController {
    private final TripRecommendationService recommendations;

    public TripRecommendationController(TripRecommendationService recommendations) { this.recommendations = recommendations; }

    @PostMapping
    ResponseEntity<AnswerResponse> recommend(@PathVariable String tripId, @RequestBody(required = false) RecommendRequest request, Authentication authentication) {
        UUID user = ProfileController.principal(authentication);
        UUID trip = TripProductController.canonicalUuid(tripId);
        if (request == null || request.message() == null) throw SocialException.invalid();
        String message = request.message().strip();
        if (message.isEmpty() || message.length() > TripRecommendationService.MAX_MESSAGE_CHARS) throw SocialException.invalid();
        List<HistoryTurn> given = request.history() == null ? List.of() : request.history();
        if (given.size() > TripRecommendationService.MAX_HISTORY) throw SocialException.invalid();
        List<TripRecommendationService.Turn> history = new ArrayList<>();
        for (HistoryTurn turn : given) {
            if (turn == null || turn.content() == null || !("user".equals(turn.role()) || "assistant".equals(turn.role()))
                    || turn.content().isBlank() || turn.content().length() > 600) throw SocialException.invalid();
            history.add(new TripRecommendationService.Turn(turn.role(), turn.content().strip()));
        }
        TripRecommendationService.Answer answer = recommendations.recommend(user, trip, message, history);
        List<PickResponse> picks = answer.picks().stream().map(p -> new PickResponse(p.placeId(), p.name(), p.category(), p.regionLabel(), p.address(),
            p.latitude(), p.longitude(), p.imageUrl(), p.distanceMeters(), p.reason())).toList();
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").header("X-Content-Type-Options", "nosniff")
            .body(new AnswerResponse(answer.reply(), picks));
    }

    record HistoryTurn(String role, String content) {}
    record RecommendRequest(String message, List<HistoryTurn> history) {}
    record AnswerResponse(String reply, List<PickResponse> places) {}
    record PickResponse(@JsonProperty("place_id") UUID placeId, String name, String category, @JsonProperty("region_label") String regionLabel,
        String address, BigDecimal latitude, BigDecimal longitude, @JsonProperty("image_url") String imageUrl,
        @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("distance_m") Integer distanceMeters, String reason) {}
}
