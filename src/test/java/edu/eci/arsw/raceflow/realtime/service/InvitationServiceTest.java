package edu.eci.arsw.raceflow.realtime.service;

import edu.eci.arsw.raceflow.realtime.dto.RoomInvitation;
import edu.eci.arsw.raceflow.realtime.exception.RoomNotFoundException;
import edu.eci.arsw.raceflow.realtime.model.RoomState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

class InvitationServiceTest {

    @Mock
    private RoomManager roomManager;

    private InvitationService service;
    private RoomState room;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new InvitationService(roomManager);
        room = new RoomState("ABC123", "juan@raceflow.dev");
        when(roomManager.getRoom("ABC123")).thenReturn(room);
    }

    @Test
    void inviteStoresPendingInvitationForInvitee() {
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "ana@raceflow.dev");

        List<RoomInvitation> pending = service.pendingFor("ana@raceflow.dev");
        assertThat(pending).hasSize(1);
        assertThat(pending.get(0).getRoomCode()).isEqualTo("ABC123");
        assertThat(pending.get(0).getFromName()).isEqualTo("Juan");
    }

    @Test
    void inviteIsIdempotentPerRoomAndInvitee() {
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "ana@raceflow.dev");
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "ana@raceflow.dev");

        assertThat(service.pendingFor("ana@raceflow.dev")).hasSize(1);
    }

    @Test
    void inviteeEmailIsCaseInsensitive() {
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "Ana@RaceFlow.dev");

        assertThat(service.pendingFor("ana@raceflow.dev")).hasSize(1);
    }

    @Test
    void inviteToMissingRoomFails() {
        when(roomManager.getRoom("NOPE99")).thenThrow(new RoomNotFoundException("Room not found"));

        assertThatThrownBy(() -> service.invite("NOPE99", "juan@raceflow.dev", "Juan", "ana@raceflow.dev"))
                .isInstanceOf(RoomNotFoundException.class);
        assertThat(service.pendingFor("ana@raceflow.dev")).isEmpty();
    }

    @Test
    void invitationsForDeadRoomsAreDiscarded() {
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "ana@raceflow.dev");
        when(roomManager.getRoom("ABC123")).thenThrow(new RoomNotFoundException("gone"));

        assertThat(service.pendingFor("ana@raceflow.dev")).isEmpty();
        assertThat(service.pendingFor("ana@raceflow.dev")).isEmpty();
    }

    @Test
    void discardRemovesInvitation() {
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "ana@raceflow.dev");

        service.discard("ana@raceflow.dev", "ABC123");

        assertThat(service.pendingFor("ana@raceflow.dev")).isEmpty();
    }

    @Test
    void pendingForUnknownEmailIsEmpty() {
        assertThat(service.pendingFor("nadie@x.com")).isEmpty();
    }

    @Test
    void inviteeCannotHoldMoreThanTheMaximumPendingInvitations() {
        for (int n = 0; n < InvitationService.MAX_PENDING_PER_INVITEE; n++) {
            String code = "R" + n;
            when(roomManager.getRoom(code)).thenReturn(new RoomState(code, "juan@raceflow.dev"));
            service.invite(code, "juan@raceflow.dev", "Juan", "ana@raceflow.dev");
        }
        when(roomManager.getRoom("EXTRA1")).thenReturn(new RoomState("EXTRA1", "juan@raceflow.dev"));

        assertThatThrownBy(() -> service.invite("EXTRA1", "juan@raceflow.dev", "Juan", "ana@raceflow.dev"))
                .isInstanceOf(edu.eci.arsw.raceflow.realtime.exception.LimitExceededException.class);
        assertThat(service.pendingFor("ana@raceflow.dev")).hasSize(InvitationService.MAX_PENDING_PER_INVITEE);
    }

    @Test
    void roomCannotHaveMoreThanTheMaximumPendingInvitations() {
        for (int n = 0; n < InvitationService.MAX_INVITATIONS_PER_ROOM; n++) {
            service.invite("ABC123", "juan@raceflow.dev", "Juan", "user" + n + "@raceflow.dev");
        }

        assertThatThrownBy(() -> service.invite("ABC123", "juan@raceflow.dev", "Juan", "otro@raceflow.dev"))
                .isInstanceOf(edu.eci.arsw.raceflow.realtime.exception.LimitExceededException.class);
    }

    @Test
    void sweepRemovesInvitationsToRoomsThatNoLongerExist() {
        service.invite("ABC123", "juan@raceflow.dev", "Juan", "ana@raceflow.dev");
        when(roomManager.getRoom("ABC123")).thenThrow(new RoomNotFoundException("gone"));

        service.sweepOrphans();

        assertThat(service.pendingFor("ana@raceflow.dev")).isEmpty();
    }
}
