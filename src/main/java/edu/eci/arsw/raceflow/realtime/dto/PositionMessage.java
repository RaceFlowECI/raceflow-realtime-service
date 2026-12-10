package edu.eci.arsw.raceflow.realtime.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Inbound WebSocket message carrying an athlete's current GPS coordinates.
 * Boxed so a missing or null coordinate stays {@code null} instead of
 * silently becoming {@code 0}, which is a valid point on the map.
 */
@Data
@NoArgsConstructor
public class PositionMessage {
    private String type;
    private Double latitude;
    private Double longitude;
}
