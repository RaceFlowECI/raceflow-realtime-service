package edu.eci.arsw.raceflow.realtime.service;

import edu.eci.arsw.raceflow.realtime.exception.RoomNotFoundException;
import edu.eci.arsw.raceflow.realtime.exception.TooManyJoinAttemptsException;
import edu.eci.arsw.raceflow.realtime.grpc.GrpcAuthClient;
import edu.eci.arsw.raceflow.realtime.messaging.RoomEventPublisher;
import edu.eci.arsw.raceflow.realtime.model.AthleteState;
import edu.eci.arsw.raceflow.realtime.model.RoomState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.WebSocketSession;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns the in-memory lifecycle of all active rooms: creation, joining, and
 * tracking each athlete's live WebSocket session. Rooms only exist in this
 * process's memory, so realtime-service must run as a single instance.
 */
@Service
public class RoomManager {

    private static final Logger log = LoggerFactory.getLogger(RoomManager.class);

    /** Unambiguous characters (no 0/O, 1/I/L) so codes are easy to read aloud and type. */
    private static final String CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    /** 8 characters over a 31-symbol alphabet is about 2^39.6 codes, far beyond a practical sweep. */
    static final int CODE_LENGTH = 8;
    /** Failed joins (nonexistent codes) allowed per athlete within {@link #FAILED_JOIN_WINDOW}. */
    static final int MAX_FAILED_JOINS = 10;
    static final Duration FAILED_JOIN_WINDOW = Duration.ofMinutes(10);

    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, RoomState> rooms = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Deque<Long>> failedJoins = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();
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
     * Creates a new room with a freshly generated random code and adds the
     * creator as its first athlete.
     *
     * @param creatorEmail the creator's email
     * @param creatorName  the client-supplied name, used only as a fallback if
     *                     the gRPC name lookup fails
     * @return the new room's code
     */
    public String createRoom(String creatorEmail, String creatorName) {
        String roomCode;
        RoomState room;
        do {
            roomCode = generateRoomCode();
            room = new RoomState(roomCode, creatorEmail);
        } while (rooms.putIfAbsent(roomCode, room) != null);
        room.getAthletes().put(creatorEmail, AthleteState.builder()
                .email(creatorEmail)
                .name(resolveAuthoritativeName(creatorEmail, creatorName))
                .latitude(0)
                .longitude(0)
                .totalDistanceKm(0)
                .lastUpdate(null)
                .connected(false)
                .build());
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
     * @throws TooManyJoinAttemptsException if this athlete has tried too many nonexistent codes recently
     */
    public RoomState joinRoom(String roomCode, String email, String name) {
        checkJoinAttempts(email);
        RoomState room = rooms.get(roomCode);
        if (room == null) {
            recordFailedJoin(email);
            throw new RoomNotFoundException("Room not found: " + roomCode);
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
     * Rejects the join if the athlete already used up the failed attempts of the current
     * window, so room codes can't be swept by trial and error.
     */
    private void checkJoinAttempts(String email) {
        Deque<Long> attempts = failedJoins.get(email);
        if (attempts == null) {
            return;
        }
        synchronized (attempts) {
            pruneOld(attempts);
            if (attempts.size() >= MAX_FAILED_JOINS) {
                throw new TooManyJoinAttemptsException("Too many failed join attempts, try again later");
            }
        }
    }

    private void recordFailedJoin(String email) {
        Deque<Long> attempts = failedJoins.computeIfAbsent(email, e -> new ArrayDeque<>());
        synchronized (attempts) {
            pruneOld(attempts);
            attempts.addLast(clock.millis());
        }
    }

    private void pruneOld(Deque<Long> attempts) {
        long cutoff = clock.millis() - FAILED_JOIN_WINDOW.toMillis();
        while (!attempts.isEmpty() && attempts.peekFirst() <= cutoff) {
            attempts.pollFirst();
        }
    }

    /** Test hook to control the time used by the failed-join window. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** @return a random room code from a cryptographically secure source */
    private String generateRoomCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        }
        return code.toString();
    }
}
