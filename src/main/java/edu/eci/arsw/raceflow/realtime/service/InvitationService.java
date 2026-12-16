package edu.eci.arsw.raceflow.realtime.service;

import edu.eci.arsw.raceflow.realtime.dto.RoomInvitation;
import edu.eci.arsw.raceflow.realtime.exception.LimitExceededException;
import edu.eci.arsw.raceflow.realtime.model.RoomState;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Room invitations, kept in memory on purpose: an invitation is exactly as
 * ephemeral as the room it points to (both die with the process). Persistent
 * relationships (friendships) live in auth-service instead.
 */
@Service
public class InvitationService {

    /** Pending invitations one athlete may hold at once. */
    static final int MAX_PENDING_PER_INVITEE = 20;
    /** Pending invitations that may point to one room. */
    static final int MAX_INVITATIONS_PER_ROOM = 50;
    /** Every this many invites, invitations to rooms that no longer exist are swept. */
    static final int SWEEP_EVERY = 100;

    private final Map<String, List<RoomInvitation>> byInvitee = new ConcurrentHashMap<>();
    private final AtomicInteger invitesSinceSweep = new AtomicInteger();
    private final RoomManager roomManager;

    /**
     * @param roomManager used to validate that a room exists before inviting, and to
     *                    detect rooms that have since died (orphaned invitations)
     */
    public InvitationService(RoomManager roomManager) {
        this.roomManager = roomManager;
    }

    /**
     * Invites an athlete to a room. Silently ignored if the invitee already has a
     * pending invitation for this room.
     *
     * @param roomCode  the room to invite to
     * @param fromEmail the inviter's email
     * @param fromName  the inviter's display name
     * @param toEmail   the invitee's email
     * @throws LimitExceededException if the invitee or the room already has too many pending invitations
     */
    public void invite(String roomCode, String fromEmail, String fromName, String toEmail) {
        RoomState room = roomManager.getRoom(roomCode); // valida que la sala exista
        if (invitesSinceSweep.incrementAndGet() >= SWEEP_EVERY) {
            invitesSinceSweep.set(0);
            sweepOrphans();
        }
        List<RoomInvitation> current = pendingFor(toEmail);
        boolean duplicated = current.stream().anyMatch(i -> i.getRoomCode().equals(room.getRoomCode()));
        if (duplicated) {
            return;
        }
        if (current.size() >= MAX_PENDING_PER_INVITEE) {
            throw new LimitExceededException("Ese atleta tiene demasiadas invitaciones pendientes.");
        }
        if (countForRoom(room.getRoomCode()) >= MAX_INVITATIONS_PER_ROOM) {
            throw new LimitExceededException("Esta sala alcanzó el máximo de invitaciones pendientes.");
        }
        List<RoomInvitation> list = byInvitee.computeIfAbsent(
                toEmail.toLowerCase(), k -> new CopyOnWriteArrayList<>());
        list.add(RoomInvitation.builder()
                .roomCode(room.getRoomCode())
                .fromEmail(fromEmail)
                .fromName(fromName)
                .sentAt(LocalDateTime.now())
                .build());
    }

    /** Devuelve solo invitaciones cuya sala sigue viva; las huérfanas se descartan. */
    public List<RoomInvitation> pendingFor(String email) {
        List<RoomInvitation> list = byInvitee.getOrDefault(email.toLowerCase(), List.of());
        List<RoomInvitation> alive = list.stream().filter(i -> roomExists(i.getRoomCode())).toList();
        if (alive.size() != list.size()) {
            byInvitee.put(email.toLowerCase(), new CopyOnWriteArrayList<>(alive));
        }
        return alive;
    }

    /**
     * Removes a pending invitation, e.g. after the invitee accepts or declines it.
     *
     * @param email    the invitee's email
     * @param roomCode the room to discard the invitation for
     */
    public void discard(String email, String roomCode) {
        byInvitee.getOrDefault(email.toLowerCase(), List.of())
                .removeIf(i -> i.getRoomCode().equals(roomCode));
    }

    private long countForRoom(String roomCode) {
        return byInvitee.values().stream()
                .flatMap(List::stream)
                .filter(i -> i.getRoomCode().equals(roomCode))
                .count();
    }

    /** Removes invitations to rooms that no longer exist, and empty invitee entries. */
    void sweepOrphans() {
        byInvitee.forEach((email, list) -> {
            list.removeIf(i -> !roomExists(i.getRoomCode()));
            if (list.isEmpty()) {
                byInvitee.remove(email, list);
            }
        });
    }

    private boolean roomExists(String roomCode) {
        try {
            roomManager.getRoom(roomCode);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
