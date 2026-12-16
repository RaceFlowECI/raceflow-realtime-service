package edu.eci.arsw.raceflow.realtime.service;

import edu.eci.arsw.raceflow.realtime.exception.LimitExceededException;
import edu.eci.arsw.raceflow.realtime.exception.RoomNotFoundException;
import edu.eci.arsw.raceflow.realtime.grpc.GrpcAuthClient;
import edu.eci.arsw.raceflow.realtime.messaging.RoomEventPublisher;
import edu.eci.arsw.raceflow.realtime.model.AthleteState;
import edu.eci.arsw.raceflow.realtime.model.RoomState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.WebSocketSession;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns the in-memory lifecycle of all active rooms: creation, joining, and
 * tracking each athlete's live WebSocket session. Rooms only exist in this
 * process's memory, so realtime-service must run as a single instance.
 */
@Service
public class RoomManager {

    private static final Logger log = LoggerFactory.getLogger(RoomManager.class);

    /** Rooms kept in memory at once, across all users. */
    static final int MAX_ROOMS = 1000;
    /** Live rooms a single athlete may have created at once. */
    static final int MAX_ROOMS_PER_CREATOR = 3;
    /** Athletes a single room may hold. */
    static final int MAX_ATHLETES_PER_ROOM = 50;
    /** A room with nobody connected is dropped once it is older than this. */
    static final Duration IDLE_ROOM_TTL = Duration.ofHours(3);

    private final ConcurrentHashMap<String, RoomState> rooms = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemDefaultZone();
    private final GrpcAuthClient grpcAuthClient;
    private final RoomEventPublisher eventPublisher;

    /**
     * @param grpcAuthClient used to resolve each athlete's authoritative name from auth-service
     * @param eventPublisher publishes a {@code room.activated} event when a room is created
     */
    public RoomManager(GrpcAuthClient grpcAuthClient, RoomEventPublisher eventPublisher) {
        this.grpcAuthClient = grpcAuthClient;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Creates a new room with a freshly generated 6-character code and adds the
     * creator as its first athlete.
     *
     * @param creatorEmail the creator's email
     * @param creatorName  the client-supplied name, used only as a fallback if
     *                     the gRPC name lookup fails
     * @return the new room's code
     */
    public String createRoom(String creatorEmail, String creatorName) {
        evictIdleRooms();
        if (rooms.size() >= MAX_ROOMS) {
            throw new LimitExceededException("Se alcanzó el máximo de salas activas. Inténtalo más tarde.");
        }
        long own = rooms.values().stream().filter(r -> creatorEmail.equals(r.getCreatedBy())).count();
        if (own >= MAX_ROOMS_PER_CREATOR) {
            throw new LimitExceededException("Ya tienes " + MAX_ROOMS_PER_CREATOR + " salas activas.");
        }
        String roomCode = generateRoomCode();
        RoomState room = new RoomState(roomCode, creatorEmail);
        room.getAthletes().put(creatorEmail, AthleteState.builder()
                .email(creatorEmail)
                .name(resolveAuthoritativeName(creatorEmail, creatorName))
                .latitude(0)
                .longitude(0)
                .totalDistanceKm(0)
                .lastUpdate(null)
                .connected(false)
                .build());
        rooms.put(roomCode, room);
        eventPublisher.publishRoomActivated(roomCode, creatorEmail);
        return roomCode;
    }

    /**
     * Adds an athlete to an existing room if not already present.
     *
     * @param roomCode the room to join
     * @param email    the joining athlete's email
     * @param name     the client-supplied name, used only as a fallback
     * @return the joined room's state
     * @throws edu.eci.arsw.raceflow.realtime.exception.RoomNotFoundException if the room doesn't exist
     */
    public RoomState joinRoom(String roomCode, String email, String name) {
        RoomState room = getRoom(roomCode);
        if (!room.getAthletes().containsKey(email) && room.getAthletes().size() >= MAX_ATHLETES_PER_ROOM) {
            throw new LimitExceededException("La sala está llena (máximo " + MAX_ATHLETES_PER_ROOM + " atletas).");
        }
        room.getAthletes().computeIfAbsent(email, e -> AthleteState.builder()
                .email(email)
                .name(resolveAuthoritativeName(email, name))
                .latitude(0)
                .longitude(0)
                .totalDistanceKm(0)
                .lastUpdate(null)
                .connected(false)
                .build());
        return room;
    }

    /**
     * Resolves the athlete's real name via gRPC against auth-service's UserProfileService,
     * instead of trusting whatever the frontend put in the request body. Falls back to the
     * client-supplied name if auth-service is unreachable or has no record for this email,
     * so a transient outage there doesn't block room creation.
     */
    private String resolveAuthoritativeName(String email, String clientSuppliedName) {
        return grpcAuthClient.lookupProfile(email)
                .map(profile -> profile.getName())
                .filter(name -> !name.isBlank())
                .orElseGet(() -> {
                    log.warn("Could not resolve authoritative name for {} via gRPC, using client-supplied value", email);
                    return clientSuppliedName;
                });
    }

    /**
     * @param roomCode the room to fetch
     * @return the room's current state
     * @throws RoomNotFoundException if no room exists with this code
     */
    public RoomState getRoom(String roomCode) {
        RoomState room = rooms.get(roomCode);
        if (room == null) {
            throw new RoomNotFoundException("Room not found: " + roomCode);
        }
        return room;
    }

    /** @return whether the room exists and this email has created or joined it */
    public boolean isMember(String roomCode, String email) {
        RoomState room = rooms.get(roomCode);
        return room != null && room.getAthletes().containsKey(email);
    }

    /**
     * Associates an athlete's live WebSocket session with their room and marks
     * them connected, called when a WebSocket connection is established.
     */
    public void registerSession(String roomCode, String email, WebSocketSession session) {
        RoomState room = getRoom(roomCode);
        room.getSessions().put(email, session);
        AthleteState athlete = room.getAthletes().get(email);
        if (athlete != null) {
            athlete.setConnected(true);
        }
    }

    /** Removes an athlete's WebSocket session and marks them disconnected, called on close. */
    public void unregisterSession(String roomCode, String email) {
        RoomState room = getRoom(roomCode);
        room.getSessions().remove(email);
        AthleteState athlete = room.getAthletes().get(email);
        if (athlete != null) {
            athlete.setConnected(false);
        }
    }

    /**
     * Drops rooms that nobody is connected to and that are older than
     * {@link #IDLE_ROOM_TTL}, so abandoned rooms do not pile up in memory.
     */
    void evictIdleRooms() {
        LocalDateTime cutoff = LocalDateTime.now(clock).minus(IDLE_ROOM_TTL);
        rooms.values().removeIf(r -> r.getSessions().isEmpty() && r.getCreatedAt().isBefore(cutoff));
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** @return a random 6-character uppercase room code */
    private String generateRoomCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
    }
}
