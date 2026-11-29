package com.stog.backend;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Committed plan changes reach open trip screens as {trip_id, plan_version}; clients re-read over REST, so a lost event only delays a refresh. */
@Component
final class TripEventStream {
    static final long TIMEOUT_MS = 25 * 60 * 1000L;
    static final int MAX_PER_TRIP = 50;
    private final Map<UUID, Set<SseEmitter>> byTrip = new ConcurrentHashMap<>();

    SseEmitter open(UUID tripId, long planVersion) {
        Set<SseEmitter> emitters = byTrip.computeIfAbsent(tripId, ignored -> new CopyOnWriteArraySet<>());
        if (emitters.size() >= MAX_PER_TRIP) throw new TripCollaborationException(429, "TOO_MANY_STREAMS", "Too many open trip streams");
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        emitters.add(emitter);
        Runnable drop = () -> emitters.remove(emitter);
        emitter.onCompletion(drop); emitter.onTimeout(drop); emitter.onError(ignored -> drop.run());
        send(emitter, tripId, planVersion);
        return emitter;
    }

    @EventListener
    void changed(TripPlanChangedEvent event) {
        Set<SseEmitter> emitters = byTrip.get(event.tripId());
        if (emitters != null) for (SseEmitter emitter : emitters) send(emitter, event.tripId(), event.planVersion());
    }

    private void send(SseEmitter emitter, UUID tripId, long planVersion) {
        try {
            emitter.send(SseEmitter.event().name("plan").data("{\"trip_id\":\"" + tripId + "\",\"plan_version\":" + planVersion + "}"));
        } catch (IOException | IllegalStateException closed) {
            emitter.completeWithError(closed);
        }
    }
}
